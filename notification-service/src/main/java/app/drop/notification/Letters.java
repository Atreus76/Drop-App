package app.drop.notification;

import app.drop.messages.OrderEvent;
import app.drop.messages.OrderEvent.OrderCancelled;
import app.drop.messages.OrderEvent.OrderConfirmed;
import app.drop.messages.OrderEvent.OrderDelivered;
import app.drop.messages.OrderEvent.OrderOnTheWay;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** What the mails say. They are plain text, so nothing in a name can become HTML. */
@Component
class Letters {

    record Letter(String kind, String subject, String body) {
    }

    private final NotificationProperties properties;
    private final DateTimeFormatter time;

    Letters(NotificationProperties properties) {
        this.properties = properties;
        this.time = DateTimeFormatter.ofPattern("HH:mm").withZone(properties.timeZone());
    }

    Letter about(OrderEvent event) {
        var o = event.details();
        var restaurant = oneLine(o.restaurantName());
        var letter = switch (event) {
            case OrderConfirmed e -> new Letter("CONFIRMED", "%s is cooking your order %d".formatted(restaurant, o.number()), """
                    %s has accepted your order, and %s will bring it to you.

                    We charged %s to your card.""".formatted(restaurant, driver(o.driverName()), money(o.total())));
            case OrderOnTheWay e -> new Letter("ON_THE_WAY", "Your order %d is on its way".formatted(o.number()), """
                    %s left %s with your food at %s.""".formatted(capital(driver(o.driverName())), restaurant, at(e.at())));
            case OrderDelivered e -> new Letter("DELIVERED", "Your order %d was delivered".formatted(o.number()), """
                    %s delivered your food from %s at %s. Enjoy your meal!

                    How was it? You can rate it on the page of your order.""".formatted(capital(driver(o.driverName())), restaurant, at(e.at())));
            case OrderCancelled e -> new Letter("CANCELLED", "Your order %d was cancelled".formatted(o.number()), """
                    Your order at %s was cancelled. %s

                    You were not charged.""".formatted(restaurant, reason(e.reason())));
        };
        return new Letter(letter.kind(), letter.subject(), letter.body()
                + "\n\nYour order: " + properties.webAddress() + "/#/orders/" + event.orderId() + "\n");
    }

    private static String reason(String reason) {
        return switch (reason) {
            case "CUSTOMER" -> "You cancelled it in time.";
            case "NOT_PAID_IN_TIME" -> "It was not paid in time.";
            case "RESTAURANT_REJECTED" -> "The restaurant can't take it this time.";
            case "RESTAURANT_NO_ANSWER" -> "The restaurant did not answer in time.";
            case "NO_DRIVER" -> "No driver was free to bring it.";
            case "CHARGE_FAILED" -> "Your card could not be charged.";
            default -> ""; // a reason that is newer than this service
        };
    }

    private String at(Instant instant) {
        return time.format(instant);
    }

    private static String money(long amount) {
        return String.format(Locale.US, "%,d ₫", amount);
    }

    private static String driver(String name) {
        return name == null ? "a driver" : oneLine(name);
    }

    private static String capital(String text) {
        return text.equals("a driver") ? "A driver" : text;
    }

    /** A line break in a subject could add a header to the mail. */
    private static String oneLine(String text) {
        return text.replaceAll("[\\p{Cntrl}\\u2028\\u2029]+", " ").strip();
    }
}
