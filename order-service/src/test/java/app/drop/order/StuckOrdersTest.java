package app.drop.order;

import app.drop.messages.DeliveryCommand.ReleaseDriver;
import app.drop.messages.Location;
import app.drop.messages.Message;
import app.drop.messages.OrderReply.AuthorizationCancelled;
import app.drop.messages.OrderReply.CaptureFailed;
import app.drop.messages.OrderReply.CookingStarted;
import app.drop.messages.OrderReply.DriverAssigned;
import app.drop.messages.OrderReply.DriverReleased;
import app.drop.messages.OrderReply.PaymentAuthorized;
import app.drop.messages.OrderReply.PaymentCaptured;
import app.drop.messages.OrderReply.RestaurantAccepted;
import app.drop.messages.OrderReply.TicketCancelled;
import app.drop.messages.PaymentCommand.CancelAuthorization;
import app.drop.messages.PaymentCommand.CapturePayment;
import app.drop.messages.RestaurantCommand.CancelTicket;
import app.drop.messages.RestaurantCommand.StartCooking;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** A small HTTP server plays payment-service. The other services are down. */
@SpringBootTest
@AutoConfigureMockMvc
@Import({Containers.class, SentMessages.class})
class StuckOrdersTest {

    private static HttpServer paymentService;
    private static volatile int tries;
    private static volatile String paymentStatus;

    @Autowired
    MockMvc http;
    @Autowired
    OrderSaga saga;
    @Autowired
    OrderRepository orders;
    @Autowired
    SentMessages sent;
    @Autowired
    JdbcClient db;
    @Autowired
    TransactionTemplate transactions;

    private final UUID customer = UUID.randomUUID();
    private UUID id;

