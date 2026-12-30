package dropapp.e2e;

import static dropapp.e2e.Api.*;
import static dropapp.e2e.Saga.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Traces and metrics tell the truth, tell no secrets, and no order needs them. */
@Tag("outage")
class Phase6ObserveTest {
    final List<String> orders = new ArrayList<>();
    Driver driver;

    @BeforeAll
    static void start() {
        Compose.run("stop", "driver-simulator");
        Compose.configure("tracking-service", Map.of("DRIVER_SILENCE", "6s"));
        pause(6000);
        until(Duration.ofSeconds(40), () -> "start the stack, and these tests, with COMPOSE_FILE=docker-compose.yml:docker-compose.observe.yml",
                () -> Observed.number("count(count by (job) (process_uptime_milliseconds))") == 9 ? true : null);
    }

    @AfterAll
    static void stop() {
        Compose.configure("tracking-service", Map.of());
    }

    @BeforeEach
    void goOnline() {
        driver = Driver.named("Tracer").online(0.5);
    }

    @AfterEach
    void everythingAddsUp() {
        checkMoney(orders);
        Driver.checkNobodyIsStuck();
        driver.offline();
    }

    String offered() {
        String order = accepted(GOOD_CARD);
        orders.add(order);
        until(Duration.ofSeconds(20), () -> "no offer", () -> {
            driver.at(0.5);
            return driver.hasOffer(order) ? true : null;
        });
        return order;
    }

    String delivered() {
        String order = offered();
        assertThat(driver.job(order, "accept")).isEqualTo(204);
        await(order, "CONFIRMED");
        Phase4TrackingTest.finish(driver, order);
        return order;
    }

    static void awaitServices(String order, String step, String... services) {
        until(Duration.ofSeconds(25), () -> step + " only reached " + Observed.services(order, step), () ->
                Observed.services(order, step).containsAll(Set.of(services)) ? true : null);
    }

    @Test
    @DisplayName("P6-01, P6-02, P6-04 each press can be followed through all services, also past a crash, and tells no secrets")
    void traces() throws Exception {
        String order = offered();
        pause(6000); // a service that is killed takes the spans of its last 5 seconds with it
        Compose.run("kill", "payment-service");
        assertThat(driver.job(order, "accept")).isEqualTo(204);
        await(order, "CHARGING");
        pause(2000);
        Compose.run("up", "-d", "--no-deps", "--no-recreate", "--wait", "payment-service");
        await(order, "CONFIRMED");
        Phase4TrackingTest.finish(driver, order);
        awaitServices(order, "/api/orders/{orderId}/payment", "gateway", "order-service", "payment-service", "restaurant-service");
        awaitServices(order, "/tickets/{orderId}/accept", "gateway", "restaurant-service", "order-service", "delivery-service");
        awaitServices(order, "/api/driver/job/{orderId}/accept", "gateway", "delivery-service", "order-service", "payment-service", "restaurant-service", "notification-service");
        awaitServices(order, "/api/driver/job/{orderId}/deliver", "gateway", "delivery-service", "order-service", "notification-service", "review-service");

        String all = Observed.traces(order).toString();
        for (String secret : List.of("eyJ", "Bearer", "password", GOOD_CARD, "customer1@", "customer1", "Hàng Bài", "Blue gate", "driver-simulator", "21.0", "105.8")) {
            assertThat(all.contains(secret)).as("\"" + secret + "\" in a trace").isFalse();
        }
        var p = new ProcessBuilder("docker", "compose", "logs", "--no-color", "--since", "2m", "gateway", "order-service", "payment-service", "restaurant-service",
                "delivery-service", "tracking-service", "notification-service", "review-service").directory(new File("..")).redirectErrorStream(true).start();
        String logs = new String(p.getInputStream().readAllBytes());
        assertThat(logs).contains("order-service");
        for (String secret : List.of("eyJ", "Bearer ey", GOOD_CARD, "customer1@", "Hàng Bài", "Blue gate")) {
            assertThat(logs.contains(secret)).as("\"" + secret + "\" in a log").isFalse();
        }
    }

