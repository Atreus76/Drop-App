package app.drop.order;

import app.drop.messages.DeliveryCommand.AssignDriver;
import app.drop.messages.DeliveryCommand.ReleaseDriver;
import app.drop.messages.DeliveryEvent;
import app.drop.messages.DeliveryEvent.DeliveryCompleted;
import app.drop.messages.DeliveryEvent.OrderPickedUp;
import app.drop.messages.OrderEvent.Details;
import app.drop.messages.OrderEvent.OrderCancelled;
import app.drop.messages.OrderEvent.OrderConfirmed;
import app.drop.messages.OrderEvent.OrderDelivered;
import app.drop.messages.OrderEvent.OrderOnTheWay;
import app.drop.messages.OrderReply;
import app.drop.messages.OrderReply.AuthorizationCancelled;
import app.drop.messages.OrderReply.CaptureFailed;
import app.drop.messages.OrderReply.CookingStarted;
import app.drop.messages.OrderReply.DriverAssigned;
import app.drop.messages.OrderReply.DriverReleased;
import app.drop.messages.OrderReply.PaymentAuthorized;
import app.drop.messages.OrderReply.PaymentCaptured;
import app.drop.messages.OrderReply.PaymentDeclined;
import app.drop.messages.OrderReply.RestaurantAccepted;
import app.drop.messages.OrderReply.RestaurantRejected;
import app.drop.messages.OrderReply.TicketCancelled;
import app.drop.messages.PaymentCommand.AuthorizePayment;
import app.drop.messages.PaymentCommand.CancelAuthorization;
import app.drop.messages.PaymentCommand.CapturePayment;
import app.drop.messages.RestaurantCommand.CancelTicket;
import app.drop.messages.RestaurantCommand.RequestAcceptance;
import app.drop.messages.RestaurantCommand.StartCooking;
import app.drop.messages.Topics;
import app.drop.order.Order.UndoStep;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * Leads an order through its steps:
 * <pre>
 * hold the money, ask the restaurant, find a driver, charge the card, start cooking
 * </pre>
 * If a step fails, the steps that ran are undone, last one first.
 * <p>
 * Every public method is one transaction: lock the order, check that the event fits the current step, change the
 * order, and put the next command in the outbox. Nothing is kept in memory, so after a crash the saga goes on from
 * the row in the database.
 * <p>
 * Something that does not fit the current step came too late, and is ignored.
 */
@Service
@Transactional
class OrderSaga {

    private static final Logger log = LoggerFactory.getLogger(OrderSaga.class);

    private final OrderRepository orders;
    private final Outbox outbox;
    private final Inbox inbox;
    private final DropProperties properties;
    private final MeterRegistry metrics;

    OrderSaga(OrderRepository orders, Outbox outbox, Inbox inbox, DropProperties properties, MeterRegistry metrics) {
        this.orders = orders;
        this.outbox = outbox;
        this.inbox = inbox;
        this.properties = properties;
        this.metrics = metrics;
    }

    // What the customer does

    public void pay(UUID customerId, UUID orderId, String paymentMethod) {
        var order = lockOwn(customerId, orderId);
        if (order.status() != OrderStatus.PENDING_PAYMENT) {
            throw new ApiException(HttpStatus.CONFLICT, "NOT_WAITING_FOR_PAYMENT", "This order is not waiting for a payment.");
        }
        if (order.paymentState() == PaymentState.HOLDING) {
            throw new ApiException(HttpStatus.CONFLICT, "PAYMENT_IN_PROGRESS", "We are still checking your card.");
        }
        var attempt = order.startPayment();
        outbox.add(Topics.PAYMENT_COMMANDS, new AuthorizePayment(orderId, attempt, order.total(), paymentMethod));
    }

    /** Cancelling twice is the same as cancelling once. */
    public void cancel(UUID customerId, UUID orderId) {
        var order = lockOwn(customerId, orderId);
        if (order.status() == OrderStatus.CANCELLING || order.status() == OrderStatus.CANCELLED) {
            return;
        }
        if (!order.status().customerCanCancel()) {
            throw new ApiException(HttpStatus.CONFLICT, "TOO_LATE_TO_CANCEL",
                    "Your card is being charged or was charged, so this order can't be cancelled any more.");
        }
        startUndoing(order, CancelReason.CUSTOMER);
    }

    // What the other services answer

    @KafkaListener(topics = Topics.ORDER_REPLIES)
    public void receive(ConsumerRecord<String, String> record) {
        inbox.once(record, OrderReply.class, this::handle);
    }

