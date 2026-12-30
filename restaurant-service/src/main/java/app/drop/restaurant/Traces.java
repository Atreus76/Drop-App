package app.drop.restaurant;

import io.micrometer.tracing.Tracer;
import org.springframework.stereotype.Component;

/**
 * Lets a trace go on after a row in the database. Whoever saves work for later saves {@link #current()} with it.
 * The text is a "traceparent", the W3C standard that Kafka messages and HTTP calls carry too.
 */
@Component
class Traces {

    private final Tracer tracer;

    Traces(Tracer tracer) {
        this.tracer = tracer;
    }

    /** Null when nothing is being traced. */
    String current() {
        var span = tracer.currentSpan();
        if (span == null || span.context().traceId().isEmpty()) {
            return null;
        }
        var c = span.context();
        return "00-" + c.traceId() + "-" + c.spanId() + (Boolean.TRUE.equals(c.sampled()) ? "-01" : "-00");
    }
}
