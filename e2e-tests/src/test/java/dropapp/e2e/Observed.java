package dropapp.e2e;

import static dropapp.e2e.Api.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** What Jaeger and Prometheus know. Needs the stack with docker-compose.observe.yml. */
final class Observed {
    static final String JAEGER = env("JAEGER_URL", "http://localhost:16686");
    static final String PROMETHEUS = env("PROMETHEUS_URL", "http://localhost:9090");

    /** One piece of work: in which service, what, and with which details. */
    record Span(String trace, String service, String name, JsonNode all) {
        String attribute(String key) {
            for (JsonNode a : all.get("attributes")) {
                if (a.get("key").asText().equals(key)) {
                    return a.get("value").get("stringValue").asText();
                }
            }
            return null;
        }
    }

    /** All spans of every trace that touches the order, by trace. */
    static Map<String, List<Span>> traces(String order) {
        var found = new TreeMap<String, List<Span>>();
        for (String service : List.of("order-service", "payment-service", "notification-service")) {
            String query = "query.service_name=" + service + "&query.attributes=" + enc("{\"order.id\":\"" + order + "\"}") + "&query.num_traces=100"
                    + "&query.start_time_min=" + enc(Instant.now().minusSeconds(1800).toString()) + "&query.start_time_max=" + enc(Instant.now().plusSeconds(5).toString());
            Reply reply = callAt(JAEGER, null, "GET", "/api/v3/traces?" + query, null, Map.of());
            if (reply.status() == 404) {
                continue; // none
            }
            assertThat(reply.status()).as(reply.toString()).isEqualTo(200);
            var here = new TreeMap<String, List<Span>>();
            for (JsonNode resource : reply.json().get("result").get("resourceSpans")) {
                String name = "?";
                for (JsonNode a : resource.get("resource").get("attributes")) {
                    if (a.get("key").asText().equals("service.name")) {
                        name = a.get("value").get("stringValue").asText();
                    }
                }
                for (JsonNode scope : resource.get("scopeSpans")) {
                    for (JsonNode span : scope.get("spans")) {
                        String trace = span.get("traceId").asText();
                        here.computeIfAbsent(trace, t -> new ArrayList<>()).add(new Span(trace, name, span.get("name").asText(), span));
                    }
                }
            }
            found.putAll(here);
        }
        return found;
    }

    /** The services that took part in the trace with this step. */
    static Set<String> services(String order, String step) {
        for (List<Span> trace : traces(order).values()) {
            if (trace.stream().anyMatch(s -> s.name().contains(step))) {
                var names = new TreeSet<String>();
                trace.forEach(s -> names.add(s.service()));
                return names;
            }
        }
        return Set.of();
    }

    /** The sum of a query, 0 if there is nothing. */
    static double number(String query) {
        Reply reply = callAt(PROMETHEUS, null, "GET", "/api/v1/query?query=" + enc(query), null, Map.of());
        assertThat(reply.status()).as(reply.toString()).isEqualTo(200);
        double sum = 0;
        for (JsonNode one : reply.json().get("data").get("result")) {
            sum += Double.parseDouble(one.get("value").get(1).asText());
        }
        return sum;
    }

    private Observed() {}
}
