package app.drop.messages;

import com.fasterxml.jackson.annotation.JsonSubTypes;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** What order-service asks restaurant-service to do. */
@JsonSubTypes({
        @JsonSubTypes.Type(RestaurantCommand.RequestAcceptance.class),
        @JsonSubTypes.Type(RestaurantCommand.StartCooking.class),
        @JsonSubTypes.Type(RestaurantCommand.CancelTicket.class)})
public sealed interface RestaurantCommand extends OrderMessage {

    /** @param answerBy only to show a countdown. order-service watches the deadline. */
    record RequestAcceptance(UUID orderId, long orderNumber, UUID restaurantId, List<Item> items, Instant answerBy)
            implements RestaurantCommand {

        public record Item(String name, int quantity) {
        }
    }

    /** @param driverName who will collect the food */
    record StartCooking(UUID orderId, String driverName) implements RestaurantCommand {
    }

    /** Safe to repeat, and safe when there is no ticket. */
    record CancelTicket(UUID orderId) implements RestaurantCommand {
    }
}
