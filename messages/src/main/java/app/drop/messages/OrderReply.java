package app.drop.messages;

import com.fasterxml.jackson.annotation.JsonSubTypes;

import java.util.UUID;

/** The result of a command, sent back to order-service. */
@JsonSubTypes({
        @JsonSubTypes.Type(OrderReply.PaymentAuthorized.class),
        @JsonSubTypes.Type(OrderReply.PaymentDeclined.class),
        @JsonSubTypes.Type(OrderReply.PaymentCaptured.class),
        @JsonSubTypes.Type(OrderReply.CaptureFailed.class),
        @JsonSubTypes.Type(OrderReply.AuthorizationCancelled.class),
        @JsonSubTypes.Type(OrderReply.RestaurantAccepted.class),
        @JsonSubTypes.Type(OrderReply.RestaurantRejected.class),
        @JsonSubTypes.Type(OrderReply.TicketCancelled.class),
        @JsonSubTypes.Type(OrderReply.DriverAssigned.class),
        @JsonSubTypes.Type(OrderReply.DriverReleased.class),
        @JsonSubTypes.Type(OrderReply.CookingStarted.class)})
public sealed interface OrderReply extends OrderMessage {

    record PaymentAuthorized(UUID orderId, int attempt) implements OrderReply {
    }

    record PaymentDeclined(UUID orderId, int attempt, String reason) implements OrderReply {
    }

    record PaymentCaptured(UUID orderId) implements OrderReply {
    }

    /** The provider gave a clear no. A timeout is not a failure and never leads here. */
    record CaptureFailed(UUID orderId, String reason) implements OrderReply {
    }

    record AuthorizationCancelled(UUID orderId) implements OrderReply {
    }

    record RestaurantAccepted(UUID orderId) implements OrderReply {
    }

    record RestaurantRejected(UUID orderId) implements OrderReply {
    }

    record TicketCancelled(UUID orderId) implements OrderReply {
    }

    record DriverAssigned(UUID orderId, UUID driverId, String driverName) implements OrderReply {
    }

    record DriverReleased(UUID orderId) implements OrderReply {
    }

    /** Moves nothing. It tells a kitchen that is cooking from one that never got the message. */
    record CookingStarted(UUID orderId) implements OrderReply {
    }
}
