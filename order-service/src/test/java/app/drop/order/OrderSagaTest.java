package app.drop.order;

import app.drop.messages.DeliveryCommand.AssignDriver;
import app.drop.messages.DeliveryCommand.ReleaseDriver;
import app.drop.messages.DeliveryEvent.DeliveryCompleted;
import app.drop.messages.DeliveryEvent.OrderPickedUp;
import app.drop.messages.Location;
import app.drop.messages.Message;
import app.drop.messages.OrderEvent.OrderCancelled;
import app.drop.messages.OrderEvent.OrderConfirmed;
import app.drop.messages.OrderEvent.OrderDelivered;
import app.drop.messages.OrderEvent.OrderOnTheWay;
import app.drop.messages.OrderReply.AuthorizationCancelled;
import app.drop.messages.OrderReply.CaptureFailed;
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
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/** The test plays the customer, the clock and the other services. Commands are read back from a real Kafka. */
@SpringBootTest
@Import({Containers.class, SentMessages.class})
class OrderSagaTest {

    @Autowired
    OrderSaga saga;
    @Autowired
    OrderRepository orders;
    @Autowired
    SentMessages sent;
    @Autowired
    KafkaTemplate<String, String> kafka;
    @Autowired
    JdbcClient db;

    private final UUID customer = UUID.randomUUID();
    private UUID id;

    @BeforeEach
    void placeAnOrder() {
        id = orders.save(new Order(customer, UUID.randomUUID(), "Bếp Cô Hạnh", new Location(21.0245, 105.857),
                List.of(new OrderLine(UUID.randomUUID(), "Phở", 65_000, 2)), 15_000, "24 Hàng Bài", null, null,
                Duration.ofMinutes(15))).id();
    }

    @Test
    void chargesAfterADriverIsFound() {
        saga.pay(customer, id, "pm_card_visa");
        reply(new PaymentAuthorized(id, 1));
        expect(OrderStatus.WAITING_RESTAURANT, PaymentState.HELD);
        reply(new RestaurantAccepted(id));
        expect(OrderStatus.FINDING_DRIVER, PaymentState.HELD);
        reply(driver());
        expect(OrderStatus.CHARGING, PaymentState.HELD);
        reply(new PaymentCaptured(id));
        expect(OrderStatus.CONFIRMED, PaymentState.CHARGED);
        var now = Instant.parse("2026-12-29T12:00:00Z");
        saga.receiveDeliveryEvent(sent.record(new OrderPickedUp(id, now), UUID.randomUUID()));
        expect(OrderStatus.CONFIRMED, PaymentState.CHARGED);
        saga.receiveDeliveryEvent(sent.record(new DeliveryCompleted(id, now), UUID.randomUUID()));
        expect(OrderStatus.DELIVERED, PaymentState.CHARGED);
        assertThat(order().pickedUpAt()).isEqualTo(now);

        expectSent(AuthorizePayment.class, CapturePayment.class, RequestAcceptance.class, AssignDriver.class,
                StartCooking.class, OrderConfirmed.class, OrderOnTheWay.class, OrderDelivered.class);
        assertThat(sent.about(id)).contains(new AuthorizePayment(id, 1, 145_000, "pm_card_visa"),
                new StartCooking(id, "Quân"));
    }

    @Test
    void aMessageThatArrivesTwiceWorksOnce() {
        waitForRestaurant();
        var messageId = UUID.randomUUID();
        saga.receive(sent.record(new RestaurantAccepted(id), messageId));
        saga.receive(sent.record(new RestaurantAccepted(id), messageId));
        reply(new RestaurantAccepted(id)); // and once more, as a new message
        reply(driver());
        reply(driver());
        reply(new PaymentCaptured(id));
        reply(new PaymentCaptured(id));

        expect(OrderStatus.CONFIRMED, PaymentState.CHARGED);
        expectSent(AuthorizePayment.class, CapturePayment.class, RequestAcceptance.class, AssignDriver.class,
                StartCooking.class, OrderConfirmed.class);
    }

    @Test
    void aRejectedOrderReleasesTheHold() {
        waitForRestaurant();
        reply(new RestaurantRejected(id));
        expect(OrderStatus.CANCELLING, PaymentState.HELD);
        reply(new AuthorizationCancelled(id));
        expect(OrderStatus.CANCELLED, PaymentState.RELEASED);
        expectSent(AuthorizePayment.class, RequestAcceptance.class, CancelAuthorization.class, OrderCancelled.class);
    }

    @Test
    void aRestaurantThatNeverAnswersLosesTheOrder() {
        waitForRestaurant();
        timeIsUp();
        await().untilAsserted(() -> expect(OrderStatus.CANCELLING, PaymentState.HELD));

        reply(new RestaurantAccepted(id)); // too late
        expect(OrderStatus.CANCELLING, PaymentState.HELD);
        reply(new TicketCancelled(id));
        reply(new AuthorizationCancelled(id));

        expect(OrderStatus.CANCELLED, PaymentState.RELEASED);
        assertThat(order().cancelReason()).isEqualTo(CancelReason.RESTAURANT_NO_ANSWER);
        expectSent(AuthorizePayment.class, RequestAcceptance.class, CancelTicket.class, CancelAuthorization.class, OrderCancelled.class);
    }

    @Test
    void anUnpaidOrderEndsWithoutUndoingAnything() {
        timeIsUp();
        await().untilAsserted(() -> expect(OrderStatus.CANCELLED, PaymentState.NONE));
        expectSent(OrderCancelled.class);
    }

