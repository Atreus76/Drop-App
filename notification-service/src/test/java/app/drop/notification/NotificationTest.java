package app.drop.notification;

import app.drop.messages.Message;
import app.drop.messages.OrderEvent;
import app.drop.messages.OrderEvent.Details;
import app.drop.messages.OrderEvent.OrderCancelled;
import app.drop.messages.OrderEvent.OrderConfirmed;
import app.drop.messages.OrderEvent.OrderDelivered;
import app.drop.messages.OrderEvent.OrderOnTheWay;
import app.drop.messages.Topics;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.StreamSupport;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** With a real mail server, Mailpit, that can also be told to refuse. */
@SpringBootTest(properties = "drop.notification.retry-delay=200ms")
@AutoConfigureMockMvc
@Testcontainers
@Import(Containers.class)
class NotificationTest {

    @Container
    static final GenericContainer<?> MAILPIT = new GenericContainer<>("axllent/mailpit:v1.35.1")
            .withEnv("MP_ENABLE_CHAOS", "true").withExposedPorts(1025, 8025);

    @DynamicPropertySource
    static void mail(DynamicPropertyRegistry properties) {
        properties.add("spring.mail.host", MAILPIT::getHost);
        properties.add("spring.mail.port", () -> MAILPIT.getMappedPort(1025));
    }

    @Autowired
    MockMvc http;
    @Autowired
    KafkaTemplate<String, String> kafka;
    @Autowired
    JsonMapper json;
    @MockitoBean
    Customers customers;

    final UUID order = UUID.randomUUID();
    final UUID customer = UUID.randomUUID();
    RestClient mailpit;

    @BeforeEach
    void setUp() {
        mailpit = RestClient.create("http://%s:%d/api/v1".formatted(MAILPIT.getHost(), MAILPIT.getMappedPort(8025)));
        refuse("Recipient", 0);
        refuse("Sender", 0);
        when(customers.find(any())).thenReturn(Optional.of(new Customers.Customer("linh@example.com", "Linh")));
    }

    @Test
    void oneMailPerStepInTheRightSequence() throws Exception {
        var at = Instant.parse("2026-12-30T05:10:00Z");
        for (var event : List.of(new OrderConfirmed(order, customer, UUID.randomUUID(), details("Huy")),
                new OrderOnTheWay(order, customer, at, details("Huy")), new OrderDelivered(order, customer, at, details("Huy")))) {
            var id = UUID.randomUUID();
            send(event, id);
            send(event, id); // Kafka may deliver twice
        }
        await().atMost(Duration.ofSeconds(20)).until(() -> mails().size() == 3);
        await().during(Duration.ofSeconds(1)).until(() -> mails().size() == 3);
        assertThat(mails()).extracting(m -> m.get("Subject").asString()).containsExactly(
                "Bếp Cô Hạnh Bcc: x@example.com is cooking your order 1001", // a line break in a name adds no header
                "Your order 1001 is on its way", "Your order 1001 was delivered");
        assertThat(mails()).allSatisfy(m -> {
            assertThat(m.get("To").get(0).get("Address").asString()).isEqualTo("linh@example.com");
            assertThat(m.get("Bcc")).isEmpty();
        });
        assertThat(text(mails().get(0))).contains("Hi Linh,", "We charged 160,000 ₫", "/#/orders/" + order);
        assertThat(text(mails().get(1))).contains("Huy left", "at 12:10");
    }

    @Test
    void triesAgainWhileTheMailServerRefusesAndNeverSendsTwice() throws Exception {
        refuse("Sender", 100);
        send(new OrderCancelled(order, customer, "NO_DRIVER", details(null)), UUID.randomUUID());
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> expectState("WAITING", 3));
        refuse("Sender", 0);
        await().atMost(Duration.ofSeconds(20)).until(() -> mails().size() == 1);
        assertThat(text(mails().getFirst())).contains("No driver was free", "You were not charged");
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> expectState("SENT", 3));
    }

    @Test
    void aRefusedAddressIsPutAsideAndOthersGoOn() throws Exception {
        refuse("Recipient", 100);
        send(new OrderCancelled(order, customer, "CUSTOMER", details(null)), UUID.randomUUID());
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> expectState("FAILED", 5));
        refuse("Recipient", 0);
        send(new OrderCancelled(order, customer, "CUSTOMER", details(null)), UUID.randomUUID());
        await().atMost(Duration.ofSeconds(20)).until(() -> mails().size() == 1);
    }

    @Test
    void waitsForKeycloakButNotForACustomerWithoutAnAddress() throws Exception {
        when(customers.find(customer)).thenThrow(new ResourceAccessException("away")).thenReturn(Optional.empty());
        send(new OrderCancelled(order, customer, "CUSTOMER", details(null)), UUID.randomUUID());
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> expectState("FAILED", 2));
    }

    @Test
    void onlyAnAdminSeesTheList() throws Exception {
        http.perform(get("/api/notifications/" + order)).andExpect(status().isUnauthorized());
        http.perform(get("/api/notifications/" + order).with(jwt().authorities(new SimpleGrantedAuthority("ROLE_CUSTOMER"))))
                .andExpect(status().isForbidden());
    }

    private void expectState(String state, int leastTries) throws Exception {
        http.perform(get("/api/notifications/" + order).with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(jsonPath("$[0].status").value(state))
                .andExpect(jsonPath("$[0].tries").value(org.hamcrest.Matchers.greaterThanOrEqualTo(leastTries)));
    }

    private static Details details(String driver) {
        return new Details(1001, UUID.randomUUID(), "Bếp Cô Hạnh\r\nBcc: x@example.com", 160000, driver);
    }

    private void send(OrderEvent event, UUID id) throws Exception {
        var record = new ProducerRecord<>(Topics.ORDER_EVENTS, event.key().toString(), json.writerFor(Message.class).writeValueAsString(event));
        record.headers().add(Topics.MESSAGE_ID, id.toString().getBytes(UTF_8));
        kafka.send(record).get();
    }

    /** The mails about this test's order, oldest first. */
    private List<JsonNode> mails() {
        var all = mailpit.get().uri("/messages?limit=200").retrieve().body(JsonNode.class).get("messages");
        return StreamSupport.stream(all.spliterator(), false)
                .filter(m -> m.get("MessageID").asString().startsWith(order.toString())).toList().reversed();
    }

    private String text(JsonNode mail) {
        return mailpit.get().uri("/message/" + mail.get("ID").asString()).retrieve().body(JsonNode.class).get("Text").asString();
    }

    private void refuse(String what, int percent) {
        mailpit.put().uri("/chaos").contentType(MediaType.APPLICATION_JSON)
                .body("{\"%s\": {\"ErrorCode\": 550, \"Probability\": %d}}".formatted(what, percent)).retrieve().toBodilessEntity();
    }
}
