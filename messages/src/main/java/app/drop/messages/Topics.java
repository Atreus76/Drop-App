package app.drop.messages;

/** The names of all topics. */
public final class Topics {

    public static final String PAYMENT_COMMANDS = "payment.commands";
    public static final String RESTAURANT_COMMANDS = "restaurant.commands";
    public static final String DELIVERY_COMMANDS = "delivery.commands";
    public static final String ORDER_REPLIES = "order.replies";
    public static final String ORDER_EVENTS = "order.events";
    public static final String RESTAURANT_EVENTS = "restaurant.events";
    public static final String DELIVERY_EVENTS = "delivery.events";
    public static final String REVIEW_EVENTS = "review.events";

    /** Kafka header with the unique ID of a message. The inbox uses it to skip duplicates. */
    public static final String MESSAGE_ID = "message-id";

    private Topics() {
    }
}
