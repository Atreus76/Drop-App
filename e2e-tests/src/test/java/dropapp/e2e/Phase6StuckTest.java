package dropapp.e2e;

import static dropapp.e2e.Api.*;
import static dropapp.e2e.Saga.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The list of stuck orders: true, complete, and sending a step again never does it twice. */
@Tag("outage")
class Phase6StuckTest {
    static final String STUCK = "/api/admin/orders/stuck";
    static final Map<String, String> SHORT = Map.of("STUCK_AFTER", "5s");
    final List<String> orders = new ArrayList<>();
    Driver driver;

    @BeforeAll
    static void start() {
        Compose.run("stop", "driver-simulator");
        Compose.configure("order-service", SHORT);
        Compose.configure("tracking-service", Map.of("DRIVER_SILENCE", "6s"));
        pause(6000);
    }

    @AfterAll
    static void stop() {
        Compose.configure("order-service", Map.of());
        Compose.configure("tracking-service", Map.of());
    }

    @BeforeEach
    void goOnline() {
        driver = Driver.named("Pusher").online(0.5);
    }

    @AfterEach
    void everythingAddsUp() {
        checkMoney(orders);
        Driver.checkNobodyIsStuck();
        driver.offline();
    }

    String keep(String order) {
        orders.add(order);
        return order;
    }

    static List<JsonNode> list() {
        Reply reply = as(User.ADMIN, "GET", STUCK, null);
        assertThat(reply.status()).as(reply.toString()).isEqualTo(200);
        var all = new ArrayList<JsonNode>();
        reply.json().forEach(all::add);
        return all;
    }

    static JsonNode entry(String order) {
        return list().stream().filter(o -> o.get("orderId").asText().equals(order)).findFirst().orElse(null);
    }

    static JsonNode awaitStuck(String order, String status, String reason, String money, boolean canResend) {
        JsonNode e = until(Duration.ofSeconds(30), () -> order + " should be stuck with " + reason + " but is " + entry(order) + " " + read(order), () -> {
            JsonNode now = entry(order);
            return now != null && now.get("why").get("code").asText().equals(reason) ? now : null;
        });
        assertThat(e.get("status").asText()).as(e.toString()).isEqualTo(status);
        assertThat(e.get("paymentState").asText()).as(e.toString()).isEqualTo(money);
        assertThat(e.get("canResend").asBoolean()).as(e.toString()).isEqualTo(canResend);
        assertThat(Duration.between(Instant.parse(e.get("waitingSince").asText()), Instant.now())).isBetween(Duration.ofSeconds(4), Duration.ofSeconds(90));
        return e;
    }

    static void awaitMoving(String order) {
        until(Duration.ofSeconds(45), () -> "still stuck: " + entry(order), () -> entry(order) == null ? true : null);
    }

    static int resend(String order) {
        return as(User.ADMIN, "POST", "/api/admin/orders/" + order + "/resend", null).status();
    }

    /** Two impatient admins with fast fingers. */
    static void resendManyTimes(String order) throws Exception {
        try (var threads = Executors.newCachedThreadPool()) {
            for (var one : threads.invokeAll(Collections.nCopies(10, (Callable<Integer>) () -> resend(order)))) {
                assertThat(one.get()).isEqualTo(202);
            }
        }
    }

    static void up(String service) {
        Compose.run("up", "-d", "--no-deps", "--no-recreate", "--wait", service);
    }

