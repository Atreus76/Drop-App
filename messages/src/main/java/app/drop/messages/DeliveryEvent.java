package app.drop.messages;

import com.fasterxml.jackson.annotation.JsonSubTypes;

import java.time.Instant;
import java.util.UUID;

/** What happened on the road. */
@JsonSubTypes({
        @JsonSubTypes.Type(DeliveryEvent.OrderPickedUp.class),
        @JsonSubTypes.Type(DeliveryEvent.DeliveryCompleted.class)})
public sealed interface DeliveryEvent extends OrderMessage {

    record OrderPickedUp(UUID orderId, Instant at) implements DeliveryEvent {
    }

    record DeliveryCompleted(UUID orderId, Instant at) implements DeliveryEvent {
    }
}
