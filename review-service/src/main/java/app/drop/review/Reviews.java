package app.drop.review;

import app.drop.messages.OrderEvent;
import app.drop.messages.OrderEvent.OrderDelivered;
import app.drop.messages.ReviewEvent.RatingChanged;
import app.drop.messages.Topics;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

/**
 * Who may review what is learned from order-service's events, so writing a review asks no other service.
 * There is no inbox: hearing of the same delivery twice changes nothing.
 */
@Service
@Transactional
class Reviews {

    private static final int NEWEST = 50;

    /** The customer's own view of one delivered order. No stars yet means no review yet. */
    record Own(UUID orderId, UUID restaurantId, Integer stars, String text, Instant writtenAt) {
    }

    record Published(int stars, String text, String author, Instant writtenAt) {
    }

    record Rating(UUID restaurantId, BigDecimal average, long count) {
    }

    private record Sum(long stars, long count, long version) {
        BigDecimal average() {
            return BigDecimal.valueOf(stars).divide(BigDecimal.valueOf(count), 2, RoundingMode.HALF_UP);
        }
    }

    private final JdbcClient db;
    private final Outbox outbox;
    private final JsonMapper json;

    Reviews(JdbcClient db, Outbox outbox, JsonMapper json) {
        this.db = db;
        this.outbox = outbox;
        this.json = json;
    }

    @KafkaListener(topics = Topics.ORDER_EVENTS)
    public void receive(ConsumerRecord<String, String> record) {
        if (json.readValue(record.value(), OrderEvent.class) instanceof OrderDelivered e && e.details() != null) {
            db.sql("INSERT INTO review (order_id, customer_id, restaurant_id, delivered_at) VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING")
                    .params(e.orderId(), e.customerId(), e.details().restaurantId(), OffsetDateTime.ofInstant(e.at(), ZoneOffset.UTC)).update();
        }
    }

    /** One review per order. Writing it again changes it, and it still counts once. */
    public Own write(UUID customerId, UUID orderId, int stars, String text, String author) {
        var before = find(customerId, orderId, " FOR UPDATE"); // two at the same moment: the second waits for the first
        db.sql("UPDATE review SET stars = ?, text = ?, author = ?, written_at = coalesce(written_at, now()) WHERE order_id = ?")
                .params(stars, text, author, orderId).update();
        var isNew = before.stars() == null;
        // Adding to the row, not writing a sum that was read before, so two customers at the same moment both count.
        var sum = db.sql("""
                        INSERT INTO rating AS r (restaurant_id, stars, count, version) VALUES (:restaurant, :stars, :count, 1)
                        ON CONFLICT (restaurant_id) DO UPDATE
                        SET stars = r.stars + EXCLUDED.stars, count = r.count + EXCLUDED.count, version = r.version + 1
                        RETURNING stars, count, version""")
                .param("restaurant", before.restaurantId()).param("stars", isNew ? stars : stars - before.stars()).param("count", isNew ? 1 : 0)
                .query(Sum.class).single();
        outbox.add(Topics.REVIEW_EVENTS, new RatingChanged(before.restaurantId(), sum.version(), sum.average(), sum.count()));
        return find(customerId, orderId, "");
    }

    @Transactional(readOnly = true)
    public Own own(UUID customerId, UUID orderId) {
        return find(customerId, orderId, "");
    }

    @Transactional(readOnly = true)
    public List<Published> newest(UUID restaurantId) {
        return db.sql("""
                        SELECT stars, text, author, written_at FROM review
                        WHERE restaurant_id = ? AND stars IS NOT NULL ORDER BY written_at DESC, order_id LIMIT ?""")
                .params(restaurantId, NEWEST).query(Published.class).list();
    }

    @Transactional(readOnly = true)
    public List<Rating> ratings() {
        return db.sql("SELECT restaurant_id, round(stars::numeric / count, 2) AS average, count FROM rating").query(Rating.class).list();
    }

    @Transactional(readOnly = true)
    public Rating rating(UUID restaurantId) {
        return db.sql("SELECT restaurant_id, round(stars::numeric / count, 2) AS average, count FROM rating WHERE restaurant_id = ?")
                .param(restaurantId).query(Rating.class).optional().orElse(new Rating(restaurantId, null, 0));
    }

    private Own find(UUID customerId, UUID orderId, String lock) {
        return db.sql("SELECT order_id, restaurant_id, stars, text, written_at FROM review WHERE order_id = ? AND customer_id = ?" + lock)
                .params(orderId, customerId).query(Own.class).optional().orElseThrow(() ->
                        new ApiException(HttpStatus.NOT_FOUND, "NOT_DELIVERED", "You can review an order once it is delivered to you."));
    }
}