    /** The service never sees what was sent to it so far. */
    static void lose(String service, String topic) {
        until(Duration.ofSeconds(40), () -> "the group is still in use", () -> {
            try {
                var p = new ProcessBuilder("docker", "exec", "drop-app-kafka-1", "/opt/kafka/bin/kafka-consumer-groups.sh", "--bootstrap-server", "localhost:9092",
                        "--group", service, "--topic", topic, "--reset-offsets", "--to-latest", "--execute").redirectErrorStream(true).start();
                String out = new String(p.getInputStream().readAllBytes());
                return p.waitFor() == 0 && !out.contains("Error") ? true : null;
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        });
    }

    String finding(String card) {
        String order = keep(accepted(card));
        await(order, "FINDING_DRIVER");
        until(Duration.ofSeconds(20), () -> "no offer", () -> {
            driver.at(0.5);
            return driver.hasOffer(order) ? true : null;
        });
        return order;
    }

    @Test
    @DisplayName("P6-11, P6-13 payment-service is down, before the hold and before the charge")
    void paymentDown() throws Exception {
        String charging = finding(GOOD_CARD);
        String patient = keep(placeAndPay(GOOD_CARD));
        await(patient, "WAITING_RESTAURANT");
        String unpaid = keep(place());
        Compose.run("kill", "payment-service");
        String holding = keep(placeAndPay(GOOD_CARD));
        assertThat(driver.job(charging, "accept")).isEqualTo(204);
        awaitStuck(charging, "CHARGING", "SERVICE_DOWN", "HELD", true);
        awaitStuck(holding, "PENDING_PAYMENT", "SERVICE_DOWN", "HOLDING", false);
        assertThat(resend(holding)).isEqualTo(409);
        resendManyTimes(charging);
        up("payment-service");
        await(charging, "CONFIRMED");
        await(holding, "WAITING_RESTAURANT");
        awaitMoving(charging);
        awaitMoving(holding);
        assertThat(money(charging)).containsExactly("HOLD", "CHARGE");
        assertThat(entry(patient)).as("waits for the restaurant within its time").isNull();
        assertThat(entry(unpaid)).as("waits for the customer").isNull();
        assertThat(cancel(patient).status()).isEqualTo(200);
        assertThat(cancel(unpaid).status()).isEqualTo(200);
        assertThat(cancel(holding).status()).isEqualTo(200);
        Phase4TrackingTest.finish(driver, charging);
        assertThat(resend(charging)).isEqualTo(409);
    }

    @Test
    @DisplayName("P6-11, P6-13 restaurant-service is down after the charge, and during a cancellation")
    void restaurantDown() throws Exception {
        String order = finding(GOOD_CARD);
        String waiting = keep(placeAndPay(GOOD_CARD));
        await(waiting, "WAITING_RESTAURANT");
        awaitTicket(waiting, "NEW");
        Compose.run("kill", "restaurant-service");
        assertThat(driver.job(order, "accept")).isEqualTo(204);
        assertThat(cancel(waiting).status()).isEqualTo(200);
        awaitStuck(order, "CONFIRMED", "SERVICE_DOWN", "CHARGED", true);
        assertThat(awaitStuck(waiting, "CANCELLING", "SERVICE_DOWN", "HELD", true).get("undoing").asText()).isEqualTo("TICKET");
        resendManyTimes(order);
        resendManyTimes(waiting);
        up("restaurant-service");
        await(waiting, "CANCELLED");
        awaitTicket(order, "COOKING");
        until(Duration.ofSeconds(20), () -> "not told", () -> resend(order) == 409 ? true : null);
        Phase4TrackingTest.finish(driver, order);
        assertThat(entry(order)).isNull();
        assertThat(resend(waiting)).isEqualTo(409);
    }

    @Test
    @DisplayName("P6-11, P6-13 delivery-service is down while a driver must be freed")
    void deliveryDown() throws Exception {
        String order = finding("pm_sim_chargeFails");
        Compose.run("stop", "payment-service"); // so that delivery-service is gone before the charge fails
        assertThat(driver.job(order, "accept")).isEqualTo(204);
        await(order, "CHARGING");
        Compose.run("kill", "delivery-service");
        up("payment-service");
        assertThat(awaitStuck(order, "CANCELLING", "SERVICE_DOWN", "HELD", true).get("undoing").asText()).isEqualTo("DRIVER");
        resendManyTimes(order);
        up("delivery-service");
        await(order, "CANCELLED");
        assertThat(money(order)).containsExactly("HOLD", "RELEASE");
    }

    @Test
    @DisplayName("P6-14, P6-17 a command is lost for good, and the admin sends it again")
    void lost() throws Exception {
        String order = finding("pm_sim_holdTimesOut"); // the hold needed two tries, which says nothing about the charge
        Compose.run("stop", "payment-service");
        assertThat(driver.job(order, "accept")).isEqualTo(204);
        await(order, "CHARGING");
        pause(1500);
        lose("payment-service", "payment.commands");
        up("payment-service");
        awaitStuck(order, "CHARGING", "NO_REPLY", "HELD", true);
        Compose.run("stop", "restaurant-service");
        resendManyTimes(order);
        await(order, "CONFIRMED");
        pause(1500);
        lose("restaurant-service", "restaurant.commands");
        up("restaurant-service");
        awaitStuck(order, "CONFIRMED", "NO_REPLY", "CHARGED", true);
        assertThat(ticket(order)).isEqualTo("ACCEPTED");
        resendManyTimes(order);
        awaitTicket(order, "COOKING");
        Phase4TrackingTest.finish(driver, order);
        assertThat(money(order)).containsExactly("HOLD", "CHARGE");
    }

    @Test
    @DisplayName("P6-26 Kafka is down: the message is still here, and pressing the button adds nothing")
    void kafkaDown() throws Exception {
        String order = keep(placeAndPay(GOOD_CARD));
        await(order, "WAITING_RESTAURANT");
        Compose.run("stop", "kafka");
        try {
            assertThat(cancel(order).status()).isEqualTo(200);
            awaitStuck(order, "CANCELLING", "MESSAGE_NOT_SENT", "HELD", false);
            resendManyTimes(order);
        } finally {
            up("kafka");
        }
        await(order, "CANCELLED");
        awaitMoving(order);
    }

    @Test
    @DisplayName("P6-26 the card provider does not answer")
    void providerSilent() throws Exception {
        Compose.configure("payment-service", Map.of("STRIPE_SECRET_KEY", "sk_test_fake", "STRIPE_READ_TIMEOUT", "1s",
                "STRIPE_API_BASE", "http://host.docker.internal:" + FakeStripe.PORT, "PAYMENT_RETRY_DELAY", "300ms"));
        try {
            String order = placeAndPay(GOOD_CARD);
            awaitStuck(order, "PENDING_PAYMENT", "PROVIDER_NO_ANSWER", "HOLDING", false);
            try (var stripe = new FakeStripe()) {
                await(order, "WAITING_RESTAURANT");
                awaitMoving(order);
                assertThat(cancel(order).status()).isEqualTo(200);
                await(order, "CANCELLED");
                assertThat(stripe.money(order)).containsExactly("create", "cancel");
            }
        } finally {
            Compose.configure("payment-service", Map.of());
        }
    }

    @Test
    @DisplayName("P6-12, P6-26 the food is not collected, then not delivered")
    void people() {
        Compose.configure("order-service", Map.of("STUCK_AFTER", "5s", "STUCK_AFTER_WORK", "12s"));
        try {
            slowPeople();
        } finally {
            Compose.configure("order-service", SHORT);
        }
    }

    private void slowPeople() {
        String order = finding(GOOD_CARD);
        assertThat(driver.job(order, "accept")).isEqualTo(204);
        awaitTicket(order, "COOKING");
        pause(6000);
        assertThat(entry(order)).as("cooking takes its time").isNull();
        assertThat(resend(order)).isEqualTo(409);
        awaitStuck(order, "CONFIRMED", "NOT_COLLECTED", "CHARGED", false);
        assertThat(answer(order, "ready").status()).isEqualTo(204);
        until(Duration.ofSeconds(20), () -> "not picked up", () -> driver.job(order, "pickup") == 204 ? true : null);
        awaitMoving(order);
        awaitStuck(order, "CONFIRMED", "NOT_DELIVERED", "CHARGED", false);
        assertThat(driver.job(order, "deliver")).isEqualTo(204);
        await(order, "DELIVERED");
        assertThat(entry(order)).isNull();
    }

    @Test
    @DisplayName("P6-15, P6-28 only an admin, and only what makes sense")
    void whoMay() {
        String order = keep(placeAndPay(GOOD_CARD));
        await(order, "WAITING_RESTAURANT");
        String path = "/api/admin/orders/" + order + "/resend";
        for (User user : List.of(User.CUSTOMER, User.OWNER, User.DRIVER)) {
            assertThat(as(user, "GET", STUCK, null).status()).as(user.name()).isEqualTo(403);
            assertThat(as(user, "POST", path, null).status()).as(user.name()).isEqualTo(403);
        }
        assertThat(callWithToken(null, "GET", STUCK, null).status()).isEqualTo(401);
        assertThat(callWithToken(null, "POST", path, null).status()).isEqualTo(401);
        assertThat(resend(order)).isEqualTo(409);
        assertThat(resend(UUID.randomUUID().toString())).isEqualTo(404);
        assertThat(resend("abc")).isEqualTo(400);
        assertThat(cancel(order).status()).isEqualTo(200);
        await(order, "CANCELLED");
        assertThat(resend(order)).isEqualTo(409);
    }

    @Test
    @DisplayName("P6-16 110 stuck orders, a service that hangs, and order-service restarts")
    void many() {
        Compose.run("pause", "payment-service");
        try {
            var ids = new ArrayList<String>();
            for (int i = 0; i < 110; i++) {
                ids.add(keep(placeAndPay(GOOD_CARD)));
            }
            until(Duration.ofSeconds(30), () -> "only " + list().size(), () -> list().stream().filter(o -> ids.contains(o.get("orderId").asText())).count() == 100 ? true : null);
            Instant start = Instant.now();
            var before = list();
            assertThat(before).hasSize(100);
            assertThat(Duration.between(start, Instant.now())).isLessThan(Duration.ofSeconds(4));
            assertThat(before).allSatisfy(o -> assertThat(o.get("why").get("code").asText()).isEqualTo("SERVICE_DOWN"));
            assertThat(before.stream().map(o -> o.get("orderId").asText()).toList()).as("the longest wait first").isEqualTo(ids.subList(0, 100));
            Compose.run("kill", "order-service");
            up("order-service");
            assertThat(until(Duration.ofSeconds(20), () -> "", Phase6StuckTest::list)).isEqualTo(before);
        } finally {
            Compose.run("unpause", "payment-service");
        }
        until(Duration.ofSeconds(60), () -> "still " + list().size(), () -> list().stream().noneMatch(o -> orders.contains(o.get("orderId").asText())) ? true : null);
        orders.forEach(o -> assertThat(cancel(o).status()).isEqualTo(200));
    }
}
