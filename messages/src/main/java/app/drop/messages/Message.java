package app.drop.messages;

import com.fasterxml.jackson.annotation.JsonTypeInfo;

import java.util.UUID;

/** A message about one order or one restaurant. Its JSON has a "type" field with the class name. */
@JsonTypeInfo(use = JsonTypeInfo.Id.SIMPLE_NAME, property = "type")
public sealed interface Message permits OrderMessage, RestaurantEvent, ReviewEvent {

    /** The Kafka key: the ID of the order or restaurant. One topic delivers the messages with the same key in sequence. */
    UUID key();
}
