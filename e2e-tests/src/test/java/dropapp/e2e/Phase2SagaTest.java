package dropapp.e2e;

import static dropapp.e2e.Api.*;
import static dropapp.e2e.Saga.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** The saga while every service is up. */
class Phase2SagaTest {
    static Messages messages;
    static Fleet fleet;

    @BeforeAll
    static void listen() {
        messages = new Messages();
        fleet = new Fleet(60);
    }

    @AfterAll
    static void stop() throws Exception {
        fleet.close();
        messages.close();
    }

    @Test
    @DisplayName("P2-01 hold, accept, charge, cook")
    void goesWell() {
        String order = placeAndPay(GOOD_CARD);
        assertThat(await(order, "WAITING_RESTAURANT").get("canCancel").asBoolean()).isTrue();
        assertThat(money(order)).as("not charged before the restaurant accepts").containsExactly("HOLD");
        awaitTicket(order, "NEW");
        assertThat(answer(order, "ready").status()).as("cannot be ready before cooking").isEqualTo(409);
        assertThat(answer(order, "accept").status()).isEqualTo(204);
        assertThat(await(order, "CONFIRMED").get("canCancel").asBoolean()).isFalse();
        awaitTicket(order, "COOKING");
        assertThat(money(order)).containsExactly("HOLD", "CHARGE");
        messages.await(order, "OrderConfirmed");
        assertThat(messages.count(order, "StartCooking")).isEqualTo(1);
        assertThat(answer(order, "ready").status()).isEqualTo(204);
        messages.await(order, "FoodReady");
        // P2-16
        Reply late = cancel(order);
        assertThat(late.status()).isEqualTo(409);
        assertThat(late.json().get("code").asText()).isEqualTo("TOO_LATE_TO_CANCEL");
        assertThat(status(order)).isEqualTo("CONFIRMED");
        assertThat(pay(order, GOOD_CARD).status()).as("cannot pay twice").isEqualTo(409);
        checkMoney(List.of(order));
    }

    @Test
    @DisplayName("P2-03 the restaurant rejects")
    void rejected() {
        String order = placeAndPay(GOOD_CARD);
        awaitTicket(order, "NEW");
        assertThat(answer(order, "reject").status()).isEqualTo(204);
        assertThat(await(order, "CANCELLED").get("cancelReason").asText()).isEqualTo("RESTAURANT_REJECTED");
        assertThat(money(order)).containsExactly("HOLD", "RELEASE");
        assertThat(answer(order, "accept").status()).as("no second thoughts").isEqualTo(409);
        assertThat(status(order)).isEqualTo("CANCELLED");
    }

    @Test
    @DisplayName("P2-04 a declined card, then a good one")
    void declined() {
        String order = placeAndPay(BAD_CARD);
        until(java.time.Duration.ofSeconds(20), () -> "not declined: " + read(order),
                () -> read(order).get("paymentState").asText().equals("DECLINED") ? true : null);
        assertThat(messages.count(order, "RequestAcceptance")).as("the restaurant is not asked").isZero();
        assertThat(ticket(order)).isEqualTo("GONE");
        assertThat(pay(order, GOOD_CARD).status()).isEqualTo(202);
        awaitTicket(order, "NEW");
        assertThat(cancel(order).status()).isEqualTo(200);
        checkMoney(List.of(order));
    }

    @Test
    @DisplayName("P2-05 (simulated) the answers to the hold and the charge get lost")
    void lostAnswers() {
        String hold = accepted("pm_sim_holdTimesOut");
        String charge = accepted("pm_sim_chargeTimesOut");
        await(hold, "CONFIRMED");
        await(charge, "CONFIRMED");
        checkMoney(List.of(hold, charge));
    }

    @Test
    @DisplayName("P2-25 the bank refuses the charge although the hold worked")
    void chargeRefused() {
        String order = accepted("pm_sim_chargeFails");
        assertThat(await(order, "CANCELLED").get("cancelReason").asText()).isEqualTo("CHARGE_FAILED");
        assertThat(messages.count(order, "StartCooking")).isZero();
        assertThat(ticket(order)).isEqualTo("GONE");
        checkMoney(List.of(order));
    }

