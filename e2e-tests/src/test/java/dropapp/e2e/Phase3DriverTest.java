package dropapp.e2e;

import static dropapp.e2e.Api.*;
import static dropapp.e2e.Saga.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Each test plays its own drivers, with short times. Start the stack with DRIVERS=0. */
@Tag("outage")
class Phase3DriverTest {
    static Messages messages;
    final List<Driver> drivers = new ArrayList<>();
    final List<String> orders = new ArrayList<>();

    @BeforeAll
    static void shortTimes() {
        Compose.run("stop", "driver-simulator");
        Compose.configure("order-service", Map.of("DRIVER_DEADLINE", "10s"));
        Compose.configure("delivery-service", Map.of("OFFER_TIME", "2s"));
        Compose.configure("tracking-service", Map.of("DRIVER_SILENCE", "5s"));
        pause(5000); // drivers of earlier tests fall silent
        messages = new Messages();
    }

    @AfterAll
    static void normalTimes() throws Exception {
        messages.close();
        Compose.configure("order-service", Map.of());
        Compose.configure("delivery-service", Map.of());
        Compose.configure("tracking-service", Map.of());
    }

    @AfterEach
    void everythingAddsUp() {
        checkMoney(orders);
        Driver.checkNobodyIsStuck();
        drivers.forEach(Driver::offline);
    }

    Driver driver(String name, double km) {
        Driver driver = Driver.named(name).online(km);
        drivers.add(driver);
        return driver;
    }

    String order(String card) {
        String order = accepted(card);
        orders.add(order);
        return order;
    }

    @Test
    @DisplayName("P3-01, P3-02, P3-14, P3-15 the nearest driver brings the food")
    void goesWell() {
        Driver far = driver("Far", 3);
        Driver near = driver("Near", 0.5);
        String order = order(GOOD_CARD);
        near.awaitOffer(order);
        JsonNode job = near.at(0.5).get("job");
        assertThat(job.get("status").asText()).isEqualTo("OFFERED");
        assertThat(job.get("deliveryAddress").asText()).isEqualTo("24 Hàng Bài, Hà Nội");
        assertThat(job.get("driverNote").asText()).isEqualTo("Blue gate, second floor");
        assertThat(money(order)).as("not charged before a driver accepts").containsExactly("HOLD");
        assertThat(near.job(order, "pickup")).isEqualTo(409);
        assertThat(near.job(order, "deliver")).isEqualTo(409);

        assertThat(near.job(order, "accept")).isEqualTo(204);
        assertThat(near.job(order, "accept")).as("twice").isEqualTo(204);
        assertThat(near.job(order, "decline")).as("too late to decline").isEqualTo(409);
        assertThat(await(order, "CONFIRMED").get("driverName").asText()).isEqualTo("Near");
        awaitTicket(order, "COOKING");
        assertThat(near.job(order, "pickup")).as("not ready").isEqualTo(409);
        assertThat(near.job(order, "deliver")).as("not picked up").isEqualTo(409);
        assertThat(answer(order, "ready").status()).isEqualTo(204);
        until(Duration.ofSeconds(10), () -> "never ready", () -> near.job(order, "pickup") == 204 ? true : null);
        assertThat(near.job(order, "pickup")).as("twice").isEqualTo(204);
        until(Duration.ofSeconds(10), () -> "never picked up", () -> read(order).get("pickedUpAt").isNull() ? null : true);
        awaitTicket(order, "GONE");

        // P3-23
        messages.send("delivery.commands", order, "{\"type\":\"ReleaseDriver\",\"orderId\":\"" + order + "\"}", UUID.randomUUID().toString());
        until(Duration.ofSeconds(30), () -> "the stray release was not put aside",
                () -> messages.seen.stream().anyMatch(r -> r.topic().equals("delivery.commands.dead") && order.equals(r.key())) ? true : null);
        assertThat(near.status()).isEqualTo("BUSY");

        assertThat(near.job(order, "deliver")).isEqualTo(204);
        assertThat(near.job(order, "deliver")).as("twice").isEqualTo(204);
        assertThat(await(order, "DELIVERED").get("deliveredAt").isNull()).isFalse();
        assertThat(cancel(order).status()).isEqualTo(409);
        messages.await(order, "OrderDelivered");
        assertThat(messages.count(order, "DeliveryCompleted")).isEqualTo(1);
        near.awaitStatus("AVAILABLE");
        assertThat(far.status()).isEqualTo("AVAILABLE");
    }

