package app.drop.messages;

import com.fasterxml.jackson.annotation.JsonSubTypes;

import java.util.UUID;

/** What happened to an order, for anyone who is interested. */
@JsonSubTypes({
        @JsonSubTypes.Type(OrderEvent.OrderConfirmed.class),
        @JsonSubTypes.Type(OrderEvent.OrderCancelled.class),
        @JsonSubTypes.Type(OrderEvent.OrderDelivered.class)})
public sealed interface OrderEvent extends Message {

    record OrderConfirmed(UUID orderId, UUID customerId, UUID driverId) implements OrderEvent {
    }

    record OrderCancelled(UUID orderId, UUID customerId, String reason) implements OrderEvent {
    }

    record OrderDelivered(UUID orderId, UUID customerId) implements OrderEvent {
    }
}