    @Test
    void afterADeclineAnotherCardCanBeUsed() {
        saga.pay(customer, id, "pm_card_chargeDeclined");
        assertThatThrownBy(() -> saga.pay(customer, id, "pm_card_visa")).isInstanceOf(ApiException.class);
        reply(new PaymentDeclined(id, 1, "Your card was declined."));
        expect(OrderStatus.PENDING_PAYMENT, PaymentState.DECLINED);

        saga.pay(customer, id, "pm_card_visa");
        reply(new PaymentAuthorized(id, 1)); // about the first card
        expect(OrderStatus.PENDING_PAYMENT, PaymentState.HOLDING);
        reply(new PaymentAuthorized(id, 2));
        expect(OrderStatus.WAITING_RESTAURANT, PaymentState.HELD);
    }

    @Test
    void aHoldThatComesAfterTheCancelIsReleased() {
        saga.pay(customer, id, "pm_card_visa");
        saga.cancel(customer, id);
        saga.cancel(customer, id);
        reply(new PaymentAuthorized(id, 1));
        expect(OrderStatus.CANCELLING, PaymentState.HOLDING);
        reply(new AuthorizationCancelled(id));
        expect(OrderStatus.CANCELLED, PaymentState.RELEASED);
        expectSent(AuthorizePayment.class, CancelAuthorization.class, OrderCancelled.class);

        reply(new PaymentAuthorized(id, 1));
        expectSent(AuthorizePayment.class, CancelAuthorization.class, OrderCancelled.class, CancelAuthorization.class);
    }

    @Test
    void cannotBeCancelledOnceTheChargeIsOnItsWay() {
        waitForDriver();
        reply(driver());
        assertThatThrownBy(() -> saga.cancel(customer, id)).hasMessageContaining("409");
        expect(OrderStatus.CHARGING, PaymentState.HELD);
    }

    @Test
    void withoutADriverEverythingIsUndoneLastStepFirst() {
        waitForDriver();
        timeIsUp();
        await().untilAsserted(() -> expect(OrderStatus.CANCELLING, PaymentState.HELD));
        assertThat(order().undoing()).isEqualTo(Order.UndoStep.DRIVER);
        reply(new DriverReleased(id));
        assertThat(order().undoing()).isEqualTo(Order.UndoStep.TICKET);
        reply(new TicketCancelled(id));
        assertThat(order().undoing()).isEqualTo(Order.UndoStep.HOLD);
        reply(new AuthorizationCancelled(id));

        expect(OrderStatus.CANCELLED, PaymentState.RELEASED);
        assertThat(order().cancelReason()).isEqualTo(CancelReason.NO_DRIVER);
        expectSent(AuthorizePayment.class, RequestAcceptance.class, AssignDriver.class,
                ReleaseDriver.class, CancelTicket.class, CancelAuthorization.class, OrderCancelled.class);
    }

    @Test
    void aDriverWhoAcceptsJustAfterTheCancelIsFreed() {
        waitForDriver();
        saga.cancel(customer, id);
        reply(driver()); // was on its way while the customer cancelled
        expect(OrderStatus.CANCELLING, PaymentState.HELD);
        reply(new DriverReleased(id));
        reply(new TicketCancelled(id));
        reply(new AuthorizationCancelled(id));
        expect(OrderStatus.CANCELLED, PaymentState.RELEASED);
        expectSent(AuthorizePayment.class, RequestAcceptance.class, AssignDriver.class,
                ReleaseDriver.class, CancelTicket.class, CancelAuthorization.class, OrderCancelled.class);
    }

    @Test
    void aFailedChargeUndoesDriverTicketAndHold() {
        waitForDriver();
        reply(driver());
        reply(new CaptureFailed(id, "Your bank refused the charge."));
        reply(new DriverReleased(id));
        reply(new TicketCancelled(id));
        reply(new AuthorizationCancelled(id));
        expect(OrderStatus.CANCELLED, PaymentState.RELEASED);
        assertThat(order().paymentMessage()).isEqualTo("Your bank refused the charge.");
    }

    @Test
    void anUnreadableMessageDoesNotStopTheOthers() {
        kafka.send(Topics.ORDER_REPLIES, id.toString(), "this is not JSON");
        saga.pay(customer, id, "pm_card_visa");
        var good = sent.record(new PaymentAuthorized(id, 1), UUID.randomUUID());
        kafka.send(new ProducerRecord<>(Topics.ORDER_REPLIES, null, id.toString(), good.value(), good.headers()));
        await().untilAsserted(() -> expect(OrderStatus.WAITING_RESTAURANT, PaymentState.HELD));
    }

    private void waitForRestaurant() {
        saga.pay(customer, id, "pm_card_visa");
        reply(new PaymentAuthorized(id, 1));
    }

    private void waitForDriver() {
        waitForRestaurant();
        reply(new RestaurantAccepted(id));
    }

    private DriverAssigned driver() {
        return new DriverAssigned(id, UUID.randomUUID(), "Quân");
    }

    private void reply(Message message) {
        saga.receive(sent.record(message, UUID.randomUUID()));
    }

    private void timeIsUp() {
        db.sql("UPDATE orders SET deadline = now() WHERE id = ?").param(id).update();
    }

    private Order order() {
        return orders.findById(id).orElseThrow();
    }

    private void expect(OrderStatus status, PaymentState payment) {
        assertThat(order().status()).isEqualTo(status);
        assertThat(order().paymentState()).isEqualTo(payment);
    }

    /** Exactly these. The sequence is not checked, because topics do not wait for each other. */
    private void expectSent(Class<?>... types) {
        await().untilAsserted(() -> assertThat(sent.about(id)).extracting(m -> (Object) m.getClass())
                .containsExactlyInAnyOrderElementsOf(Arrays.asList((Object[]) types)));
        assertThat(db.sql("SELECT count(*) FROM outbox WHERE order_id = ?").param(id).query(Long.class).single()).isZero();
    }
}
