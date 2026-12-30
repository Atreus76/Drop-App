package app.drop.review;

import app.drop.messages.Message;
import app.drop.messages.OrderEvent.Details;
import app.drop.messages.OrderEvent.OrderCancelled;
import app.drop.messages.OrderEvent.OrderDelivered;
import app.drop.messages.ReviewEvent.RatingChanged;
import app.drop.messages.Topics;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import({Containers.class, ReviewTest.Ratings.class})
class ReviewTest {

    static class Ratings {
        final List<RatingChanged> all = new CopyOnWriteArrayList<>();
        @Autowired
        JsonMapper json;

        @KafkaListener(groupId = "test", topics = Topics.REVIEW_EVENTS)
        void collect(String message) {
            all.add((RatingChanged) json.readValue(message, Message.class));
        }
    }

    @Autowired
    MockMvc http;
    @Autowired
    KafkaTemplate<String, String> kafka;
    @Autowired
    JsonMapper json;
    @Autowired
    Ratings ratings;

    final UUID customer = UUID.randomUUID();
    final UUID restaurant = UUID.randomUUID();

    @Test
    void aReviewCountsOnceAndCanBeChanged() throws Exception {
        var order = delivered(customer);
        http.perform(get(path(order)).with(user(customer, "CUSTOMER"))).andExpect(jsonPath("$.stars").isEmpty());

        write(order, customer, "{\"stars\": 2, \"text\": \" <b>Cold</b> \"}").andExpect(status().isOk());
        write(order, customer, "{\"stars\": 5}").andExpect(jsonPath("$.stars").value(5));

        http.perform(get("/api/reviews").param("restaurantId", restaurant.toString()))
                .andExpect(jsonPath("$.average").value(5.0)).andExpect(jsonPath("$.count").value(1))
                .andExpect(jsonPath("$.reviews[0].author").value("Linh")).andExpect(jsonPath("$.reviews[0].text").value(""))
                .andExpect(jsonPath("$.reviews[0].orderId").doesNotExist());
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(ratings.all.stream()
                .filter(r -> r.restaurantId().equals(restaurant)).map(RatingChanged::version)).containsExactly(1L, 2L));
    }

    @Test
    void onlyTheCustomerOfADeliveredOrderMayWrite() throws Exception {
        var order = delivered(customer);
        var cancelled = UUID.randomUUID();
        send(new OrderCancelled(cancelled, customer, "NO_DRIVER", details()));
        write(order, UUID.randomUUID(), "{\"stars\": 1}").andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_DELIVERED"));
        write(cancelled, customer, "{\"stars\": 1}").andExpect(status().isNotFound());
        http.perform(put(path(order)).with(user(customer, "RESTAURANT")).contentType(MediaType.APPLICATION_JSON).content("{\"stars\": 1}"))
                .andExpect(status().isForbidden());
        http.perform(put(path(order)).contentType(MediaType.APPLICATION_JSON).content("{\"stars\": 1}")).andExpect(status().isUnauthorized());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"stars\": 0}", "{\"stars\": 6}", "{\"stars\": 4.5}", "{\"stars\": null}", "{\"stars\": 3, \"text\": \"a\\u0000\"}"})
    void badReviewsAreRejected(String body) throws Exception {
        write(UUID.randomUUID(), customer, body).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void theAverageIsExactWhenManyWriteAtOnce() throws Exception {
        var orders = new ArrayList<UUID>();
        for (var i = 0; i < 10; i++) {
            orders.add(delivered(customer));
        }
        try (var threads = Executors.newFixedThreadPool(8)) {
            var tasks = new ArrayList<Future<?>>();
            for (var i = 0; i < 10; i++) {
                var order = orders.get(i);
                var body = "{\"stars\": " + (i % 5 + 1) + "}";
                for (var twice = 0; twice < 2; twice++) {
                    tasks.add(threads.submit(() -> write(order, customer, body).andExpect(status().isOk())));
                }
            }
            for (var task : tasks) {
                task.get();
            }
        }
        http.perform(get("/api/reviews").param("restaurantId", restaurant.toString()))
                .andExpect(jsonPath("$.average").value(3.0)).andExpect(jsonPath("$.count").value(10));
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            var last = ratings.all.stream().filter(r -> r.restaurantId().equals(restaurant)).toList().getLast();
            assertThat(last.version()).isEqualTo(20);
            assertThat(last.average()).isEqualByComparingTo("3");
            assertThat(last.count()).isEqualTo(10);
        });
    }

    @Test
    void aRestaurantWithoutReviews() throws Exception {
        http.perform(get("/api/reviews").param("restaurantId", UUID.randomUUID().toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.count").value(0)).andExpect(jsonPath("$.average").isEmpty());
        http.perform(get("/api/ratings")).andExpect(status().isOk());
    }

    private UUID delivered(UUID customerId) throws Exception {
        var order = UUID.randomUUID();
        var event = new OrderDelivered(order, customerId, Instant.now(), details());
        send(event);
        send(event); // Kafka may deliver twice
        await().atMost(Duration.ofSeconds(20)).until(() ->
                http.perform(get(path(order)).with(user(customerId, "CUSTOMER"))).andReturn().getResponse().getStatus() == 200);
        return order;
    }

    private Details details() {
        return new Details(1001, restaurant, "Bếp Cô Hạnh", 100000, "Huy");
    }

    private void send(Message message) throws Exception {
        kafka.send(Topics.ORDER_EVENTS, message.key().toString(), json.writerFor(Message.class).writeValueAsString(message)).get();
    }

    private ResultActions write(UUID order, UUID who, String body) throws Exception {
        return http.perform(put(path(order)).with(user(who, "CUSTOMER")).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String path(UUID order) {
        return "/api/reviews/orders/" + order;
    }

    private static RequestPostProcessor user(UUID id, String role) {
        return jwt().jwt(j -> j.subject(id.toString()).claim("given_name", "Linh")).authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }
}
