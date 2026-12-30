package app.drop.order;

import app.drop.messages.Message;
import app.drop.messages.Topics;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Sends messages without ever losing one. {@link #add} saves the message in the same transaction as the change
 * it belongs to, so either both exist or neither does. A poller then sends it to Kafka.
 * <p>
 * If this process stops between sending and deleting, the message goes out twice with the same ID.
 * The inbox of the receiver skips the second one.
 */
@Component
class Outbox {

    private static final Logger log = LoggerFactory.getLogger(Outbox.class);
    /** Any number, as long as every copy of this service uses the same one. */
    private static final long POLLER_LOCK = 7001;

    private final JdbcClient db;
    private final KafkaTemplate<String, String> kafka;
    private final JsonMapper json;
    private final Traces traces;
    private final Timer delay;

    Outbox(JdbcClient db, KafkaTemplate<String, String> kafka, JsonMapper json, Traces traces, MeterRegistry metrics) {
        this.db = db;
        this.kafka = kafka;
        this.json = json;
        this.traces = traces;
        this.delay = Timer.builder("outbox.delay").description("From saving a message to Kafka having it").register(metrics);
        Gauge.builder("outbox.waiting", db, d -> d.sql("SELECT count(*) FROM outbox").query(Long.class).single())
                .description("Messages that Kafka does not have yet").register(metrics);
    }

    /** Must run inside the transaction that makes the change; without one it fails. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void add(String topic, Message message) {
        db.sql("INSERT INTO outbox (message_id, topic, order_id, payload, trace) VALUES (?, ?, ?, ?, ?)")
                .params(UUID.randomUUID(), topic, message.key(),
                        // Naming the base type makes Jackson write the "type" field.
                        json.writerFor(Message.class).writeValueAsString(message),
                        traces.current())
                .update();
    }

    /** Whether Kafka does not have every message of this order yet. */
    boolean isWaiting(UUID orderId) {
        return db.sql("SELECT EXISTS (SELECT FROM outbox WHERE order_id = ?)").param(orderId).query(Boolean.class).single();
    }

    /**
     * One message at a time, in the order they were saved. Sending the next one only after Kafka has the last one
     * keeps the messages of an order in sequence even when a send fails halfway.
     */
    @Scheduled(fixedDelayString = "${drop.outbox.interval:100ms}")
    @Transactional
    public void send() throws Exception {
        // With two copies of this service, only one sends at a time.
        if (!db.sql("SELECT pg_try_advisory_xact_lock(?)").param(POLLER_LOCK).query(Boolean.class).single()) {
            return;
        }
        var waiting = db.sql("SELECT id, message_id, topic, order_id, payload, trace, created_at FROM outbox ORDER BY id LIMIT 100")
                .query(Row.class).list();
        for (var row : waiting) {
            var record = new ProducerRecord<>(row.topic(), row.orderId().toString(), row.payload());
            record.headers().add(Topics.MESSAGE_ID, row.messageId().toString().getBytes(UTF_8));
            if (row.trace() != null) {
                record.headers().add("traceparent", row.trace().getBytes(UTF_8)); // the reader continues the trace
            }
            try {
                kafka.send(record).get(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw e;
            } catch (Exception e) {
                log.warn("Kafka did not take a message; it stays in the outbox: {}", e.toString());
                return; // commits: what was sent before this one is gone from the outbox
            }
            db.sql("DELETE FROM outbox WHERE id = ?").param(row.id()).update();
            delay.record(Duration.between(row.createdAt(), Instant.now()));
        }
    }

    record Row(long id, UUID messageId, String topic, UUID orderId, String payload, String trace, Instant createdAt) {
    }
}
