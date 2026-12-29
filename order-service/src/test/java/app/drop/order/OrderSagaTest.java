package app.drop.order;

import app.drop.messages.Message;
import app.drop.messages.OrderEvent.OrderCancelled;
import app.drop.messages.OrderEvent.OrderConfirmed;
import app.drop.messages.OrderReply.AuthorizationCancelled;
import app.drop.messages.OrderReply.CaptureFailed;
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
        id = orders.save(new Order(customer, UUID.randomUUID(), "Bếp Cô Hạnh",
                List.of(new OrderLine(UUID.randomUUID(), "Phở", 65_000, 2)), 15_000, "24 Hàng Bài", null, null,
                Duration.ofMinutes(15))).id();
    }

    @Test
    void chargesAfterTheRestaurantAccepts() {
        saga.pay(customer, id, "pm_card_visa");
        reply(new PaymentAuthorized(id, 1));
        expect(OrderStatus.WAITING_RESTAURANT, PaymentState.HELD);
        reply(new RestaurantAccepted(id));
        expect(OrderStatus.CHARGING, PaymentState.HELD);
        reply(new PaymentCaptured(id));
        expect(OrderStatus.CONFIRMED, PaymentState.CHARGED);

        expectSent(AuthorizePayment.class, CapturePayment.class, RequestAcceptance.class, StartCooking.class, OrderConfirmed.class);
        assertThat(sent.about(id)).contains(new AuthorizePayment(id, 1, 145_000, "pm_card_visa"));
    }

    @Test
    void aMessageThatArrivesTwiceWorksOnce() {
        waitForRestaurant();
        var messageId = UUID.randomUUID();
        saga.receive(sent.record(new RestaurantAccepted(id), messageId));
        saga.receive(sent.record(new RestaurantAccepted(id), messageId));
        reply(new RestaurantAccepted(id)); // and once more, as a new message
        reply(new PaymentCaptured(id));
        reply(new PaymentCaptured(id));

        expect(OrderStatus.CONFIRMED, PaymentState.CHARGED);
        expectSent(AuthorizePayment.class, CapturePayment.class, RequestAcceptance.class, StartCooking.class, OrderConfirmed.class);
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
        waitForRestaurant();
        reply(new RestaurantAccepted(id));
        assertThatThrownBy(() -> saga.cancel(customer, id)).hasMessageContaining("409");
        expect(OrderStatus.CHARGING, PaymentState.HELD);
    }

    @Test
    void aFailedChargeUndoesTicketAndHold() {
        waitForRestaurant();
        reply(new RestaurantAccepted(id));
        reply(new CaptureFailed(id, "Your bank refused the charge."));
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
