package app.drop.restaurant;

import app.drop.messages.DeliveryEvent;
import app.drop.messages.DeliveryEvent.DeliveryCompleted;
import app.drop.messages.DeliveryEvent.OrderPickedUp;
import app.drop.messages.OrderReply.CookingStarted;
import app.drop.messages.OrderReply.RestaurantAccepted;
import app.drop.messages.OrderReply.RestaurantRejected;
import app.drop.messages.OrderReply.TicketCancelled;
import app.drop.messages.RestaurantCommand;
import app.drop.messages.RestaurantCommand.CancelTicket;
import app.drop.messages.RestaurantCommand.RequestAcceptance;
import app.drop.messages.RestaurantCommand.StartCooking;
import app.drop.messages.RestaurantEvent.FoodReady;
import app.drop.messages.Topics;
import app.drop.restaurant.Ticket.Status;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.http.HttpStatus;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** The kitchen's side of an order: commands come from order-service, answers from the restaurant. */
@Service
@Transactional
class TicketService {

    private static final Set<Status> ON_THE_BOARD = EnumSet.of(Status.NEW, Status.ACCEPTED, Status.COOKING, Status.READY);

    private final TicketRepository tickets;
    private final MenuService menus;
    private final Outbox outbox;
    private final Inbox inbox;

    TicketService(TicketRepository tickets, MenuService menus, Outbox outbox, Inbox inbox) {
        this.tickets = tickets;
        this.menus = menus;
        this.outbox = outbox;
        this.inbox = inbox;
    }

    @KafkaListener(topics = Topics.RESTAURANT_COMMANDS)
    public void receive(ConsumerRecord<String, String> record) {
        inbox.once(record, RestaurantCommand.class, this::handle);
    }

    private void handle(RestaurantCommand command) {
        switch (command) {
            case RequestAcceptance c -> {
                // It can exist already: then the order was cancelled first.
                if (tickets.lock(c.orderId()).isEmpty()) {
                    tickets.save(new Ticket(c.orderId(), c.restaurantId(), c.orderNumber(),
                            c.items().stream().map(i -> new Ticket.Item(i.name(), i.quantity())).toList(), c.answerBy()));
                }
            }
            case StartCooking c -> {
                tickets.lock(c.orderId())
                        .filter(t -> t.status() == Status.ACCEPTED)
                        .ifPresent(t -> t.startCooking(c.driverName()));
                outbox.add(Topics.ORDER_REPLIES, new CookingStarted(c.orderId()));
            }
            case CancelTicket c -> {
                tickets.lock(c.orderId()).ifPresentOrElse(
                        t -> t.moveTo(Status.CANCELLED),
                        () -> tickets.save(Ticket.neverNeeded(c.orderId())));
                outbox.add(Topics.ORDER_REPLIES, new TicketCancelled(c.orderId()));
            }
        }
    }

    @KafkaListener(topics = Topics.DELIVERY_EVENTS)
    public void receiveDeliveryEvent(ConsumerRecord<String, String> record) {
        inbox.once(record, DeliveryEvent.class, event -> {
            switch (event) {
                case OrderPickedUp e -> tickets.lock(e.orderId())
                        .filter(t -> t.status() == Status.READY)
                        .ifPresent(t -> t.moveTo(Status.COLLECTED));
                case DeliveryCompleted e -> { } // nothing left to do for the kitchen
            }
        });
    }

    @Transactional(readOnly = true)
    public List<Ticket> board(UUID restaurantId, UUID userId) {
        menus.checkOwner(restaurantId, userId);
        return tickets.board(restaurantId, ON_THE_BOARD);
    }

    /** Saying yes twice is the same as saying it once. That goes for each of these three. */
    public void accept(UUID restaurantId, UUID orderId, UUID userId) {
        var ticket = ownTicket(restaurantId, orderId, userId);
        switch (ticket.status()) {
            case NEW -> {
                ticket.moveTo(Status.ACCEPTED);
                outbox.add(Topics.ORDER_REPLIES, new RestaurantAccepted(orderId));
            }
            case ACCEPTED, COOKING, READY, COLLECTED -> { }
            default -> throw closed();
        }
    }

    public void reject(UUID restaurantId, UUID orderId, UUID userId) {
        var ticket = ownTicket(restaurantId, orderId, userId);
        switch (ticket.status()) {
            case NEW -> {
                ticket.moveTo(Status.REJECTED);
                outbox.add(Topics.ORDER_REPLIES, new RestaurantRejected(orderId));
            }
            case REJECTED -> { }
            case CANCELLED -> throw closed();
            default -> throw new ApiException(HttpStatus.CONFLICT, "ALREADY_ACCEPTED", "You have already accepted this order.");
        }
    }

    public void ready(UUID restaurantId, UUID orderId, UUID userId) {
        var ticket = ownTicket(restaurantId, orderId, userId);
        switch (ticket.status()) {
            case COOKING -> {
                ticket.moveTo(Status.READY);
                outbox.add(Topics.RESTAURANT_EVENTS, new FoodReady(orderId));
            }
            case READY, COLLECTED -> { }
            default -> throw new ApiException(HttpStatus.CONFLICT, "NOT_COOKING", "This order is not being cooked.");
        }
    }

    private Ticket ownTicket(UUID restaurantId, UUID orderId, UUID userId) {
        menus.checkOwner(restaurantId, userId);
        return tickets.lock(orderId).filter(t -> restaurantId.equals(t.restaurantId())).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "TICKET_NOT_FOUND", "There is no such order."));
    }

    private static ApiException closed() {
        return new ApiException(HttpStatus.CONFLICT, "TICKET_CLOSED", "This order was cancelled or rejected.");
    }
}
