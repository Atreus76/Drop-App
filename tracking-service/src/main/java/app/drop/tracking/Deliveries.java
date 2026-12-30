package app.drop.tracking;

import app.drop.messages.OrderEvent;
import app.drop.messages.OrderEvent.OrderCancelled;
import app.drop.messages.OrderEvent.OrderConfirmed;
import app.drop.messages.OrderEvent.OrderDelivered;
import app.drop.messages.OrderEvent.OrderOnTheWay;
import app.drop.messages.Topics;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Which driver is bringing which order, and to whom. Learned from order-service's events and kept in Redis, so that
 * both copies of this service know it. There is no inbox: hearing the same event twice changes nothing.
 */
@Component
class Deliveries {

    /** Long after any delivery, so that nothing stays forever if an event is lost. */
    private static final Duration AT_MOST = Duration.ofDays(1);

    record Delivery(UUID customerId, UUID driverId) {
    }

    private final StringRedisTemplate redis;
    private final LiveChannel live;
    private final JsonMapper json;

    Deliveries(StringRedisTemplate redis, LiveChannel live, JsonMapper json) {
        this.redis = redis;
        this.live = live;
        this.json = json;
    }

    @KafkaListener(topics = Topics.ORDER_EVENTS)
    void receive(ConsumerRecord<String, String> record) {
        switch (json.readValue(record.value(), OrderEvent.class)) {
            case OrderConfirmed e -> {
                if (e.driverId() != null) { // null in messages from before this service existed
                    start(e);
                }
            }
            case OrderOnTheWay e -> { } // the customer follows the driver since the charge
            case OrderDelivered e -> end(e.orderId());
            case OrderCancelled e -> end(e.orderId());
        }
    }

    private void start(OrderConfirmed e) {
        redis.opsForHash().putAll(order(e.orderId()),
                Map.of("customer", e.customerId().toString(), "driver", e.driverId().toString()));
        redis.expire(order(e.orderId()), AT_MOST);
        // A set, not one value: the driver's next order may start here before the news that this one ended.
        redis.opsForSet().add(driver(e.driverId()), e.orderId().toString());
        redis.expire(driver(e.driverId()), AT_MOST);
    }

    private void end(UUID orderId) {
        find(orderId).ifPresent(delivery -> {
            // First stop the flow of positions, then forget the order. After a crash in between, the event comes again.
            redis.opsForSet().remove(driver(delivery.driverId()), orderId.toString());
            redis.delete(order(orderId));
        });
        live.publish(LiveUpdate.ended(orderId));
    }

    Optional<Delivery> find(UUID orderId) {
        var values = redis.<String, String>opsForHash().entries(order(orderId));
        return values.isEmpty() ? Optional.empty()
                : Optional.of(new Delivery(UUID.fromString(values.get("customer")), UUID.fromString(values.get("driver"))));
    }

    Set<UUID> ordersOf(UUID driverId) {
        var orders = redis.opsForSet().members(driver(driverId));
        return orders == null ? Set.of() : orders.stream().map(UUID::fromString).collect(Collectors.toSet());
    }

    private static String order(UUID id) {
        return "order:" + id;
    }

    private static String driver(UUID id) {
        return "driver:" + id + ":orders";
    }
}