    @Test
    @DisplayName("P3-03, P3-04 decline, silence, then somebody accepts")
    void nextDriver() {
        Driver first = driver("First", 0.5);
        Driver second = driver("Second", 1);
        Driver third = driver("Third", 1.5);
        String order = order(GOOD_CARD);
        first.awaitOffer(order);
        assertThat(first.job(order, "decline")).isEqualTo(204);
        second.awaitOffer(order);
        assertThat(first.job(order, "accept")).as("declined").isEqualTo(409);
        third.at(1.5); // still there; after 5 silent seconds nobody would ask them
        third.awaitOffer(order); // the second one never answers
        assertThat(second.job(order, "accept")).as("too late").isEqualTo(409);
        assertThat(third.job(order, "accept")).isEqualTo(204);
        assertThat(await(order, "CONFIRMED").get("driverName").asText()).isEqualTo("Third");
        assertThat(first.status()).isEqualTo("AVAILABLE");
        assertThat(second.status()).isEqualTo("AVAILABLE");
    }

    @Test
    @DisplayName("P3-05, P3-07 nobody accepts, and an accept that comes too late")
    void nobody() {
        Driver only = driver("Only", 1);
        String order = order(GOOD_CARD);
        only.awaitOffer(order);
        only.job(order, "decline");
        only.at(1);
        assertThat(await(order, "CANCELLED").get("cancelReason").asText()).isEqualTo("NO_DRIVER");
        assertThat(ticket(order)).isEqualTo("GONE");

        String cancelled = order(GOOD_CARD);
        only.online(1);
        only.awaitOffer(cancelled);
        assertThat(cancel(cancelled).status()).isEqualTo(200);
        await(cancelled, "CANCELLED");
        assertThat(only.job(cancelled, "accept")).isEqualTo(409);
        assertThat(only.status()).isEqualTo("AVAILABLE");
        String next = order(GOOD_CARD);
        only.at(1);
        only.awaitOffer(next);
        assertThat(only.job(next, "accept")).as("free for another job").isEqualTo(204);
        await(next, "CONFIRMED");
    }

    @Test
    @DisplayName("P3-06 a driver comes online while the order is waiting")
    void newcomer() {
        String order = order(GOOD_CARD);
        await(order, "FINDING_DRIVER");
        pause(3000);
        Driver late = driver("Late", 2);
        late.awaitOffer(order);
        assertThat(late.job(order, "accept")).isEqualTo(204);
        await(order, "CONFIRMED");
    }

    @Test
    @DisplayName("P3-08 the driver accepts at the moment the customer cancels")
    void acceptMeetsCancel() throws Exception {
        String customer = token(User.CUSTOMER);
        var ends = new HashSet<String>();
        try (var threads = Executors.newCachedThreadPool()) {
            for (int i = 0; i < 16; i++) {
                int round = i;
                Driver driver = driver("Racer " + i, 1);
                String order = order(GOOD_CARD);
                driver.awaitOffer(order);
                var replies = threads.invokeAll(List.<Callable<Integer>>of(
                        () -> driver.job(order, "accept"),
                        () -> {
                            pause(round * 15L);
                            return callWithToken(customer, "POST", ORDERS + "/" + order + "/cancel", null).status();
                        }));
                String end = await(order, "CONFIRMED", "CANCELLED").get("status").asText();
                ends.add(end);
                assertThat(end).isEqualTo(replies.get(1).get() == 200 ? "CANCELLED" : "CONFIRMED");
                driver.awaitStatus(end.equals("CONFIRMED") ? "BUSY" : "AVAILABLE");
                driver.offline();
            }
        }
        assertThat(ends).as("the test saw both ends").hasSize(2);
    }

