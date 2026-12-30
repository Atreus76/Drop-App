package app.drop.messages;

import com.fasterxml.jackson.annotation.JsonSubTypes;

import java.time.Instant;
import java.util.UUID;

/** What happened to an order, for anyone who is interested. */
@JsonSubTypes({
        @JsonSubTypes.Type(OrderEvent.OrderConfirmed.class),
        @JsonSubTypes.Type(OrderEvent.OrderOnTheWay.class),
        @JsonSubTypes.Type(OrderEvent.OrderDelivered.class),
        @JsonSubTypes.Type(OrderEvent.OrderCancelled.class)})
public sealed interface OrderEvent extends OrderMessage {

    UUID customerId();

    Details details();

    /** Enough to tell people about the order without asking order-service, which may be down by then. */
    record Details(long number, UUID restaurantId, String restaurantName, long total, String driverName) {
    }

    record OrderConfirmed(UUID orderId, UUID customerId, UUID driverId, Details details) implements OrderEvent {
    }

    record OrderOnTheWay(UUID orderId, UUID customerId, Instant at, Details details) implements OrderEvent {
    }

    record OrderDelivered(UUID orderId, UUID customerId, Instant at, Details details) implements OrderEvent {
    }

    record OrderCancelled(UUID orderId, UUID customerId, String reason, Details details) implements OrderEvent {
    }
}