    private void handle(OrderReply reply) {
        var order = orders.lock(reply.orderId()).orElseThrow(() ->
                new IllegalArgumentException("A reply for an order that does not exist: " + reply.orderId()));
        var before = order.status();
        switch (reply) {
            case PaymentAuthorized r -> moneyHeld(order, r.attempt());
            case PaymentDeclined r -> cardDeclined(order, r);
            case RestaurantAccepted r -> restaurantAccepted(order);
            case RestaurantRejected r -> restaurantRejected(order);
            case PaymentCaptured r -> charged(order);
            case CaptureFailed r -> chargeFailed(order, r.reason());
            case DriverAssigned r -> driverFound(order, r);
            case DriverReleased r -> driverReleased(order);
            case TicketCancelled r -> ticketCancelled(order);
            case AuthorizationCancelled r -> holdReleased(order);
            case CookingStarted r -> order.cookingStarted();
        }
        log.info("Order {}: {} led from {} to {}", order.id(), reply.getClass().getSimpleName(), before, order.status());
    }

    private void moneyHeld(Order order, int attempt) {
        if (order.status() == OrderStatus.CANCELLED) {
            // The exception to "too late is ignored": nobody else would ever release this hold.
            outbox.add(Topics.PAYMENT_COMMANDS, new CancelAuthorization(order.id()));
            return;
        }
        if (!isAnswerToCurrentCard(order, attempt)) {
            return;
        }
        order.payment(PaymentState.HELD, null);
        moveTo(order, OrderStatus.WAITING_RESTAURANT);
        order.answerWithin(properties.deadlines().restaurant());
        outbox.add(Topics.RESTAURANT_COMMANDS, new RequestAcceptance(order.id(), order.number(), order.restaurantId(),
                order.lines().stream().map(l -> new RequestAcceptance.Item(l.name(), l.quantity())).toList(),
                order.deadline()));
    }

    /** The order stays where it is, with the same deadline, so that the customer can try another card. */
    private void cardDeclined(Order order, PaymentDeclined reply) {
        if (isAnswerToCurrentCard(order, reply.attempt())) {
            order.payment(PaymentState.DECLINED, reply.reason());
        }
    }

    private static boolean isAnswerToCurrentCard(Order order, int attempt) {
        return order.status() == OrderStatus.PENDING_PAYMENT
                && order.paymentState() == PaymentState.HOLDING
                && order.paymentAttempt() == attempt;
    }

    private void restaurantAccepted(Order order) {
        if (order.status() == OrderStatus.WAITING_RESTAURANT) {
            moveTo(order, OrderStatus.FINDING_DRIVER);
            order.answerWithin(properties.deadlines().driver());
            outbox.add(Topics.DELIVERY_COMMANDS, new AssignDriver(order.id(), order.number(), order.restaurantName(),
                    order.pickup(), order.dropoff(), order.deliveryAddress(), order.driverNote()));
        }
    }

    /**
     * A driver who accepted just after a cancel can be ignored: the ReleaseDriver that went out with the cancel
     * frees them, whatever delivery-service was doing when it arrives.
     */
    private void driverFound(Order order, DriverAssigned reply) {
        if (order.status() == OrderStatus.FINDING_DRIVER) {
            order.driver(reply.driverId(), reply.driverName());
            moveTo(order, OrderStatus.CHARGING); // no deadline: payment-service asks until the answer is clear
            outbox.add(Topics.PAYMENT_COMMANDS, new CapturePayment(order.id()));
        }
    }

    private void restaurantRejected(Order order) {
        if (order.status() == OrderStatus.WAITING_RESTAURANT) {
            startUndoing(order, CancelReason.RESTAURANT_REJECTED);
        }
    }

    /** The point of no return. From here on, only a refund can undo the order. */
    private void charged(Order order) {
        if (order.status() == OrderStatus.CHARGING) {
            order.payment(PaymentState.CHARGED, null);
            moveTo(order, OrderStatus.CONFIRMED);
            outbox.add(Topics.RESTAURANT_COMMANDS, new StartCooking(order.id(), order.driverName()));
            outbox.add(Topics.ORDER_EVENTS, new OrderConfirmed(order.id(), order.customerId(), order.driverId(), details(order)));
        }
    }

    private void chargeFailed(Order order, String reason) {
        if (order.status() == OrderStatus.CHARGING) {
            order.payment(PaymentState.HELD, reason);
            startUndoing(order, CancelReason.CHARGE_FAILED);
        }
    }

    // What happens on the road

    @KafkaListener(topics = Topics.DELIVERY_EVENTS)
    public void receiveDeliveryEvent(ConsumerRecord<String, String> record) {
        inbox.once(record, DeliveryEvent.class, event -> {
            var order = orders.lock(event.orderId()).orElseThrow(() ->
                    new IllegalArgumentException("A delivery of an order that does not exist: " + event.orderId()));
            switch (event) {
                case OrderPickedUp e -> {
                    order.pickedUp(e.at());
                    outbox.add(Topics.ORDER_EVENTS, new OrderOnTheWay(order.id(), order.customerId(), e.at(), details(order)));
                }
                case DeliveryCompleted e -> {
                    leave(order);
                    order.delivered(e.at());
                    outbox.add(Topics.ORDER_EVENTS, new OrderDelivered(order.id(), order.customerId(), e.at(), details(order)));
                }
            }
        });
    }

    // What the clock does

