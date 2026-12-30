package app.drop.notification;

import io.micrometer.tracing.Tracer;
import org.springframework.stereotype.Component;

import java.util.UUID;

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

    /** Does the work as a part of the saved trace, or without a trace if there is none. */
    void goOn(String trace, String name, UUID orderId, Runnable work) {
        if (trace == null) {
            work.run();
            return;
        }
        var part = trace.split("-");
        var parent = tracer.traceContextBuilder().traceId(part[1]).spanId(part[2]).sampled(part[3].equals("01")).build();
        var span = tracer.spanBuilder().setParent(parent).name(name).tag("order.id", orderId.toString()).start();
        try (var ignored = tracer.withSpan(span)) {
            work.run();
        } catch (RuntimeException e) {
            span.error(e);
            throw e;
        } finally {
            span.end();
        }
    }
}