    @Test
    @DisplayName("P3-09 two orders want the same driver")
    void sameDriver() {
        Driver near = driver("Near", 0.2);
        Driver far = driver("Far", 4);
        String a = order(GOOD_CARD);
        String b = order(GOOD_CARD);
        until(Duration.ofSeconds(10), () -> "not both offered", () ->
                near.status().equals("OFFERED") && far.status().equals("OFFERED") ? true : null);
        String nearOrder = near.hasOffer(a) ? a : b;
        String farOrder = nearOrder.equals(a) ? b : a;
        assertThat(far.job(nearOrder, "accept")).as("somebody else's job").isEqualTo(409);
        assertThat(near.job(nearOrder, "accept")).isEqualTo(204);
        assertThat(far.job(farOrder, "accept")).isEqualTo(204);
        await(a, "CONFIRMED");
        await(b, "CONFIRMED");
    }

    @Test
    @DisplayName("P3-10 20 orders, 5 drivers")
    void tooFewDrivers() throws Exception {
        for (int i = 0; i < 5; i++) {
            driver("Busy " + i, 1 + i);
        }
        var placed = new ArrayList<String>();
        for (int i = 0; i < 20; i++) {
            placed.add(placeAndPay(GOOD_CARD));
        }
        orders.addAll(placed);
        for (String order : placed) {
            awaitTicket(order, "NEW");
        }
        placed.forEach(o -> answer(o, "accept"));
        var served = new HashSet<String>();
        until(Duration.ofSeconds(40), () -> "not all settled", () -> {
            var all = Driver.all();
            for (Driver driver : drivers) {
                var now = all.get(driver.id());
                if (now.get("status").asText().equals("OFFERED") && driver.job(now.get("orderId").asText(), "accept") == 204) {
                    assertThat(served.add(now.get("orderId").asText())).isTrue();
                }
                driver.at(1);
            }
            return placed.stream().allMatch(o -> List.of("CONFIRMED", "CANCELLED").contains(status(o))) ? true : null;
        });
        assertThat(placed.stream().filter(o -> status(o).equals("CONFIRMED"))).hasSize(5);
        assertThat(drivers).allMatch(d -> d.status().equals("BUSY"));
    }

    @Test
    @DisplayName("P3-11 the charge fails after a driver accepted")
    void chargeFails() {
        Driver driver = driver("Unlucky", 1);
        String order = order("pm_sim_chargeFails");
        driver.awaitOffer(order);
        assertThat(driver.job(order, "accept")).isEqualTo(204);
        assertThat(await(order, "CANCELLED").get("cancelReason").asText()).isEqualTo("CHARGE_FAILED");
        driver.awaitStatus("AVAILABLE");
        var types = messages.of(order).stream().map(Messages::type).toList();
        messages.await(order, "OrderCancelled");
        assertThat(messages.of(order).stream().sorted(java.util.Comparator.comparing(r -> r.timestamp())).map(Messages::type)
                .filter(t -> List.of("DriverReleased", "TicketCancelled", "AuthorizationCancelled").contains(t)).toList())
                .as(types.toString()).containsExactly("DriverReleased", "TicketCancelled", "AuthorizationCancelled");
    }

    @Test
    @DisplayName("P3-12, P3-13 silent drivers and drivers who want to leave")
    void silentAndLeaving() {
        Driver silent = driver("Silent", 0.2);
        pause(5500);
        Driver awake = driver("Awake", 3);
        String order = order(GOOD_CARD);
        until(Duration.ofSeconds(15), () -> "no offer for " + order, () -> {
            awake.at(3); // a phone that is awake reports all the time
            return awake.hasOffer(order) ? true : null;
        });
        assertThat(silent.status()).isEqualTo("AVAILABLE");
        assertThat(awake.offline()).as("offline with an offer").isEqualTo(409);
        assertThat(awake.job(order, "accept")).isEqualTo(204);
        assertThat(awake.offline()).as("offline with a job").isEqualTo(409);
        await(order, "CONFIRMED");
        awaitTicket(order, "COOKING");
        pause(6000); // silent for too long, but with a job
        answer(order, "ready");
        until(Duration.ofSeconds(10), () -> "never ready", () -> awake.job(order, "pickup") == 204 ? true : null);
        awake.online(1); // the phone restarted
        assertThat(awake.at(1).get("job").get("status").asText()).isEqualTo("PICKED_UP");
        assertThat(awake.job(order, "deliver")).isEqualTo(204);
        await(order, "DELIVERED");
        assertThat(awake.offline()).isEqualTo(204);
        assertThat(awake.status()).isEqualTo("OFFLINE");
    }

