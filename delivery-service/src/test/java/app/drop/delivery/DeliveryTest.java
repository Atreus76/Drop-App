package app.drop.delivery;

import app.drop.messages.DeliveryCommand.AssignDriver;
import app.drop.messages.DeliveryCommand.ReleaseDriver;
import app.drop.messages.DeliveryEvent.DeliveryCompleted;
import app.drop.messages.DeliveryEvent.OrderPickedUp;
import app.drop.messages.Location;
import app.drop.messages.Message;
import app.drop.messages.OrderReply.DriverAssigned;
import app.drop.messages.OrderReply.DriverReleased;
import app.drop.messages.RestaurantEvent.FoodReady;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Real PostgreSQL and Kafka. The test plays order-service, the restaurant and the drivers. */
@SpringBootTest
@AutoConfigureMockMvc
@Import({Containers.class, SentMessages.class})
class DeliveryTest {

    private static final Location RESTAURANT = new Location(21.0245, 105.8570);

    @Autowired
    MockMvc http;
    @Autowired
    DeliveryService service;
    @Autowired
    DeliveryRepository deliveries;
    @Autowired
    Drivers drivers;
    @Autowired
    SentMessages sent;
    @Autowired
    JdbcClient db;

    private final UUID order = UUID.randomUUID();

    @BeforeEach
    void nobodyIsOnline() {
        db.sql("DELETE FROM offer").update();
        db.sql("DELETE FROM delivery").update();
        db.sql("DELETE FROM driver").update();
    }

    @Test
    void theNearestDriverBringsTheFood() throws Exception {
        driverAt(0.02);
        var near = driverAt(0.001);
        assign(order);
        awaitOffer(near, order);
        act(near, "pickup").andExpect(jsonPath("$.code").value("NOT_ACCEPTED"));
        act(near, "accept").andExpect(status().isNoContent());
        act(near, "accept").andExpect(status().isNoContent());
        act(near, "decline").andExpect(jsonPath("$.code").value("ALREADY_ACCEPTED"));
        act(near, "pickup").andExpect(jsonPath("$.code").value("FOOD_NOT_READY"));
        http.perform(post("/api/driver/offline").with(driver(near))).andExpect(jsonPath("$.code").value("HAS_JOB"));
        service.receiveEvent(sent.record(new FoodReady(order), UUID.randomUUID()));
        act(near, "deliver").andExpect(jsonPath("$.code").value("NOT_PICKED_UP"));
        act(near, "pickup").andExpect(status().isNoContent());
        act(near, "deliver").andExpect(status().isNoContent());
        act(near, "deliver").andExpect(status().isNoContent());

        assertThat(statusOf(near)).isEqualTo(Drivers.Status.AVAILABLE);
        await().untilAsserted(() -> assertThat(sent.about(order)).extracting(m -> (Object) m.getClass())
                .containsExactlyInAnyOrder(DriverAssigned.class, OrderPickedUp.class, DeliveryCompleted.class));
    }

    @Test
    void afterANoOrNoAnswerTheNextDriverIsAskedAndNobodyTwice() throws Exception {
        var first = driverAt(0.001);
        var second = driverAt(0.002);
        var third = driverAt(0.003);
        assign(order);
        awaitOffer(first, order);
        act(first, "decline").andExpect(status().isNoContent());
        awaitOffer(second, order);
        offerRunsOut();
        awaitOffer(third, order);
        act(second, "accept").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OFFER_GONE"));
        act(third, "decline").andExpect(status().isNoContent());

        service.continueSearch(order);
        assertThat(delivery(order).status()).isEqualTo(Delivery.Status.SEARCHING);
        var newcomer = driverAt(0.05);
        awaitOffer(newcomer, order);
    }

    @Test
    void aSilentDriverGetsNoOffer() throws Exception {
        var silent = driverAt(0.001);
        db.sql("UPDATE driver SET seen_at = now() - interval '31 seconds' WHERE id = ?").param(silent).update();
        var awake = driverAt(0.02);
        assign(order);
        awaitOffer(awake, order);
    }

    @Test
    void aCancelFreesTheDriver() throws Exception {
        var driver = driverAt(0.001);
        assign(order);
        awaitOffer(driver, order);
        act(driver, "accept").andExpect(status().isNoContent());
        release(order);
        release(order);
        assertThat(statusOf(driver)).isEqualTo(Drivers.Status.AVAILABLE);
        act(driver, "accept").andExpect(jsonPath("$.code").value("OFFER_GONE"));
        await().untilAsserted(() -> assertThat(sent.about(order)).contains(new DriverReleased(order)));
    }

    @Test
    void aCancelBeforeTheRequestWins() {
        var driver = driverAt(0.001);
        release(order);
        assign(order);
        service.continueSearch(order);
        assertThat(statusOf(driver)).isEqualTo(Drivers.Status.AVAILABLE);
        assertThat(delivery(order).status()).isEqualTo(Delivery.Status.RELEASED);
    }

    /** The moment a customer cancels is often the moment a driver accepts. Whoever is first, nobody stays stuck. */
    @Test
    void acceptAndCancelAtTheSameMoment() throws Exception {
        for (int i = 0; i < 20; i++) {
            nobodyIsOnline();
            var id = UUID.randomUUID();
            var driver = driverAt(0.001);
            assign(id);
            awaitOffer(driver, id);
            atOnce(List.of(() -> {
                try {
                    service.accept(driver, id);
                } catch (ApiException e) {
                    assertThat(e.getStatusCode().value()).isEqualTo(409);
                }
                return null;
            }, () -> {
                release(id);
                return null;
            }));
            assertThat(statusOf(driver)).isEqualTo(Drivers.Status.AVAILABLE);
            assertThat(delivery(id).status()).isEqualTo(Delivery.Status.RELEASED);
        }
    }

