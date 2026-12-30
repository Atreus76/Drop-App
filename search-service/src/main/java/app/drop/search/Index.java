package app.drop.search;

import app.drop.messages.RestaurantEvent;
import app.drop.messages.RestaurantEvent.Dish;
import app.drop.messages.RestaurantEvent.FoodReady;
import app.drop.messages.RestaurantEvent.MenuChanged;
import app.drop.messages.ReviewEvent;
import app.drop.messages.ReviewEvent.RatingChanged;
import app.drop.messages.Topics;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Keeps the copy of all menus and ratings up to date. There is no inbox: every message carries the whole state and a
 * version, so hearing one twice, or an old one late, changes nothing.
 */
@Component
@Transactional
class Index {

    private final JdbcClient db;
    private final JdbcTemplate batch;
    private final JsonMapper json;

    Index(JdbcClient db, JdbcTemplate batch, JsonMapper json) {
        this.db = db;
        this.batch = batch;
        this.json = json;
    }

    @KafkaListener(topics = Topics.RESTAURANT_EVENTS)
    public void receiveMenu(ConsumerRecord<String, String> record) {
        switch (json.readValue(record.value(), RestaurantEvent.class)) {
            case MenuChanged e -> replace(e);
            case FoodReady e -> { } // for delivery-service
        }
    }

    @KafkaListener(topics = Topics.REVIEW_EVENTS)
    public void receiveRating(ConsumerRecord<String, String> record) {
        switch (json.readValue(record.value(), ReviewEvent.class)) {
            case RatingChanged e -> db.sql("""
                            INSERT INTO rating (restaurant_id, version, average, count) VALUES (?, ?, ?, ?)
                            ON CONFLICT (restaurant_id) DO UPDATE
                            SET version = EXCLUDED.version, average = EXCLUDED.average, count = EXCLUDED.count
                            WHERE rating.version < EXCLUDED.version""")
                    .params(e.restaurantId(), e.version(), e.average(), e.count()).update();
        }
    }

    private void replace(MenuChanged e) {
        // The same version is taken too: restaurant-service announces it at every start, perhaps with new demo data.
        var isNews = db.sql("""
                        INSERT INTO restaurant (id, menu_version, name, description) VALUES (?, ?, ?, ?)
                        ON CONFLICT (id) DO UPDATE
                        SET menu_version = EXCLUDED.menu_version, name = EXCLUDED.name, description = EXCLUDED.description
                        WHERE restaurant.menu_version <= EXCLUDED.menu_version""")
                .params(e.restaurantId(), e.version(), e.name(), e.description()).update() == 1;
        if (!isNews) {
            return;
        }
        db.sql("DELETE FROM entry WHERE restaurant_id = ?").param(e.restaurantId()).update();
        var own = Words.line(e.name(), e.description());
        db.sql("INSERT INTO entry (restaurant_id, own_words, all_words) VALUES (?, ?, ?)").params(e.restaurantId(), own, own).update();
        batch.batchUpdate("INSERT INTO entry (restaurant_id, dish_id, name, price, own_words, all_words) VALUES (?, ?, ?, ?, ?, ?)",
                e.dishes().stream().filter(Dish::available).map(d -> new Object[]{e.restaurantId(), d.id(), d.name(), d.price(),
                        Words.line(d.name(), d.description()),
                        Words.line(d.name(), d.description(), e.name(), e.description())}).toList());
    }
}