    @Test
    @DisplayName("P6-03, P6-05 what fails can be seen, and strange trace headers harm nobody")
    void failures() {
        String order = placeAndPay(BAD_CARD);
        orders.add(order);
        until(Duration.ofSeconds(20), () -> "not declined", () -> read(order).get("paymentState").asText().equals("DECLINED") ? true : null);
        assertThat(as(User.ADMIN, "POST", "/api/admin/orders/" + order + "/resend", null).status()).isEqualTo(409);
        assertThat(as(User.OWNER, "POST", "/api/admin/orders/" + order + "/resend", null).status()).isEqualTo(403);
        until(Duration.ofSeconds(25), () -> "no 409 in the traces", () -> Observed.traces(order).values().stream().flatMap(List::stream)
                .anyMatch(s -> "409".equals(s.attribute("status"))) ? true : null);
        String token = token(User.CUSTOMER);
        for (String header : List.of("x", "00-0-0-00", "00-" + "0".repeat(32) + "-" + "0".repeat(16) + "-01", "ff-" + "a".repeat(32) + "-" + "b".repeat(16) + "-01",
                "00-" + "Z".repeat(32) + "-" + "b".repeat(16) + "-01", "a".repeat(1500), "00-" + "a".repeat(32) + "-" + "b".repeat(16) + "-01-" + "c".repeat(1500), "'; DROP TABLE outbox; --")) {
            var headers = Map.of("traceparent", header, "tracestate", header, "baggage", "order.id=" + header);
            Reply placed = callAt(GATEWAY, token, "POST", ORDERS, Api.order(RESTAURANT, List.of(line(PHO(), 1))), headers);
            assertThat(placed.status()).as(header + " " + placed).isEqualTo(201);
            String id = placed.json().get("id").asText();
            assertThat(callAt(GATEWAY, token, "GET", ORDERS + "/" + id, null, headers).status()).isEqualTo(200);
            assertThat(callAt(GATEWAY, token, "POST", ORDERS + "/" + id + "/payment", Map.of("paymentMethod", GOOD_CARD), headers).status()).isEqualTo(202);
            await(id, "WAITING_RESTAURANT");
            assertThat(cancel(id).status()).isEqualTo(200);
            await(id, "CANCELLED");
        }
        assertThat(cancel(order).status()).isEqualTo(200);
        for (String path : List.of("/api/orders/%", "/api/orders/%zz", "/api/orders/a;b=c", "/api/driver;x", "/api//orders", "/api/orders/..%2f")) {
            assertThat(rawStatus(path)).as(path).isBetween(400, 499);
        }
    }

    static String PHO() {
        return "11111111-0000-0000-0000-000000000001";
    }