    @Test
    @DisplayName("P2-15, P2-20 the customer cancels at each step where it is allowed")
    void cancelled() {
        String unpaid = place();
        String holding = placeAndPay("pm_sim_holdTimesOut");
        assertThat(cancel(holding).status()).isEqualTo(200);
        String waiting = placeAndPay(GOOD_CARD);
        awaitTicket(waiting, "NEW");
        for (String order : List.of(unpaid, holding, waiting)) {
            assertThat(cancel(order).status()).isEqualTo(200);
            assertThat(cancel(order).status()).as("cancelling twice").isEqualTo(200);
            assertThat(await(order, "CANCELLED").get("cancelReason").asText()).isEqualTo("CUSTOMER");
            assertThat(ticket(order)).isEqualTo("GONE");
            assertThat(pay(order, GOOD_CARD).status()).isEqualTo(409);
        }
        checkMoney(List.of(unpaid, holding, waiting));
    }

    @Test
    @DisplayName("P2-17, P3-08 the customer cancels at the moment the restaurant accepts")
    void cancelMeetsAccept() throws Exception {
        var orders = new ArrayList<String>();
        for (int i = 0; i < 20; i++) {
            orders.add(placeAndPay(GOOD_CARD));
        }
        String customer = token(User.CUSTOMER);
        String owner = token(User.OWNER);
        try (var threads = Executors.newCachedThreadPool()) {
            for (int i = 0; i < orders.size(); i++) {
                String order = orders.get(i);
                int headStart = i * 25; // a driver has to accept too, which takes a moment, so give the accept more and more of a lead
                awaitTicket(order, "NEW");
                var replies = threads.invokeAll(List.<Callable<Reply>>of(
                        () -> callWithToken(owner, "POST", TICKETS + "/" + order + "/accept", null),
                        () -> {
                            pause(headStart);
                            return callWithToken(customer, "POST", ORDERS + "/" + order + "/cancel", null);
                        }));
                Reply cancel = replies.get(1).get();
                String end = await(order, "CONFIRMED", "CANCELLED").get("status").asText();
                assertThat(end).as("the answer to the customer was " + cancel)
                        .isEqualTo(cancel.status() == 200 ? "CANCELLED" : "CONFIRMED");
                if (end.equals("CANCELLED")) {
                    assertThat(ticket(order)).isEqualTo("GONE");
                } else {
                    awaitTicket(order, "COOKING");
                }
            }
        }
        checkMoney(orders);
    }

    @Test
    @DisplayName("P2-08, P2-09 everything is delivered twice")
    void duplicates() {
        messages.repeatEverything = true;
        String good = accepted(GOOD_CARD);
        String refused = accepted("pm_sim_chargeFails");
        String cancelled = placeAndPay(GOOD_CARD);
        awaitTicket(cancelled, "NEW");
        cancel(cancelled);
        await(good, "CONFIRMED");
        await(refused, "CANCELLED");
        await(cancelled, "CANCELLED");
        messages.repeatEverything = false;
        awaitTicket(good, "COOKING");
        answer(good, "ready");
        messages.await(good, "FoodReady");

        // Later still, Kafka goes back and delivers it all again; first with the same IDs, then as if they were new.
        for (String order : List.of(good, refused, cancelled)) {
            var before = read(order);
            String ticket = ticket(order);
            var sent = messages.of(order);
            for (var record : sent) {
                messages.send(record, Messages.id(record));
            }
            for (var record : sent) {
                messages.send(record, UUID.randomUUID().toString());
            }
            pause(2000);
            assertThat(read(order)).isEqualTo(before);
            if (!order.equals(good)) {
                assertThat(ticket(order)).isEqualTo(ticket);
            }
        }
        checkMoney(List.of(good, refused, cancelled));
    }

