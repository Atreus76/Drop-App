package dropapp.e2e;

import static dropapp.e2e.Saga.*;
import static org.assertj.core.api.Assertions.assertThat;

import dropapp.e2e.FakeStripe.Trouble;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** payment-service with its real Stripe code, against a Stripe that misbehaves. */
@Tag("outage")
class Phase2StripeTest {
    static FakeStripe stripe;
    static Fleet fleet;

    @BeforeAll
    static void useFakeStripe() throws Exception {
        stripe = new FakeStripe();
        fleet = new Fleet(20);
        Compose.configure("payment-service", Map.of("STRIPE_SECRET_KEY", "sk_test_fake", "STRIPE_READ_TIMEOUT", "2s",
                "STRIPE_API_BASE", "http://host.docker.internal:" + FakeStripe.PORT, "PAYMENT_RETRY_DELAY", "500ms"));
    }

    @AfterAll
    static void backToSimulatedCards() {
        Compose.configure("payment-service", Map.of());
        stripe.close();
        fleet.close();
    }

    @Test
    @DisplayName("P2-01 with Stripe: the right amount, held first and charged later")
    void goesWell() {
        String order = placeAndPay(GOOD_CARD);
        awaitTicket(order, "NEW");
        assertThat(stripe.money(order)).containsExactly("create");
        assertThat(stripe.intentOf(order).asked()).containsEntry("amount", String.valueOf(TOTAL))
                .containsEntry("currency", "vnd").containsEntry("capture_method", "manual")
                .containsEntry("confirm", "true").containsEntry("payment_method", GOOD_CARD);
        answer(order, "accept");
        await(order, "CONFIRMED");
        assertThat(stripe.money(order)).containsExactly("create", "capture");
    }

    @Test
    @DisplayName("P2-05 Stripe charges, but the answer gets lost")
    void chargeAnswerLost() {
        chargeWith(Trouble.LOSES_ANSWER);
    }

    @Test
    @DisplayName("P2-06 Stripe never hears of the charge")
    void chargeRequestLost() {
        chargeWith(Trouble.LOSES_REQUEST);
    }

    @Test
    @DisplayName("P2-24 Stripe charges, answers 500, and repeats that 500 for the same key")
    void chargeAnswers500() {
        chargeWith(Trouble.SAVES_500);
    }

    @Test
    @DisplayName("P2-31 Stripe answers 500 and has not charged")
    void chargeFails500() {
        chargeWith(Trouble.FAILS_500);
    }

    @Test
    @DisplayName("P2-29 Stripe is too busy for a moment")
    void tooBusy() {
        chargeWith(Trouble.TOO_BUSY);
    }

    private void chargeWith(Trouble trouble) {
        String order = placeAndPay(GOOD_CARD);
        awaitTicket(order, "NEW");
        stripe.trouble("capture", order, trouble);
        answer(order, "accept");
        await(Duration.ofSeconds(30), order, "CONFIRMED");
        assertThat(stripe.money(order)).containsExactly("create", "capture");
    }

    @Test
    @DisplayName("P2-07 the answer to the hold gets lost")
    void holdAnswerLost() {
        String order = place();
        stripe.trouble("create", order, Trouble.LOSES_ANSWER);
        pay(order, GOOD_CARD);
        awaitTicket(order, "NEW");
        assertThat(stripe.callsFor("create", order)).isGreaterThan(1);
        assertThat(stripe.money(order)).as("one hold").containsExactly("create");
        cancel(order);
        await(order, "CANCELLED");
        assertThat(stripe.money(order)).containsExactly("create", "cancel");
    }

    @Test
    @DisplayName("P2-04 Stripe declines the card, then takes another one")
    void declined() {
        String order = place();
        stripe.trouble("create", order, Trouble.DECLINES);
        pay(order, BAD_CARD);
        until(Duration.ofSeconds(20), () -> "not declined: " + read(order),
                () -> read(order).get("paymentState").asText().equals("DECLINED") ? true : null);
        assertThat(read(order).get("paymentMessage").asText()).contains("declined");
        stripe.trouble("create", order, Trouble.TOO_BUSY);
        assertThat(pay(order, GOOD_CARD).status()).isEqualTo(202);
        awaitTicket(order, "NEW");
        assertThat(stripe.money(order)).containsExactly("create");
        cancel(order);
        await(order, "CANCELLED");
    }

    @Test
    @DisplayName("P2-18 the customer cancels while Stripe is still thinking about the hold")
    void lateHold() {
        String order = place();
        stripe.delay("create", order, 1500);
        pay(order, GOOD_CARD);
        until(Duration.ofSeconds(10), () -> "Stripe was never asked", () -> stripe.callsFor("create", order) > 0 ? true : null);
        assertThat(cancel(order).status()).isEqualTo(200);
        await(order, "CANCELLED");
        until(Duration.ofSeconds(10), () -> "hold still open: " + stripe.money(order),
                () -> stripe.money(order).equals(java.util.List.of("create", "cancel")) ? true : null);
        assertThat(ticket(order)).isEqualTo("GONE");
    }

    @Test
    @DisplayName("P2-30 releasing the hold: the answer gets lost, or is a repeated 500")
    void releaseTrouble() {
        for (Trouble trouble : new Trouble[] {Trouble.LOSES_ANSWER, Trouble.SAVES_500, Trouble.FAILS_500}) {
            String order = placeAndPay(GOOD_CARD);
            awaitTicket(order, "NEW");
            stripe.trouble("cancel", order, trouble);
            cancel(order);
            await(Duration.ofSeconds(30), order, "CANCELLED");
            assertThat(stripe.money(order)).containsExactly("create", "cancel");
        }
    }

    @Test
    @DisplayName("P2-12 payment-service dies after Stripe has charged and before it reads the answer")
    void killedWhileCharging() {
        String order = placeAndPay(GOOD_CARD);
        awaitTicket(order, "NEW");
        stripe.trouble("capture", order, Trouble.LOSES_ANSWER);
        answer(order, "accept");
        until(Duration.ofSeconds(20), () -> "never charged", () -> stripe.money(order).contains("capture") ? true : null);
        Compose.run("kill", "payment-service");
        Compose.run("start", "payment-service");
        await(order, "CONFIRMED");
        assertThat(stripe.money(order)).containsExactly("create", "capture");
    }
}