    /** Called when a deadline seems to have passed. Checks again, because an answer may have come in the meantime. */
    public void timeOut(UUID orderId) {
        var order = orders.lock(orderId).orElseThrow();
        if (!order.isPast(Instant.now())) {
            return;
        }
        switch (order.status()) {
            case PENDING_PAYMENT -> startUndoing(order, CancelReason.NOT_PAID_IN_TIME);
            case WAITING_RESTAURANT -> startUndoing(order, CancelReason.RESTAURANT_NO_ANSWER);
            case FINDING_DRIVER -> startUndoing(order, CancelReason.NO_DRIVER);
            default -> throw new IllegalStateException("No deadline is expected in " + order.status());
        }
        log.info("Order {}: time is up, {}", orderId, order.cancelReason());
    }

    // Undoing: driver, then ticket, then hold. Each step waits for the reply to the one before it.

    private void startUndoing(Order order, CancelReason reason) {
        var reached = order.status();
        leave(order);
        order.startCancelling(reason);
        switch (reached) {
            // The search may still be going on, or a driver may have accepted a moment ago. One command stops both.
            case FINDING_DRIVER, CHARGING -> {
                order.undo(UndoStep.DRIVER);
                outbox.add(Topics.DELIVERY_COMMANDS, new ReleaseDriver(order.id()));
            }
            case WAITING_RESTAURANT -> {
                if (reason == CancelReason.RESTAURANT_REJECTED) {
                    undoHold(order); // the ticket is closed already
                } else {
                    undoTicket(order);
                }
            }
            default -> undoHold(order); // the restaurant never heard of it
        }
    }

    private void driverReleased(Order order) {
        if (order.undoing() == UndoStep.DRIVER) {
            order.driver(null, null);
            undoTicket(order);
        }
    }

    private void undoTicket(Order order) {
        order.undo(UndoStep.TICKET);
        outbox.add(Topics.RESTAURANT_COMMANDS, new CancelTicket(order.id()));
    }

    private void ticketCancelled(Order order) {
        if (order.undoing() == UndoStep.TICKET) {
            undoHold(order);
        }
    }

    private void undoHold(Order order) {
        if (order.paymentState().mayHoldMoney()) {
            order.undo(UndoStep.HOLD);
            outbox.add(Topics.PAYMENT_COMMANDS, new CancelAuthorization(order.id()));
        } else {
            finishUndoing(order);
        }
    }

    private void holdReleased(Order order) {
        if (order.undoing() == UndoStep.HOLD) {
            order.payment(PaymentState.RELEASED, order.paymentMessage());
            finishUndoing(order);
        }
    }

    private void finishUndoing(Order order) {
        order.undo(null);
        moveTo(order, OrderStatus.CANCELLED);
        outbox.add(Topics.ORDER_EVENTS, new OrderCancelled(order.id(), order.customerId(),
                order.cancelReason().name(), details(order)));
    }

    private void moveTo(Order order, OrderStatus next) {
        leave(order);
        order.moveTo(next);
    }

    /** Measures how long each step of the saga takes. */
    private void leave(Order order) {
        metrics.timer("saga.step", "step", order.status().name()).record(Duration.between(order.stepSince(), Instant.now()));
    }

    // What an admin does

    /**
     * Sends the command of the current step again, for a message that was put aside or lost. It has a new ID, so the
     * receiver does not skip it. All of these commands are safe to run twice.
     */
    public void sendAgain(UUID orderId) {
        var order = orders.lock(orderId).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "There is no such order."));
        if (!order.waitsForAnAnswer()) {
            throw new ApiException(HttpStatus.CONFLICT, "NOTHING_TO_SEND", "This order is not waiting for the answer to a message.");
        }
        if (outbox.isWaiting(orderId)) {
            return; // it goes out as soon as Kafka is back, and a second one would not help
        }
        switch (order.status()) {
            case CHARGING -> outbox.add(Topics.PAYMENT_COMMANDS, new CapturePayment(orderId));
            case CONFIRMED -> outbox.add(Topics.RESTAURANT_COMMANDS, new StartCooking(orderId, order.driverName()));
            case CANCELLING -> {
                switch (order.undoing()) {
                    case DRIVER -> outbox.add(Topics.DELIVERY_COMMANDS, new ReleaseDriver(orderId));
                    case TICKET -> outbox.add(Topics.RESTAURANT_COMMANDS, new CancelTicket(orderId));
                    case HOLD -> outbox.add(Topics.PAYMENT_COMMANDS, new CancelAuthorization(orderId));
                }
            }
            default -> throw new IllegalStateException("No command for " + order.status());
        }
        log.info("Order {}: an admin sent the command of {} again", orderId, order.status());
    }

    private static Details details(Order o) {
        return new Details(o.number(), o.restaurantId(), o.restaurantName(), o.total(), o.driverName());
    }

    private Order lockOwn(UUID customerId, UUID orderId) {
        return orders.lock(orderId).filter(o -> o.customerId().equals(customerId)).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "You have no such order."));
    }
}
