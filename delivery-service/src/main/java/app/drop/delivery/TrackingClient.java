package app.drop.delivery;

import app.drop.messages.Location;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.cloud.client.circuitbreaker.CircuitBreaker;
import org.springframework.cloud.client.circuitbreaker.CircuitBreakerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/** Asks tracking-service who is near, with short timeouts and a circuit breaker. */
@Component
class TrackingClient {

    private static final Logger log = LoggerFactory.getLogger(TrackingClient.class);

    private final RestClient http;
    private final CircuitBreaker breaker;

    TrackingClient(RestClient.Builder builder, CircuitBreakerFactory<?, ?> breakers,
                   @Value("${drop.tracking-service.url}") String url,
                   @Value("${drop.tracking-service.connect-timeout}") Duration connectTimeout,
                   @Value("${drop.tracking-service.read-timeout}") Duration readTimeout) {
        this.http = builder.baseUrl(url)
                .requestFactory(ClientHttpRequestFactoryBuilder.detect().build(
                        HttpClientSettings.defaults().withTimeouts(connectTimeout, readTimeout)))
                .build();
        this.breaker = breakers.create("tracking-service");
    }

    /** Nearest first. Nobody when tracking-service does not answer: the search simply tries again a second later. */
    List<UUID> nearestDrivers(Location to, int limit) {
        return breaker.run(() -> http.get()
                .uri("/internal/nearest-drivers?lat={lat}&lng={lng}&limit={limit}", to.lat(), to.lng(), limit)
                .retrieve().body(new ParameterizedTypeReference<List<UUID>>() { }), failure -> {
            log.warn("Can't ask who is near: {}", failure.toString());
            return List.of();
        });
    }
}
