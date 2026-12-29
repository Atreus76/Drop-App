package app.drop.messages;

import com.fasterxml.jackson.annotation.JsonTypeInfo;

import java.util.UUID;

/** A message about one order. Its JSON has a "type" field with the class name. */
@JsonTypeInfo(use = JsonTypeInfo.Id.SIMPLE_NAME, property = "type")
public sealed interface Message permits PaymentCommand, RestaurantCommand, DeliveryCommand,
        OrderReply, OrderEvent, RestaurantEvent, DeliveryEvent {

    UUID orderId();
}