    @Test
    void oneDriverIsNeverClaimedTwice() throws Exception {
        for (int i = 0; i < 20; i++) {
            var driver = driverAt(0.001);
            var claims = new ArrayList<Callable<Boolean>>();
            for (int n = 0; n < 8; n++) {
                claims.add(() -> drivers.claim(driver, UUID.randomUUID()));
            }
            assertThat(atOnce(claims)).containsOnlyOnce(true);
        }
    }

    @Test
    void manyOrdersShareTheDriversOneEach() throws Exception {
        for (int i = 0; i < 100; i++) {
            driverAt(0.0001 * i);
        }
        var orders = new ArrayList<UUID>();
        var starts = new ArrayList<Callable<Void>>();
        for (int i = 0; i < 100; i++) {
            var id = UUID.randomUUID();
            orders.add(id);
            starts.add(() -> {
                assign(id);
                service.continueSearch(id);
                return null;
            });
        }
        atOnce(starts);
        await().untilAsserted(() -> assertThat(orders).allMatch(o -> delivery(o).status() == Delivery.Status.OFFERED));
        var asked = new HashSet<UUID>();
        assertThat(orders).allMatch(o -> asked.add(delivery(o).driverId()));
        assertThat(db.sql("SELECT count(*) FROM driver WHERE status = 'OFFERED'").query(Long.class).single()).isEqualTo(100);
    }

    @Test
    void onlyTheSimulatorPlaysOtherDrivers() throws Exception {
        var driver = driverAt(0.001);
        var body = "{\"lat\": 21, \"lng\": 105}";
        var other = UUID.randomUUID();
        // A normal driver who sends the header stays themselves.
        http.perform(put("/api/driver/location").with(driver(other)).header("X-Driver-Id", driver)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NOT_ONLINE"));
        http.perform(put("/api/driver/location").with(user(other, "DRIVER_SIMULATOR")).header("X-Driver-Id", driver)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("AVAILABLE"));
        http.perform(put("/api/driver/location").with(user(other, "DRIVER_SIMULATOR"))
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isBadRequest());
        http.perform(put("/api/driver/location").with(user(other, "CUSTOMER"))
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        http.perform(put("/api/driver/location").with(driver(driver))
                .contentType(MediaType.APPLICATION_JSON).content("{\"lat\": 91, \"lng\": 105}")).andExpect(status().isBadRequest());
        http.perform(get("/api/drivers").with(driver(driver))).andExpect(status().isForbidden());
        http.perform(get("/api/drivers").with(user(other, "ADMIN"))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(driver.toString()));
    }

    @Test
    void goingOnlineAgainKeepsTheJob() throws Exception {
        var driver = driverAt(0.001);
        assign(order);
        awaitOffer(driver, order);
        act(driver, "accept").andExpect(status().isNoContent());
        http.perform(put("/api/driver/online").with(driver(driver)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"Quân\", \"location\": {\"lat\": 21, \"lng\": 105}}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("BUSY"))
                .andExpect(jsonPath("$.job.orderId").value(order.toString()))
                .andExpect(jsonPath("$.job.status").value("ASSIGNED"));
    }

    private UUID driverAt(double degreesAway) {
        var id = UUID.randomUUID();
        drivers.online(id, "Quân", new Location(RESTAURANT.lat() + degreesAway, RESTAURANT.lng()));
        return id;
    }

    private void assign(UUID id) {
        command(new AssignDriver(id, 1001, "Bếp Cô Hạnh", RESTAURANT, "24 Hàng Bài", null));
    }

    private void release(UUID id) {
        command(new ReleaseDriver(id));
    }

    private void command(Message message) {
        service.receiveCommand(sent.record(message, UUID.randomUUID()));
    }

    private void offerRunsOut() {
        db.sql("UPDATE delivery SET due_at = now() WHERE order_id = ?").param(order).update();
    }

    private void awaitOffer(UUID driver, UUID id) {
        await().untilAsserted(() -> {
            assertThat(delivery(id).driverId()).isEqualTo(driver);
            assertThat(statusOf(driver)).isEqualTo(Drivers.Status.OFFERED);
        });
    }

    private Delivery delivery(UUID id) {
        return deliveries.findById(id).orElseThrow();
    }

    private Drivers.Status statusOf(UUID driver) {
        return drivers.find(driver).orElseThrow().status();
    }

    private ResultActions act(UUID driver, String what) throws Exception {
        return http.perform(post("/api/driver/job/" + order + "/" + what).with(driver(driver)));
    }

    private static <T> List<T> atOnce(List<Callable<T>> work) throws Exception {
        try (var threads = Executors.newFixedThreadPool(work.size())) {
            var results = new ArrayList<T>();
            for (var future : threads.invokeAll(work)) {
                results.add(future.get());
            }
            return results;
        }
    }

    private static RequestPostProcessor driver(UUID id) {
        return user(id, "DRIVER");
    }

    private static RequestPostProcessor user(UUID id, String role) {
        return jwt().jwt(j -> j.subject(id.toString()).claim("roles", List.of(role)))
                .authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }
}
