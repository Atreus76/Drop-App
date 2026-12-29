package dropapp.e2e;

import static dropapp.e2e.Api.*;
import static dropapp.e2e.Saga.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Kills and stops containers in the middle of orders. */
@Tag("outage")
class Phase2CrashTest {
    static Fleet fleet;

    @BeforeAll
    static void drive() {
        fleet = new Fleet(50);
    }

    @AfterAll
    static void stop() {
        fleet.close();
    }

    @Test
    @DisplayName("P2-10, P2-12, P3-19, P3-20 each service is killed while orders are at every step")
    void killedInTheMiddle() {
        var orders = new LinkedHashMap<String, String>();
        for (String service : List.of("order-service", "payment-service", "restaurant-service", "delivery-service")) {
            var toAccept = new ArrayList<String>();
            for (int i = 0; i < 3; i++) {
                String order = placeAndPay(GOOD_CARD);
                awaitTicket(order, "NEW");
                toAccept.add(order);
            }
            String toCancel = placeAndPay(GOOD_CARD);
            awaitTicket(toCancel, "NEW");
            String toReject = placeAndPay(GOOD_CARD);
            awaitTicket(toReject, "NEW");
            String lost = placeAndPay("pm_sim_chargeTimesOut");
            awaitTicket(lost, "NEW");
            toAccept.add(lost);

            // Everything moves at once, and the service dies a moment later.
            toAccept.forEach(o -> assertThat(answer(o, "accept").status()).isEqualTo(204));
            assertThat(answer(toReject, "reject").status()).isEqualTo(204);
            assertThat(cancel(toCancel).status()).isEqualTo(200);
            String justPaid = placeAndPay("pm_sim_holdTimesOut");
            Compose.run("kill", service);
            Compose.run("start", service);

            toAccept.forEach(o -> orders.put(o, "CONFIRMED"));
            orders.put(toReject, "CANCELLED");
            orders.put(toCancel, "CANCELLED");
            awaitTicket(justPaid, "NEW");
            assertThat(answer(justPaid, "accept").status()).isEqualTo(204);
            orders.put(justPaid, "CONFIRMED");
        }
        orders.forEach((order, end) -> await(order, end));
        orders.forEach((order, end) -> awaitTicket(order, end.equals("CONFIRMED") ? "COOKING" : "GONE"));
        checkMoney(orders.keySet());
    }

    @Test
    @DisplayName("P2-13 restaurant-service is down after the charge")
    void restaurantDownAfterCharge() {
        String order = accepted("pm_sim_chargeTimesOut"); // the lost answer gives us a second to pull the plug
        await(order, "CHARGING", "CONFIRMED");
        Compose.run("kill", "restaurant-service");
        try {
            await(order, "CONFIRMED");
            pause(3000);
            assertThat(status(order)).isEqualTo("CONFIRMED");
        } finally {
            Compose.run("start", "restaurant-service");
        }
        awaitTicket(order, "COOKING");
        checkMoney(List.of(order));
    }

    @Test
    @DisplayName("P2-14 Kafka is down while customers order, pay and cancel")
    void kafkaDown() {
        String waiting = placeAndPay(GOOD_CARD);
        awaitTicket(waiting, "NEW");
        String paid;
        String cancelled;
        Compose.run("stop", "kafka");
        try {
            Instant start = Instant.now();
            paid = placeAndPay(GOOD_CARD);
            cancelled = placeAndPay(GOOD_CARD);
            assertThat(cancel(cancelled).status()).isEqualTo(200);
            assertThat(answer(waiting, "accept").status()).isEqualTo(204);
            assertThat(Duration.between(start, Instant.now())).as("customers do not wait for Kafka").isLessThan(Duration.ofSeconds(5));
        } finally {
            Compose.run("start", "kafka");
        }
        await(Duration.ofSeconds(90), waiting, "CONFIRMED");
        awaitTicket(paid, "NEW");
        answer(paid, "accept");
        await(paid, "CONFIRMED");
        await(cancelled, "CANCELLED");
        checkMoney(List.of(waiting, paid, cancelled));
    }

    @Test
    @DisplayName("P2-28 the database is away for a while")
    void databaseDown() {
        String order = placeAndPay(GOOD_CARD);
        awaitTicket(order, "NEW");
        assertThat(answer(order, "accept").status()).isEqualTo(204);
        Compose.run("restart", "postgres");
        await(Duration.ofSeconds(90), order, "CONFIRMED");
        awaitTicket(order, "COOKING");
        checkMoney(List.of(order));
    }

    @Test
    @DisplayName("P2-02, P2-11, P2-19 nobody pays, or the restaurant never answers, also when order-service is down")
    void deadlines() {
        Compose.configure("order-service", Map.of("PAYMENT_DEADLINE", "6s", "RESTAURANT_DEADLINE", "6s"));
        try {
            String unpaid = place();
            String declined = placeAndPay(BAD_CARD);
            String silent = placeAndPay(GOOD_CARD);
            awaitTicket(silent, "NEW");
            assertThat(await(unpaid, "CANCELLED").get("cancelReason").asText()).isEqualTo("NOT_PAID_IN_TIME");
            assertThat(await(declined, "CANCELLED").get("cancelReason").asText()).isEqualTo("NOT_PAID_IN_TIME");
            assertThat(await(silent, "CANCELLED").get("cancelReason").asText()).isEqualTo("RESTAURANT_NO_ANSWER");
            assertThat(answer(silent, "accept").status()).as("too late").isEqualTo(409);
            assertThat(status(silent)).isEqualTo("CANCELLED");

            String duringCrash = placeAndPay(GOOD_CARD);
            awaitTicket(duringCrash, "NEW");
            Compose.run("kill", "order-service");
            pause(6000);
            Compose.run("start", "order-service");
            assertThat(await(duringCrash, "CANCELLED").get("cancelReason").asText()).isEqualTo("RESTAURANT_NO_ANSWER");
            assertThat(ticket(duringCrash)).isEqualTo("GONE");
            checkMoney(List.of(unpaid, declined, silent, duringCrash));
        } finally {
            Compose.configure("order-service", Map.of());
        }
    }
}