    /** Java's own client refuses to send some of these. */
    static int rawStatus(String path) {
        try (var socket = new java.net.Socket("localhost", 8080)) {
            socket.getOutputStream().write(("GET " + path + " HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n").getBytes());
            return Integer.parseInt(new String(socket.getInputStream().readAllBytes()).split(" ")[1]);
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    @DisplayName("P6-06, P6-07, P6-08 metrics of all services, right numbers, and no series per order")
    void metrics() {
        assertThat(Observed.number("count(count by (job) (last_over_time(process_uptime_milliseconds[40s])))")).isEqualTo(9);
        assertThat(Observed.number("count(process_uptime_milliseconds{job=\"tracking-service\"} > 0)")).isGreaterThanOrEqualTo(2);
        String confirmed = "saga_step_milliseconds_count{step=\"CONFIRMED\"}";
        String placed = "http_server_requests_milliseconds_count{job=\"order-service\",uri=\"/api/orders\",method=\"POST\",status=\"201\"}";
        // The first use of a step makes its series.
        delivered();
        pause(22_000);
        double before = Observed.number(confirmed);
        double placedBefore = Observed.number(placed);
        double seriesBefore = Observed.number("count({__name__=~\".+\",job!=\"\"})");
        for (int i = 0; i < 3; i++) {
            delivered();
        }
        String nobody = null;
        for (int i = 0; i < 150; i++) {
            as(User.CUSTOMER, "GET", ORDERS + "/" + UUID.randomUUID(), null);
            callWithToken(nobody, "GET", "/api/nothing/" + UUID.randomUUID(), null);
            callWithToken(nobody, "GET", RESTAURANTS + "/" + UUID.randomUUID() + "/menu", null);
        }
        until(Duration.ofSeconds(30), () -> before + " and then " + Observed.number(confirmed), () -> Observed.number(confirmed) == before + 3 ? true : null);
        assertThat(Observed.number(placed)).isEqualTo(placedBefore + 3);
        pause(12_000);
        assertThat(Observed.number("count({__name__=~\".+\",job!=\"\"})") - seriesBefore).as("new series").isLessThan(1500);
        assertThat(Observed.number("count({__name__=~\"http_server.*_count\",uri=~\".*[0-9a-f]{8}-.*\"})")).isZero();
    }

    @Test
    @DisplayName("P6-09 numbers and inner pages are not open to the world")
    void closed() {
        assertThat(callWithToken(null, "GET", "/actuator", null).json().get("_links").properties()).extracting(Map.Entry::getKey)
                .allMatch(name -> name.equals("self") || name.startsWith("health"));
        for (String token : new String[] {null, token(User.CUSTOMER)}) {
            for (String path : List.of("/actuator/metrics", "/actuator/prometheus", "/actuator/env", "/actuator/heapdump", "/api/actuator/metrics",
                    "/internal/nearest-drivers?lat=21&lng=105", "/api/admin", "/api/admin/orders", "/api/orders/../../actuator/env")) {
                assertThat(callWithToken(token, "GET", path, null).status()).as(path).isIn(400, 401, 403, 404);
            }
        }
    }

    @Test
    @DisplayName("P6-14 a message that is put aside is counted on the dashboard")
    void deadLetter() {
        String expression = "round(sum(increase(messages_dead_total[1h]))) or vector(0)"; // as in drop.json
        double before = Observed.number(expression);
        double countBefore = Observed.number("messages_dead_total");
        try (var messages = new Messages()) {
            messages.send("payment.commands", UUID.randomUUID().toString(), "not a message", UUID.randomUUID().toString());
            until(Duration.ofSeconds(60), () -> "not counted at all", () -> Observed.number("messages_dead_total") > countBefore ? true : null);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
        until(Duration.ofSeconds(40), () -> "the counter is at " + Observed.number("messages_dead_total") + ", but the dashboard shows " + Observed.number(expression),
                () -> Observed.number(expression) > before ? true : null);
    }

    @Test
    @DisplayName("P6-10 the trace and metric servers hang, then are gone, while people order")
    void collectorsAway() {
        Instant start = Instant.now();
        delivered();
        Duration normal = Duration.between(start, Instant.now());
        Compose.run("pause", "jaeger", "prometheus");
        try {
            for (int i = 0; i < 4; i++) {
                start = Instant.now();
                delivered();
                assertThat(Duration.between(start, Instant.now())).as("with hanging servers").isLessThan(normal.plusSeconds(4));
            }
            pause(15_000);
        } finally {
            Compose.run("unpause", "jaeger", "prometheus");
        }
        Compose.run("stop", "jaeger", "prometheus");
        try {
            start = Instant.now();
            delivered();
            assertThat(Duration.between(start, Instant.now())).as("without the servers").isLessThan(normal.plusSeconds(4));
            Compose.run("restart", "order-service"); // it also starts without them
            until(Duration.ofSeconds(60), () -> "order-service did not start", () -> status(orders.getFirst()));
            delivered();
        } finally {
            Compose.run("start", "jaeger", "prometheus");
        }
        String last = delivered();
        awaitServices(last, "/api/orders/{orderId}/payment", "gateway", "order-service", "payment-service");
        until(Duration.ofSeconds(40), () -> "metrics did not come back", () -> Observed.number("count(count by (job) (process_uptime_milliseconds))") == 9 ? true : null);
    }
}
