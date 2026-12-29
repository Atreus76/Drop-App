package dropapp.e2e;

import static dropapp.e2e.Api.*;
import static dropapp.e2e.Follower.*;
import static dropapp.e2e.Saga.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Two copies of tracking-service, reached directly on their own ports or through the gateway. */
@Tag("outage")
class Phase4TrackingTest {
    static String customer;
    final List<Driver> drivers = new ArrayList<>();
    final List<String> orders = new ArrayList<>();

    @BeforeAll
    static void shortTimes() {
        Compose.run("stop", "driver-simulator");
        Compose.configure("order-service", Map.of("DRIVER_DEADLINE", "20s"));
        Compose.configure("delivery-service", Map.of("OFFER_TIME", "4s"));
        Compose.configure("tracking-service", Map.of("DRIVER_SILENCE", "6s"));
        pause(6000);
        customer = token(User.CUSTOMER);
    }

    @AfterAll
    static void normalTimes() {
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

    String order() {
        String order = accepted(GOOD_CARD);
        orders.add(order);
        return order;
    }

    /** An order that this driver has accepted and that is being cooked. */
    String orderWith(Driver driver) {
        String order = order();
        until(Duration.ofSeconds(20), () -> "no offer for " + driver, () -> {
            driver.at(0.5);
            return driver.hasOffer(order) ? true : null;
        });
        assertThat(driver.job(order, "accept")).isEqualTo(204);
        await(order, "CONFIRMED");
        return order;
    }

    static void finish(Driver driver, String order) {
        awaitTicket(order, "COOKING");
        assertThat(answer(order, "ready").status()).isEqualTo(204);
        until(Duration.ofSeconds(15), () -> "never ready", () -> driver.job(order, "pickup") == 204 ? true : null);
        assertThat(driver.job(order, "deliver")).isEqualTo(204);
        await(order, "DELIVERED");
    }

    static double lat(double km) {
        return (double) Driver.away(km).get("lat");
    }

    @Test
    @DisplayName("P4-01, P4-02, P4-04 every position reaches the customer on either copy, once and in sequence")
    void bothCopies() {
        Driver driver = driver("Mover", 0.5);
        String order = orderWith(driver);
        driver.at(0.9);
        try (var one = eventually(COPY_1, order, customer); var two = eventually(COPY_2, order, customer);
             var gate = eventually(GATEWAY, order, customer)) {
            var all = List.of(one, two, gate);
            all.forEach(f -> assertThat(f.saw(lat(0.9))).as("the last known one at once").isTrue());
            for (int i = 1; i <= 10; i++) {
                double km = 1 + i / 10.0;
                assertThat(driver.position(i % 2 == 0 ? COPY_1 : COPY_2, Driver.away(km)).status()).isEqualTo(204);
                all.forEach(f -> f.awaitSight(lat(km)));
            }
            for (var follower : all) {
                assertThat(follower.seen).hasSize(11);
                var times = follower.seen.stream().map(p -> Instant.parse(p.get("at").asText())).toList();
                assertThat(times).isSorted().doesNotHaveDuplicates();
            }
            finish(driver, order);
            all.forEach(f -> assertThat(f.awaitClose(10)).isEqualTo(1000));
        }
    }

    @Test
    @DisplayName("P4-05 nobody else may follow the driver")
    void strangers() {
        Driver driver = driver("Watched", 0.5);
        String order = orderWith(driver);
        eventually(GATEWAY, order, customer).close();
        String broken = customer.substring(0, customer.length() - 6) + "AAAAAA";
        for (String host : List.of(GATEWAY, COPY_1)) {
            for (User user : List.of(User.OTHER_CUSTOMER, User.OWNER, User.DRIVER, User.ADMIN)) {
                try (var f = follow(host, order, token(user))) {
                    assertThat(f.awaitClose(8)).as(user.name()).isEqualTo(4404);
                    assertThat(f.seen).isEmpty();
                }
            }
            for (String login : List.of("{\"token\":\"" + broken + "\"}", "{\"token\":\"\"}", "{\"token\":null}", "{}", "[]", "null", "hello", "")) {
                try (var f = connect(host, order).send(login)) {
                    assertThat(f.awaitClose(8)).as(login).isEqualTo(4401);
                    assertThat(f.seen).isEmpty();
                }
            }
            try (var silent = connect(host, order)) {
                driver.at(0.7);
                assertThat(silent.awaitClose(8)).isEqualTo(4401);
                assertThat(silent.seen).isEmpty();
            }
            for (String wrong : List.of(UUID.randomUUID().toString(), "not-an-id")) {
                try (var f = follow(host, wrong, customer)) {
                    assertThat(f.awaitClose(8)).as(wrong).isEqualTo(4404);
                }
            }
        }
        for (String path : List.of("/internal/nearest-drivers?lat=21&lng=105", "/api/tracking/../../internal/nearest-drivers?lat=21&lng=105",
                "/api/tracking/position/%2e%2e/%2e%2e/%2e%2e/internal/nearest-drivers?lat=21&lng=105")) {
            Reply reply = callWithToken(customer, "GET", path, null);
            assertThat(reply.status()).as(path + " " + reply).isGreaterThanOrEqualTo(400);
        }
    }

    @Test
    @DisplayName("P4-06, P4-07, P4-08 each customer sees only their own driver, and only during the delivery")
    void onlyTheOwnDelivery() {
        Driver a = driver("A", 0.5);
        String first = order();
        a.awaitOffer(first);
        try (var early = follow(GATEWAY, first, customer)) {
            assertThat(early.awaitClose(8)).as("before a driver accepted").isEqualTo(4404);
            assertThat(early.seen).isEmpty();
        }
        a.job(first, "accept");
        await(first, "CONFIRMED");
        Driver b = driver("B", 0.5);
        String second = orderWith(b);
        try (var ofFirst = eventually(COPY_1, first, customer); var ofSecond = eventually(COPY_2, second, customer)) {
            a.at(3);
            b.at(4);
            ofFirst.awaitSight(lat(3));
            ofSecond.awaitSight(lat(4));
            pause(500);
            assertThat(ofFirst.saw(lat(4))).isFalse();
            assertThat(ofSecond.saw(lat(3))).isFalse();

            finish(a, first);
            assertThat(ofFirst.awaitClose(10)).isEqualTo(1000);
            int before = ofFirst.seen.size();
            String next = orderWith(a);
            eventually(GATEWAY, next, customer).close();
            a.at(5);
            pause(500);
            assertThat(ofFirst.seen).hasSize(before);
            try (var again = follow(GATEWAY, first, customer)) {
                assertThat(again.awaitClose(8)).as("the finished order").isEqualTo(4404);
                assertThat(again.seen).isEmpty();
            }
        }
    }

    @Test
    @DisplayName("P4-09, P4-10 positions of others, and impossible ones")
    void badPositions() {
        Driver driver = driver("Honest", 0.5);
        String order = orderWith(driver);
        driver.at(0.8);
        try (var follower = eventually(GATEWAY, order, customer)) {
            int before = follower.seen.size();
            var header = Map.of("X-Driver-Id", driver.id());
            Object there = Driver.away(9);
            assertThat(callAt(GATEWAY, null, "PUT", "/api/tracking/position", there, header).status()).isEqualTo(401);
            for (User user : List.of(User.CUSTOMER, User.OWNER, User.ADMIN)) {
                assertThat(callAt(GATEWAY, token(user), "PUT", "/api/tracking/position", there, header).status()).as(user.name()).isEqualTo(403);
            }
            // driver1 may report, but only for driver1.
            assertThat(callAt(GATEWAY, token(User.DRIVER), "PUT", "/api/tracking/position", there, header).status()).isEqualTo(204);
            for (String point : List.of("{}", "{\"lat\":91,\"lng\":0}", "{\"lat\":0,\"lng\":181}", "{\"lat\":\"NaN\",\"lng\":0}",
                    "{\"lat\":1e999,\"lng\":0}", "{\"lat\":null,\"lng\":1}", "[]")) {
                assertThat(driver.position(GATEWAY, new com.fasterxml.jackson.databind.util.RawValue(point)).status()).as(point).isEqualTo(400);
            }
            pause(700);
            assertThat(follower.seen).hasSize(before);
        }
    }

    @Test
    @DisplayName("P4-11 a customer who sends rubbish does not disturb the others")
    void rubbish() throws Exception {
        Driver driver = driver("Calm", 0.5);
        String order = orderWith(driver);
        try (var good = eventually(COPY_1, order, customer)) {
            for (String host : List.of(COPY_1, GATEWAY)) {
                connect(host, order).send("x".repeat(3_000_000));
                var binary = connect(host, order);
                binary.socket.sendBinary(ByteBuffer.wrap(new byte[100_000]), true);
                var chatty = follow(host, order, customer);
                for (int i = 0; i < 200; i++) {
                    chatty.send("{\"token\":\"again\"}");
                }
                connect(host, order).socket.abort();
            }
            driver.at(2.5);
            good.awaitSight(lat(2.5));
        }
    }

    @Test
    @DisplayName("P4-12, P4-13, P4-14 near is not the same as free")
    void nearIsNotFree() {
        Driver busy = driver("Busy", 0.1);
        String first = orderWith(busy);
        Driver gone = driver("Gone", 0.2);
        assertThat(gone.offline()).isEqualTo(204);
        Driver silent = driver("Silent", 0.3);
        pause(6500);
        busy.at(0.1);
        gone.report(Driver.away(0.2));
        Driver tooFar = driver("Too far", 15);
        Driver far = driver("Far", 3);
        String second = order();
        far.awaitOffer(second);
        assertThat(far.job(second, "accept")).isEqualTo(204);
        await(second, "CONFIRMED");
        assertThat(List.of(silent.status(), tooFar.status(), gone.status())).containsExactly("AVAILABLE", "AVAILABLE", "OFFLINE");
        assertThat(read(first).get("driverName").asText()).isEqualTo("Busy");
    }

    @Test
    @DisplayName("P4-03 the copy that a customer is connected to dies")
    void oneCopyDies() {
        Driver driver = driver("Steady", 0.5);
        String order = orderWith(driver);
        for (int port : List.of(8091, 8092)) {
            String dying = "http://localhost:" + port;
            try (var here = eventually(dying, order, customer); var gate = eventually(GATEWAY, order, customer)) {
                Compose.killCopy(port);
                here.awaitClose(5);
                Instant start = Instant.now();
                try (var again = eventually(GATEWAY, order, customer)) {
                    double km = port / 10000.0 + 1;
                    until(Duration.ofSeconds(10), () -> "positions do not arrive", () -> {
                        driver.at(km);
                        return again.saw(lat(km)) ? true : null;
                    });
                    assertThat(Duration.between(start, Instant.now())).isLessThan(Duration.ofSeconds(12));
                }
                Compose.run("up", "-d", "--no-deps", "--no-recreate", "--wait", "tracking-service");
            }
        }
        finish(driver, order);
    }

    @Test
    @DisplayName("P4-15, P4-16 tracking-service is down: orders wait or end at the deadline, deliveries finish")
    void trackingDown() {
        Driver busy = driver("On the road", 0.5);
        String assigned = orderWith(busy);
        Driver free = driver("Free", 0.5);
        Compose.run("kill", "tracking-service");
        String waits;
        try {
            finish(busy, assigned);
            String ends = order();
            assertThat(await(ends, "CANCELLED").get("cancelReason").asText()).isEqualTo("NO_DRIVER");
            waits = order();
            pause(2000);
            assertThat(status(waits)).isEqualTo("FINDING_DRIVER");
        } finally {
            Compose.run("start", "tracking-service");
        }
        until(Duration.ofSeconds(20), () -> "no offer after the return: " + read(waits), () -> {
            free.at(0.5);
            return free.hasOffer(waits) ? true : null;
        });
        assertThat(free.job(waits, "accept")).isEqualTo(204);
        await(waits, "CONFIRMED");
        eventually(GATEWAY, waits, customer).close();
    }

    @Test
    @DisplayName("P4-17 Redis is down, and comes back with and without its data")
    void redisDown() {
        Driver driver = driver("Redis one", 0.5);
        String order = orderWith(driver);
        Compose.run("kill", "redis");
        try {
            Reply reply = driver.position(GATEWAY, Driver.away(1));
            assertThat(reply.status()).isEqualTo(503);
            assertThat(cancel(place()).status()).as("customers do not notice").isEqualTo(200);
        } finally {
            Compose.run("up", "-d", "--no-deps", "--no-recreate", "--wait", "redis");
        }
        until(Duration.ofSeconds(15), () -> "tracking did not recover", () -> {
            driver.at(1.2);
            return true;
        });
        try (var follower = eventually(COPY_1, order, customer)) {
            until(Duration.ofSeconds(15), () -> "live updates did not recover: " + follower.seen, () -> {
                driver.position(COPY_2, Driver.away(1.7));
                return follower.saw(lat(1.7)) ? true : null;
            });
        }
        Compose.run("exec", "-T", "redis", "redis-cli", "flushall");
        finish(driver, order);
        String next = orderWith(driver);
        eventually(GATEWAY, next, customer).close();
    }

    @Test
    @DisplayName("P4-23 Redis comes back under another address")
    void redisMoves() {
        Driver driver = driver("Moving Redis", 0.5);
        String order = orderWith(driver);
        Compose.moveRedis();
        until(Duration.ofSeconds(45), () -> "tracking still uses the old address", () -> {
            for (String copy : List.of(COPY_1, COPY_2)) {
                assertThat(driver.position(copy, Driver.away(1.1)).status()).as(copy).isEqualTo(204);
            }
            return true;
        });
        try (var follower = eventually(COPY_1, order, customer)) {
            until(Duration.ofSeconds(45), () -> "live updates did not recover", () -> {
                driver.position(COPY_2, Driver.away(1.6));
                return follower.saw(lat(1.6)) ? true : null;
            });
        }
        finish(driver, order);
    }

    @Test
    @DisplayName("P4-18 tracking-service does not answer at all")
    void trackingHangs() {
        Driver busy = driver("Quick", 0.5);
        String assigned = orderWith(busy);
        Compose.run("pause", "tracking-service");
        String waits;
        try {
            var waiting = new ArrayList<String>();
            for (int i = 0; i < 5; i++) {
                waiting.add(order());
            }
            waits = waiting.getLast();
            Instant start = Instant.now();
            for (int i = 0; i < 10; i++) {
                assertThat(busy.send("GET", "", null).status()).isEqualTo(200);
                read(assigned);
            }
            assertThat(Duration.between(start, Instant.now())).as("other calls stay fast").isLessThan(Duration.ofSeconds(3));
            finish(busy, assigned);
        } finally {
            Compose.run("unpause", "tracking-service");
        }
        assertThat(await(waits, "FINDING_DRIVER", "CANCELLED")).isNotNull();
        String next = order();
        until(Duration.ofSeconds(20), () -> "no offers after the pause", () -> {
            busy.at(0.5);
            var now = Driver.all().get(busy.id());
            return now.get("status").asText().equals("OFFERED") ? true : null;
        });
        String offered = Driver.all().get(busy.id()).get("orderId").asText();
        busy.job(offered, "accept");
        await(offered, "CONFIRMED", "CANCELLED");
        assertThat(await(next, "CONFIRMED", "CANCELLED")).isNotNull();
    }
}