    @Test
    @DisplayName("P3-27 a crowd of drivers near the restaurant just went home (D18)")
    void crowdWentHome() {
        for (int i = 0; i < 120; i++) {
            assertThat(Driver.named("Home " + i).online(0.3).offline()).isEqualTo(204);
        }
        pause(5500);
        Driver free = driver("Still here", 3);
        String order = order(GOOD_CARD);
        until(Duration.ofSeconds(15), () -> "no offer for " + order, () -> {
            free.at(3);
            return free.hasOffer(order) ? true : null;
        });
        assertThat(free.job(order, "accept")).isEqualTo(204);
        await(order, "CONFIRMED");
        awaitTicket(order, "COOKING");
        answer(order, "ready");
        until(Duration.ofSeconds(10), () -> "never ready", () -> free.job(order, "pickup") == 204 ? true : null);
        assertThat(free.job(order, "deliver")).isEqualTo(204);
        await(order, "DELIVERED");
    }

    @Test
    @DisplayName("P3-16, P3-17 nobody else drives for this driver")
    void strangers() {
        Driver driver = driver("Owner of the job", 1);
        Driver other = driver("Other", 5);
        String order = order(GOOD_CARD);
        driver.awaitOffer(order);
        var header = Map.of("X-Driver-Id", driver.id());
        for (String step : List.of("accept", "decline", "pickup", "deliver")) {
            assertThat(other.job(order, step)).as(step).isIn(403, 404, 409);
            String path = "/api/driver/job/" + order + "/" + step;
            assertThat(callWithToken(token(User.DRIVER), "POST", path, null, header).status()).as("driver1 " + step).isIn(403, 404, 409);
            assertThat(callWithToken(token(User.CUSTOMER), "POST", path, null, header).status()).isEqualTo(403);
            assertThat(callWithToken(token(User.OWNER), "POST", path, null, header).status()).isEqualTo(403);
            assertThat(callWithToken(null, "POST", path, null, header).status()).isEqualTo(401);
        }
        for (User user : List.of(User.CUSTOMER, User.OWNER, User.DRIVER)) {
            assertThat(as(user, "GET", "/api/drivers", null).status()).isEqualTo(403);
        }
        assertThat(driver.job(order, "accept")).as("still theirs").isEqualTo(204);
        await(order, "CONFIRMED");
        assertThat(driver.job(UUID.randomUUID().toString(), "accept")).as("unknown order").isIn(404, 409);
        assertThat(driver.job("not-an-id", "accept")).isIn(400, 404);
    }

    @Test
    @DisplayName("P3-18 impossible positions and names")
    void badInput() {
        Driver driver = driver("Lost", 1);
        for (String point : List.of("{}", "{\"lat\":91,\"lng\":0}", "{\"lat\":0,\"lng\":-181}", "{\"lat\":\"x\",\"lng\":0}",
                "{\"lat\":\"NaN\",\"lng\":0}", "{\"lat\":1e999,\"lng\":0}", "{\"lat\":null,\"lng\":1}")) {
            assertThat(driver.position(GATEWAY, json(point)).status()).as(point).isEqualTo(400);
        }
        for (String name : List.of("", " ", "\u00a0", "a\u0000", "x".repeat(121))) {
            assertThat(driver.send("PUT", "/online", Map.of("name", name)).status()).isEqualTo(400);
        }
        assertThat(Driver.named("Never online").at(1).get("status").asText()).isEqualTo("OFFLINE");
    }

