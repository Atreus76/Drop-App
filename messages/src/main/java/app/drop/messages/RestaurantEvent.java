package app.drop.messages;

import com.fasterxml.jackson.annotation.JsonSubTypes;

import java.util.List;
import java.util.UUID;

/** What happened in a restaurant. */
@JsonSubTypes({
        @JsonSubTypes.Type(RestaurantEvent.FoodReady.class),
        @JsonSubTypes.Type(RestaurantEvent.MenuChanged.class)})
public sealed interface RestaurantEvent extends Message {

    record FoodReady(UUID orderId) implements RestaurantEvent, OrderMessage {
    }

    /**
     * The whole menu as it is now, not only the change. A reader that missed some of these needs only the newest one.
     * Of two, the one with the higher version is newer.
     */
    record MenuChanged(UUID restaurantId, long version, String name, String description, List<Dish> dishes)
            implements RestaurantEvent {
        @Override
        public UUID key() {
            return restaurantId;
        }
    }

    record Dish(UUID id, String name, String description, long price, boolean available) {
    }
}
