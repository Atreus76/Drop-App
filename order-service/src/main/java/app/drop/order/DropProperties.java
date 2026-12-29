package app.drop.order;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties("drop")
record DropProperties(long deliveryFee, RestaurantService restaurantService, Deadlines deadlines) {

    /** How long the saga waits. */
    record Deadlines(Duration payment, Duration restaurant, Duration driver) {
    }

    record RestaurantService(String url, Duration connectTimeout, Duration readTimeout) {
    }
}