    private static Object json(String text) {
        try {
            return new com.fasterxml.jackson.databind.util.RawValue(text);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    @Test
    @DisplayName("P3-21 delivery-service is down when the restaurant accepts, until after the deadline")
    void deliveryServiceDown() {
        Driver driver = driver("Waiting", 1);
        Compose.run("stop", "delivery-service");
        String order;
        try {
            order = order(GOOD_CARD);
            await(order, "FINDING_DRIVER");
            until(Duration.ofSeconds(20), () -> "no deadline: " + read(order), () -> status(order).equals("CANCELLING") ? true : null);
        } finally {
            Compose.run("start", "delivery-service");
        }
        assertThat(await(order, "CANCELLED").get("cancelReason").asText()).isEqualTo("NO_DRIVER");
        assertThat(driver.status()).isNotEqualTo("BUSY");
    }

    @Test
    @DisplayName("P3-19, P3-20 Kafka, then delivery-service, then order-service die while a driver is asked or driving")
    void deathDuringTheSearch() {
        Driver first = driver("First", 0.5);
        String a = order(GOOD_CARD);
        first.awaitOffer(a);
        Compose.run("stop", "kafka");
        try {
            assertThat(first.job(a, "accept")).as("drivers do not wait for Kafka").isEqualTo(204);
        } finally {
            Compose.run("start", "kafka");
        }
        // The deadline may win here; money and driver must agree with the end either way.
        String end = await(Duration.ofSeconds(60), a, "CONFIRMED", "CANCELLED").get("status").asText();
        first.awaitStatus(end.equals("CONFIRMED") ? "BUSY" : "AVAILABLE");

        Driver second = driver("Second", 0.5);
        String b = order(GOOD_CARD);
        until(Duration.ofSeconds(15), () -> "nobody asked", () -> Driver.all().values().stream()
                .anyMatch(d -> d.get("orderId").asText().equals(b)) ? true : null);
        Compose.run("kill", "delivery-service");
        Compose.run("up", "-d", "--no-deps", "--no-recreate", "--wait", "delivery-service");
        until(Duration.ofSeconds(40), () -> "search stopped: " + read(b), () -> {
            for (Driver driver : List.of(first, second)) {
                driver.at(0.5);
                if (driver.hasOffer(b)) {
                    driver.job(b, "accept");
                }
            }
            return List.of("CONFIRMED", "CANCELLED").contains(status(b)) ? true : null;
        });
        if (status(b).equals("CANCELLED")) {
            return; // the restart took longer than the deadline; everythingAddsUp checks the rest
        }
        Driver courier = first.name().equals(read(b).get("driverName").asText()) ? first : second;
        awaitTicket(b, "COOKING");
        answer(b, "ready");
        until(Duration.ofSeconds(10), () -> "never ready", () -> courier.job(b, "pickup") == 204 ? true : null);
        Compose.run("kill", "order-service");
        try {
            assertThat(courier.job(b, "deliver")).as("delivering while order-service is down").isEqualTo(204);
        } finally {
            Compose.run("start", "order-service");
        }
        until(Duration.ofSeconds(60), () -> "never delivered", () -> as(User.CUSTOMER, "GET", ORDERS + "/" + b, null).status() == 200 ? true : null);
        await(Duration.ofSeconds(60), b, "DELIVERED");
        assertThat(read(b).get("pickedUpAt").isNull()).isFalse();
    }

    @Test
    @DisplayName("P3-22 everything about a delivery arrives twice")
    void duplicates() {
        messages.repeatEverything = true;
        Driver driver = driver("Twice", 1);
        String order = order(GOOD_CARD);
        driver.awaitOffer(order);
        driver.job(order, "accept");
        awaitTicket(order, "COOKING");
        answer(order, "ready");
        until(Duration.ofSeconds(10), () -> "never ready", () -> driver.job(order, "pickup") == 204 ? true : null);
        driver.job(order, "deliver");
        await(order, "DELIVERED");
        messages.repeatEverything = false;
        JsonNode before = read(order);
        for (var record : messages.of(order)) {
            messages.send(record, Messages.id(record));
        }
        pause(2000);
        assertThat(read(order)).isEqualTo(before);
        assertThat(driver.status()).isEqualTo("AVAILABLE");
    }
}