    @BeforeAll
    static void startPaymentService() throws IOException {
        paymentService = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        paymentService.createContext("/", exchange -> {
            var body = "{\"status\": \"%s\", \"tries\": %d}".formatted(paymentStatus, tries).getBytes(UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        paymentService.start();
    }

    @AfterAll
    static void stopPaymentService() {
        paymentService.stop(0);
    }

    @DynamicPropertySource
    static void addresses(DynamicPropertyRegistry registry) {
        registry.add("drop.stuck.services.payment", () -> "http://localhost:" + paymentService.getAddress().getPort());
        registry.add("drop.stuck.services.restaurant", () -> "http://localhost:1");
        registry.add("drop.stuck.services.delivery", () -> "http://localhost:1");
    }

    @BeforeEach
    void waitForTheCharge() {
        tries = 0;
        paymentStatus = "CHARGING";
        id = orders.save(new Order(customer, UUID.randomUUID(), "Bếp Cô Hạnh", new Location(21.0245, 105.857),
                List.of(new OrderLine(UUID.randomUUID(), "Phở", 65_000, 2)), 15_000, "24 Hàng Bài", null, null,
                Duration.ofMinutes(15))).id();
        saga.pay(customer, id, "pm_card_visa");
        reply(new PaymentAuthorized(id, 1));
        reply(new RestaurantAccepted(id));
        reply(new DriverAssigned(id, UUID.randomUUID(), "Quân"));
        everythingIsSent();
    }

    @Test
    void onlyOrdersThatWaitTooLongAreListed() throws Exception {
        list().andExpect(jsonPath(mine("orderId")).value(empty()));
        makeOld("3 minutes");
        list().andExpect(jsonPath(mine("why.code")).value(contains("NO_REPLY")))
                .andExpect(jsonPath(mine("status")).value(contains("CHARGING")))
                .andExpect(jsonPath(mine("paymentState")).value(contains("HELD")))
                .andExpect(jsonPath(mine("canResend")).value(contains(true)));
        tries = 4;
        list().andExpect(jsonPath(mine("why.code")).value(contains("PROVIDER_NO_ANSWER")));
        paymentStatus = "HELD"; // our command got lost: these were the tries of the hold
        list().andExpect(jsonPath(mine("why.code")).value(contains("NO_REPLY")));
        reply(new PaymentCaptured(id));
        list().andExpect(jsonPath(mine("orderId")).value(empty()));
    }

    @Test
    void aMessageThatKafkaDoesNotHaveIsTheFirstReason() throws Exception {
        makeOld("3 minutes");
        // As if another copy were sending and got no answer from Kafka.
        transactions.executeWithoutResult(tx -> {
            db.sql("SELECT pg_advisory_xact_lock(7001)").query().listOfRows();
            db.sql("INSERT INTO outbox (message_id, topic, order_id, payload) VALUES (gen_random_uuid(), 'test', ?, '{}')").param(id).update();
            try {
                list().andExpect(jsonPath(mine("why.code")).value(contains("MESSAGE_NOT_SENT")))
                        .andExpect(jsonPath(mine("canResend")).value(contains(false)));
                resend().andExpect(status().isAccepted());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            assertThat(db.sql("SELECT count(*) FROM outbox WHERE order_id = ?").param(id).query(Long.class).single()).isOne();
            tx.setRollbackOnly();
        });
    }

    @Test
    void aKitchenThatDoesNotAnswerIsStuckButCookingTakesItsTime() throws Exception {
        reply(new PaymentCaptured(id));
        everythingIsSent();
        makeOld("3 minutes");
        list().andExpect(jsonPath(mine("why.code")).value(contains("SERVICE_DOWN")));
        resend().andExpect(status().isAccepted());
        await().untilAsserted(() -> assertThat(sent.about(id)).filteredOn(StartCooking.class::isInstance).hasSize(2));

        reply(new CookingStarted(id));
        list().andExpect(jsonPath(mine("orderId")).value(empty()));
        resend().andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NOTHING_TO_SEND"));
        makeOld("61 minutes");
        list().andExpect(jsonPath(mine("why.code")).value(contains("NOT_COLLECTED")))
                .andExpect(jsonPath(mine("canResend")).value(contains(false)));
    }

    @Test
    void sendsTheCommandOfTheStepAgain() throws Exception {
        resend().andExpect(status().isAccepted());
        expectTwice(CapturePayment.class);
        reply(new CaptureFailed(id, "declined"));
        everythingIsSent();

        resend().andExpect(status().isAccepted());
        expectTwice(ReleaseDriver.class);
        reply(new DriverReleased(id));
        reply(new DriverReleased(id)); // both are answered
        everythingIsSent();

        resend().andExpect(status().isAccepted());
        expectTwice(CancelTicket.class);
        reply(new TicketCancelled(id));
        reply(new TicketCancelled(id));
        everythingIsSent();

        resend().andExpect(status().isAccepted());
        expectTwice(CancelAuthorization.class);
        reply(new AuthorizationCancelled(id));
        reply(new AuthorizationCancelled(id));
        assertThat(orders.findById(id).orElseThrow().status()).isEqualTo(OrderStatus.CANCELLED);
        resend().andExpect(status().isConflict());
    }

    @Test
    void onlyForAdmins() throws Exception {
        http.perform(get("/api/admin/orders/stuck")).andExpect(status().isUnauthorized());
        for (var role : List.of("CUSTOMER", "RESTAURANT", "DRIVER")) {
            http.perform(get("/api/admin/orders/stuck").with(user(role))).andExpect(status().isForbidden());
            http.perform(post("/api/admin/orders/" + id + "/resend").with(user(role))).andExpect(status().isForbidden());
        }
        http.perform(post("/api/admin/orders/" + UUID.randomUUID() + "/resend").with(user("ADMIN"))).andExpect(status().isNotFound());
    }

    private void makeOld(String age) {
        db.sql("UPDATE orders SET step_since = now() - ?::interval WHERE id = ?").params(age, id).update();
    }

    private void reply(Message message) {
        saga.receive(sent.record(message, UUID.randomUUID()));
    }

    private void everythingIsSent() {
        await().until(() -> db.sql("SELECT count(*) FROM outbox WHERE order_id = ?").param(id).query(Long.class).single() == 0);
    }

    private void expectTwice(Class<?> command) {
        await().untilAsserted(() -> assertThat(sent.about(id)).filteredOn(command::isInstance).hasSize(2));
        everythingIsSent();
    }

    private ResultActions list() throws Exception {
        return http.perform(get("/api/admin/orders/stuck").with(user("ADMIN"))).andExpect(status().isOk());
    }

    private ResultActions resend() throws Exception {
        return http.perform(post("/api/admin/orders/" + id + "/resend").with(user("ADMIN")));
    }

    private String mine(String field) {
        return "$[?(@.orderId=='" + id + "')]." + field;
    }

    private static RequestPostProcessor user(String role) {
        return jwt().jwt(j -> j.subject(UUID.randomUUID().toString())).authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }
}
