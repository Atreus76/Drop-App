package app.drop.tracking;

import app.drop.messages.Message;
import app.drop.messages.OrderEvent.OrderConfirmed;
import app.drop.messages.OrderEvent.OrderDelivered;
import app.drop.messages.Topics;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.net.http.WebSocket;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** Real Redis and Kafka, and two copies of the service: drivers report to the first, most customers use the second. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import({Containers.class, TestTokens.class})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TrackingTest {

    private static final double LAT = 21.0245;
    private static final double LNG = 105.8570;

    @LocalServerPort
    int first;
    @Autowired
    GenericContainer<?> redis;
    @Autowired
    KafkaContainer kafka;
    @Autowired
    KafkaTemplate<String, String> messages;
    @Autowired
    StringRedisTemplate store;
    @Autowired
    Deliveries deliveries;
    @Autowired
    JsonMapper json;

    private final HttpClient http = HttpClient.newHttpClient();
    private ConfigurableApplicationContext copy;
    private int second;

    private UUID order;
    private UUID customer;
    private UUID driver;

    @BeforeAll
    void startTheSecondCopy() {
        copy = new SpringApplicationBuilder(TrackingServiceApplication.class, TestTokens.class).run(
                "--server.port=0",
                "--spring.data.redis.host=" + redis.getHost(),
                "--spring.data.redis.port=" + redis.getMappedPort(6379),
                "--spring.kafka.bootstrap-servers=" + kafka.getBootstrapServers());
        second = Integer.parseInt(copy.getEnvironment().getProperty("local.server.port"));
    }

    @AfterAll
    void stopTheSecondCopy() {
        copy.close();
    }

    @BeforeEach
    void newIds() {
        store.delete(List.of("positions", "seen"));
        order = UUID.randomUUID();
        customer = UUID.randomUUID();
        driver = UUID.randomUUID();
    }

    @Test
    void theCustomerSeesTheDriverAlsoThroughTheOtherCopy() throws Exception {
        confirm(order, customer, driver);
        report(driver, LAT, LNG);
        var here = new Customer(first, order, token(customer));
        var there = new Customer(second, order, token(customer));
        for (var c : List.of(here, there)) {
            await().untilAsserted(() -> assertThat(c.received).hasSize(1)); // the last known one, at once
        }
        report(driver, LAT + 0.01, LNG);
        report(driver, LAT + 0.02, LNG);
        for (var c : List.of(here, there)) {
            await().untilAsserted(() -> assertThat(c.latitudes()).hasSize(3));
            assertThat(c.latitudes().get(0)).isCloseTo(LAT, org.assertj.core.data.Offset.offset(0.0001));
            assertThat(c.latitudes().subList(1, 3)).containsExactly(LAT + 0.01, LAT + 0.02);
        }
    }

    @Test
    void afterTheDeliveryTheDriverCannotBeFollowedToTheNextOne() throws Exception {
        confirm(order, customer, driver);
        var c = new Customer(second, order, token(customer));
        report(driver, LAT, LNG);
        await().untilAsserted(() -> assertThat(c.received).hasSize(1));

        var next = UUID.randomUUID();
        confirm(next, UUID.randomUUID(), driver); // may be heard before the end of the first one
        event(new OrderDelivered(order, customer, Instant.now(), null));
        await().untilAsserted(() -> assertThat(c.closed).isEqualTo(1000));
        report(driver, LAT + 0.01, LNG);
        assertThat(deliveries.ordersOf(driver)).containsExactly(next);
        assertThat(c.received).hasSize(1);
        assertThat(closeCode(second, order, token(customer))).isEqualTo(4404);
    }

    @Test
    void nobodyElseCanFollow() throws Exception {
        confirm(order, customer, driver);
        report(driver, LAT, LNG);
        assertThat(closeCode(first, order, token(UUID.randomUUID()))).isEqualTo(4404);
        assertThat(closeCode(first, UUID.randomUUID(), token(customer))).isEqualTo(4404);
        for (var bad : List.of("nonsense", customer + ".CUSTOMER")) {
            assertThat(closeCode(first, order, bad)).isEqualTo(4401);
        }
        var broken = new Customer(first, order, null);
        broken.socket.sendText("{not json", true);
        await().untilAsserted(() -> assertThat(broken.closed).isEqualTo(4401));
        assertThat(broken.received).isEmpty();
        var silent = new Customer(first, order, null);
        await().untilAsserted(() -> assertThat(silent.closed).isEqualTo(4401));
        assertThat(silent.received).isEmpty();
    }

    @Test
    void theConnectionEndsWithTheToken() {
        confirm(order, customer, driver);
        var c = new Customer(first, order, customer + ".CUSTOMER.2");
        await().during(Duration.ofSeconds(1)).until(() -> c.closed == 0);
        await().untilAsserted(() -> assertThat(c.closed).isEqualTo(4401));
    }

    @Test
    void nearestFirstWithoutTheSilentAndTheFar() throws Exception {
        var far = UUID.randomUUID();
        var near = UUID.randomUUID();
        var silent = UUID.randomUUID();
        var otherCity = UUID.randomUUID();
        report(far, LAT + 0.03, LNG);
        report(near, LAT + 0.001, LNG);
        report(silent, LAT, LNG);
        report(otherCity, 10.77, 106.70);
        store.opsForZSet().add("seen", silent.toString(), System.currentTimeMillis() - 31_000);

        assertThat(nearest(100)).containsExactly(near, far);
        assertThat(nearest(1)).containsExactly(near);
    }

    @Test
    void manySilentDriversDoNotHideTheFreeOneBehindThem() throws Exception {
        for (int i = 0; i < 150; i++) {
            var silent = UUID.randomUUID().toString();
            store.opsForGeo().add("positions", new Point(LNG, LAT), silent);
            store.opsForZSet().add("seen", silent, System.currentTimeMillis() - 31_000);
        }
        report(driver, LAT + 0.02, LNG);
        assertThat(nearest(100)).containsExactly(driver);
    }

    private UUID[] nearest(int limit) throws Exception {
        var reply = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + second
                + "/internal/nearest-drivers?lat=" + LAT + "&lng=" + LNG + "&limit=" + limit)).build(), BodyHandlers.ofString());
        return json.readValue(reply.body(), UUID[].class);
    }

    @Test
    void onlyDriversReportAndOnlyForThemselves() throws Exception {
        var other = UUID.randomUUID();
        assertThat(put(null, null, LAT, LNG)).isEqualTo(401);
        assertThat(put(customer + ".CUSTOMER.60", null, LAT, LNG)).isEqualTo(403);
        assertThat(put(driver + ".DRIVER.60", other, LAT, LNG)).isEqualTo(204);
        assertThat(store.opsForZSet().score("seen", other.toString())).isNull();
        assertThat(store.opsForZSet().score("seen", driver.toString())).isNotNull();
        assertThat(put(driver + ".DRIVER_SIMULATOR.60", other, LAT, LNG)).isEqualTo(204);
        assertThat(store.opsForZSet().score("seen", other.toString())).isNotNull();
        assertThat(put(driver + ".DRIVER_SIMULATOR.60", null, LAT, LNG)).isEqualTo(400);
        assertThat(put(driver + ".DRIVER.60", null, 91, LNG)).isEqualTo(400);
        assertThat(put(driver + ".DRIVER.60", null, LAT, 181)).isEqualTo(400);
    }

    private void confirm(UUID order, UUID customer, UUID driver) {
        event(new OrderConfirmed(order, customer, driver, null));
        await().until(() -> deliveries.find(order).isPresent());
    }

    private void event(Message message) {
        messages.send(Topics.ORDER_EVENTS, message.key().toString(), json.writerFor(Message.class).writeValueAsString(message));
    }

    private void report(UUID driver, double lat, double lng) throws Exception {
        assertThat(put(driver + ".DRIVER.60", null, lat, lng)).isEqualTo(204);
    }

    private int put(String token, UUID played, double lat, double lng) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + first + "/api/tracking/position"))
                .header("Content-Type", "application/json")
                .PUT(BodyPublishers.ofString(json.writeValueAsString(Map.of("lat", lat, "lng", lng))));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (played != null) {
            request.header("X-Driver-Id", played.toString());
        }
        return http.send(request.build(), BodyHandlers.ofString()).statusCode();
    }

    private static String token(UUID customer) {
        return customer + ".CUSTOMER.60";
    }

    private int closeCode(int port, UUID order, String token) {
        var c = new Customer(port, order, token);
        await().until(() -> c.closed != 0);
        assertThat(c.received).isEmpty();
        return c.closed;
    }

    private class Customer implements WebSocket.Listener {
        final List<Position> received = new CopyOnWriteArrayList<>();
        final WebSocket socket;
        volatile int closed;

        Customer(int port, UUID order, String token) {
            socket = http.newWebSocketBuilder().header("Origin", "http://shop.example").buildAsync( // as a browser behind the gateway
                    URI.create("ws://localhost:" + port + "/api/tracking/orders/" + order + "/live"), this).join();
            if (token != null) {
                socket.sendText(json.writeValueAsString(Map.of("token", token)), true);
            }
        }

        List<Double> latitudes() {
            return received.stream().map(Position::lat).toList();
        }

        @Override
        public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
            received.add(json.readValue(data.toString(), Position.class));
            socket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket socket, int code, String reason) {
            closed = code;
            return null;
        }
    }
}
