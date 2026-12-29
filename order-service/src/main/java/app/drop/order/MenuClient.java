package app.drop.order;

import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.cloud.client.circuitbreaker.CircuitBreaker;
import org.springframework.cloud.client.circuitbreaker.CircuitBreakerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.util.Optional;
import java.util.UUID;

/**
 * Reads a menu from restaurant-service, with short timeouts. When calls keep failing, the circuit breaker
 * stops trying for a few seconds, so customers get an answer at once and the other service can recover.
 */
@Component
class MenuClient {

    private final RestClient http;
    private final CircuitBreaker breaker;

    MenuClient(RestClient.Builder builder, CircuitBreakerFactory<?, ?> breakers, DropProperties properties) {
        var service = properties.restaurantService();
        this.http = builder
                .baseUrl(service.url())
                .requestFactory(ClientHttpRequestFactoryBuilder.detect().build(HttpClientSettings.defaults()
                        .withTimeouts(service.connectTimeout(), service.readTimeout())))
                .build();
        this.breaker = breakers.create("restaurant-service");
    }

    /** Empty when there is no such restaurant. */
    Optional<Menu> menuOf(UUID restaurantId) {
        return breaker.run(() -> fetch(restaurantId), failure -> {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "RESTAURANT_SERVICE_UNAVAILABLE",
                    "We can't reach the restaurant's menu right now. Nothing was ordered. Please try again in a moment.",
                    failure);
        });
    }

    private Optional<Menu> fetch(UUID restaurantId) {
        try {
            return Optional.ofNullable(http.get()
                    .uri("/api/restaurants/{id}/menu", restaurantId)
                    .retrieve()
                    .body(Menu.class));
        } catch (HttpClientErrorException.NotFound e) {
            // A clear answer, not a failure: it must not open the circuit breaker.
            return Optional.empty();
        }
    }
}
