package app.drop.gateway;

import io.micrometer.observation.ObservationPredicate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.observation.ServerRequestObservationContext;

/** What goes into the traces. They leave this service only with docker-compose.observe.yml. */
@Configuration
class ObservabilityConfig {

    /** Docker asks for the health every few seconds. That is no news. */
    @Bean
    ObservationPredicate noHealthChecks() {
        return (name, context) -> !(context instanceof ServerRequestObservationContext request)
                || !request.getCarrier().getRequestURI().startsWith("/actuator");
    }
}
