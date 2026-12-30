package app.drop.search;

import app.drop.messages.Message;
import app.drop.messages.RestaurantEvent.Dish;
import app.drop.messages.RestaurantEvent.MenuChanged;
import app.drop.messages.ReviewEvent.RatingChanged;
import app.drop.messages.Topics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import(Containers.class)
class SearchTest {

    private static final Dish PHO = new Dish(UUID.randomUUID(), "Phở bò tái", "Beef noodle soup", 65000, true);
    private static final Dish NEM = new Dish(UUID.randomUUID(), "Nem rán", "Fried spring rolls", 45000, true);
    private static final Dish TEA = new Dish(UUID.randomUUID(), "Trà đá", "Iced tea", 5000, false);

    @Autowired
    MockMvc http;
    @Autowired
    KafkaTemplate<String, String> kafka;
    @Autowired
    JsonMapper json;
    @Autowired
    JdbcClient db;
    @Autowired
    SearchController search;

    final UUID hanh = UUID.randomUUID();
    final UUID son = UUID.randomUUID();

    @BeforeEach
    void twoRestaurants() throws Exception {
        db.sql("TRUNCATE entry, restaurant, rating").update();
        send(new MenuChanged(hanh, 1, "Bếp Cô Hạnh", "Northern home cooking", List.of(PHO, NEM, TEA)));
        send(new MenuChanged(son, 1, "Bánh Mì Sơn", "Baked on the hour", List.of(
                new Dish(UUID.randomUUID(), "Bánh mì thịt", "Pork, pâté and herbs", 30000, true))));
        await().atMost(Duration.ofSeconds(20)).until(() -> found("hanh").size() + found("son").size() == 2);
    }

    @ParameterizedTest
    @CsvSource({"pho, Phở bò tái", "PHỞ, Phở bò tái", "ph, Phở bò tái", "bo pho, Phở bò tái", "hanh nem, Nem rán",
            "soup, Phở bò tái", "banh mi, Bánh mì thịt", "sprng, Nem rán", "noodel, Phở bò tái"})
    void findsDishes(String q, String dish) {
        assertThat(found(q)).hasSize(1);
        assertThat(found(q).getFirst().dishes()).extracting(SearchController.DishHit::name).containsExactly(dish);
    }

    @Test
    void findsARestaurantByItsName() {
        assertThat(found("co hanh")).extracting(SearchController.Hit::name).containsExactly("Bếp Cô Hạnh");
        assertThat(found("co hanh").getFirst().dishes()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"%", "_", "p%i", "'", "\\", "tea", "ham", "pizza", "pho pizza", "%_%", "\0"})
    void findsNothing(String q) {
        assertThat(found(q)).isEmpty();
    }

    @Test
    void badQuestionsAreRejected() throws Exception {
        http.perform(get("/api/search")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        http.perform(get("/api/search").param("q", " ")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        http.perform(get("/api/search").param("q", "a".repeat(101))).andExpect(status().isBadRequest());
        http.perform(get("/api/search").param("q", "pho")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].dishes[0].price").value(65000));
    }

    @Test
    void theNewestMenuStays() throws Exception {
        send(new MenuChanged(hanh, 3, "Bếp Cô Hạnh", "", List.of(NEM)));
        send(new MenuChanged(hanh, 2, "Bếp Cô Hạnh", "", List.of(PHO)));
        send(new MenuChanged(hanh, 3, "Bếp Cô Hạnh", "", List.of(NEM)));
        send(new MenuChanged(son, 2, "Marker", "", List.of()));
        await().atMost(Duration.ofSeconds(10)).until(() -> found("pho").isEmpty() && found("marker").size() == 1);
        await().during(Duration.ofSeconds(1)).until(() -> found("pho").isEmpty() && found("nem").size() == 1);
    }

    @Test
    void ratingsComeFirstOrLaterAndDecideTheSequence() throws Exception {
        send(new RatingChanged(son, 2, new BigDecimal("4.50"), 2));
        send(new RatingChanged(son, 1, new BigDecimal("1.00"), 1));
        send(new RatingChanged(hanh, 1, new BigDecimal("3.00"), 1));
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(found("h")).extracting(SearchController.Hit::id).containsExactly(son, hanh);
            assertThat(found("h").getFirst().average()).isEqualByComparingTo("4.5");
            assertThat(found("h").getFirst().reviewCount()).isEqualTo(2);
        });
    }

    private List<SearchController.Hit> found(String q) {
        return search.search(q);
    }

    private void send(Message message) throws Exception {
        var topic = message instanceof RatingChanged ? Topics.REVIEW_EVENTS : Topics.RESTAURANT_EVENTS;
        kafka.send(topic, message.key().toString(), json.writerFor(Message.class).writeValueAsString(message)).get();
    }
}
