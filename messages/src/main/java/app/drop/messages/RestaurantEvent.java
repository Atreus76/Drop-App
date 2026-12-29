package app.drop.messages;

import com.fasterxml.jackson.annotation.JsonSubTypes;

import java.util.UUID;

/** What happened in a kitchen. */
@JsonSubTypes(@JsonSubTypes.Type(RestaurantEvent.FoodReady.class))
public sealed interface RestaurantEvent extends Message {

    record FoodReady(UUID orderId) implements RestaurantEvent {
    }
}
