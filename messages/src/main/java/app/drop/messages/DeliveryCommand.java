package app.drop.messages;

import com.fasterxml.jackson.annotation.JsonSubTypes;

import java.util.UUID;

/** What order-service asks delivery-service to do. */
@JsonSubTypes({
        @JsonSubTypes.Type(DeliveryCommand.AssignDriver.class),
        @JsonSubTypes.Type(DeliveryCommand.ReleaseDriver.class)})
public sealed interface DeliveryCommand extends OrderMessage {

    /** Find a driver, and keep trying until {@link ReleaseDriver} comes. */
    record AssignDriver(UUID orderId, long orderNumber, String restaurantName, Location pickup,
                        Location dropoff, String deliveryAddress, String driverNote) implements DeliveryCommand {
    }

    /** Stop searching, or free the driver. Safe to repeat, and safe when there is no driver. */
    record ReleaseDriver(UUID orderId) implements DeliveryCommand {
    }
}
