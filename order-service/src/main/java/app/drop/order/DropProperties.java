package app.drop.order;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties("drop")
record DropProperties(long deliveryFee, RestaurantService restaurantService, Deadlines deadlines, Stuck stuck) {

    /** How long the saga waits. */
    record Deadlines(Duration payment, Duration restaurant, Duration driver) {
    }

    /**
     * When an order counts as stuck.
     *
     * @param after     for an answer from another service, and after a deadline that nobody acted on
     * @param afterWork for people: cooking, or driving to the customer
     */
    record Stuck(Duration after, Duration afterWork, Services services) {
    }

    /** Whom to ask why. */
    record Services(String payment, String restaurant, String delivery) {
    }

    record RestaurantService(String url, Duration connectTimeout, Duration readTimeout) {
    }
}
