package app.drop.notification;

import io.micrometer.common.KeyValue;
import io.micrometer.observation.ObservationFilter;
import io.micrometer.observation.ObservationPredicate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.kafka.support.micrometer.KafkaRecordReceiverContext;
import org.springframework.web.servlet.HandlerMapping;

import java.util.Map;

/** What goes into the traces. They leave this service only with docker-compose.observe.yml. */
@Configuration
class ObservabilityConfig {

    /** Marks everything about an order with its ID. An order makes several traces, one per thing that someone did. */
    @Bean
    ObservationFilter orderId() {
        return context -> {
            var orderId = switch (context) {
                case ServerRequestObservationContext request
                        when request.getCarrier().getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE) instanceof Map<?, ?> path ->
                        path.get("orderId");
                case KafkaRecordReceiverContext message
                        when message.getRecord().value() instanceof String json && json.contains("\"orderId\"") ->
                        message.getRecord().key();
                default -> null;
            };
            // "High cardinality" keeps it out of the metrics, where every order would become a time series of its own.
            return orderId == null ? context : context.addHighCardinalityKeyValue(KeyValue.of("order.id", orderId.toString()));
        };
    }

    /** Docker asks for the health every few seconds. That is no news. */
    @Bean
    ObservationPredicate noHealthChecks() {
        return (name, context) -> !(context instanceof ServerRequestObservationContext request)
                || !request.getCarrier().getRequestURI().startsWith("/actuator");
    }
}
