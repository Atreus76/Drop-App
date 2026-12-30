package app.drop.messages;

import java.util.UUID;

/** A message about one order. */
public sealed interface OrderMessage extends Message permits PaymentCommand, RestaurantCommand, DeliveryCommand,
        OrderReply, OrderEvent, DeliveryEvent, RestaurantEvent.FoodReady {

    UUID orderId();

    @Override
    default UUID key() {
        return orderId();
    }
}