    @Test
    @DisplayName("P2-26 a late copy of a cancel does not reach a kitchen that is cooking")
    void strayCancel() {
        String order = accepted(GOOD_CARD);
        awaitTicket(order, "COOKING");
        messages.send("payment.commands", order, "{\"type\":\"CancelAuthorization\",\"orderId\":\"" + order + "\"}", UUID.randomUUID().toString());
        pause(1500);
        assertThat(status(order)).isEqualTo("CONFIRMED");
        checkMoney(List.of(order));
    }

    @Test
    @DisplayName("P2-21 messages that can never be processed are put aside, and the rest goes on")
    void poison() {
        String order = place();
        for (String topic : List.of("payment.commands", "restaurant.commands", "order.replies")) {
            // The same key as the real order, so they stand in the same queue.
            messages.send(topic, order, "this is not JSON", UUID.randomUUID().toString());
            messages.send(topic, order, "{\"type\":\"NoSuchType\",\"orderId\":\"" + order + "\"}", UUID.randomUUID().toString());
            messages.send(topic, order, "{\"type\":\"CapturePayment\"}", null);
        }
        assertThat(pay(order, GOOD_CARD).status()).isEqualTo(202);
        awaitTicket(order, "NEW");
        answer(order, "accept");
        await(order, "CONFIRMED");
        until(java.time.Duration.ofSeconds(20), () -> "not all put aside",
                () -> messages.seen.stream().filter(r -> order.equals(r.key()) && r.topic().endsWith(".dead")).count() >= 9 ? true : null);
        checkMoney(List.of(order));
    }

    @Test
    @DisplayName("P2-23 nobody else touches the order")
    void strangers() {
        String order = placeAndPay(GOOD_CARD);
        awaitTicket(order, "NEW");
        String other = RESTAURANTS + "/22222222-2222-2222-2222-222222222222/tickets";
        for (String what : List.of("accept", "reject", "ready")) {
            assertThat(as(User.OTHER_OWNER, "POST", TICKETS + "/" + order + "/" + what, null).status()).isIn(403, 404);
            assertThat(as(User.OTHER_OWNER, "POST", other + "/" + order + "/" + what, null).status()).isIn(403, 404);
            assertThat(as(User.CUSTOMER, "POST", TICKETS + "/" + order + "/" + what, null).status()).isEqualTo(403);
        }
        assertThat(as(User.OTHER_OWNER, "GET", TICKETS, null).status()).isIn(403, 404);
        assertThat(as(User.OTHER_CUSTOMER, "POST", ORDERS + "/" + order + "/cancel", null).status()).isIn(403, 404);
        assertThat(as(User.OTHER_CUSTOMER, "POST", ORDERS + "/" + order + "/payment", Map.of("paymentMethod", GOOD_CARD)).status()).isIn(403, 404);
        for (User user : List.of(User.CUSTOMER, User.OWNER, User.DRIVER)) {
            assertThat(as(user, "GET", "/api/payments/" + order, null).status()).isEqualTo(403);
        }
        assertThat(status(order)).isEqualTo("WAITING_RESTAURANT");
        cancel(order);
        checkMoney(List.of(order));
    }

    @Test
    @DisplayName("P2-27 paying twice at once makes one hold")
    void payTwice() throws Exception {
        String order = place();
        String customer = token(User.CUSTOMER);
        try (var threads = Executors.newFixedThreadPool(6)) {
            var replies = threads.invokeAll(java.util.Collections.nCopies(6, (Callable<Reply>) () ->
                    callWithToken(customer, "POST", ORDERS + "/" + order + "/payment", Map.of("paymentMethod", GOOD_CARD))));
            int yes = 0;
            for (var reply : replies) {
                assertThat(reply.get().status()).as(reply.get().toString()).isIn(202, 409);
                yes += reply.get().status() == 202 ? 1 : 0;
            }
            assertThat(yes).isEqualTo(1);
        }
        for (String bad : new String[] {"", " ", "x".repeat(5000), "a\u0000b"}) {
            assertThat(pay(place(), bad).status()).as("card '%s'", bad.length() > 9 ? "long" : bad).isEqualTo(400);
        }
        awaitTicket(order, "NEW");
        cancel(order);
        checkMoney(List.of(order));
    }
}
