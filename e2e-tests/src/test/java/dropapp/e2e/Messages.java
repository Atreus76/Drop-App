package dropapp.e2e;

import static dropapp.e2e.Api.*;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;

/** Listens to all topics, and can send any message again. */
final class Messages implements AutoCloseable {
    static final String KAFKA = env("KAFKA_SERVERS", "localhost:9094");

    final List<ConsumerRecord<String, String>> seen = new CopyOnWriteArrayList<>();
    private final Set<String> repeated = ConcurrentHashMap.newKeySet();
    private final KafkaProducer<String, String> producer;
    private final Thread listener;
    private volatile boolean open = true;
    /** While true, every message is delivered twice. */
    volatile boolean repeatEverything;

    Messages() {
        var settings = new Properties();
        settings.putAll(Map.of("bootstrap.servers", KAFKA, "group.id", "tests-" + UUID.randomUUID(),
                "auto.offset.reset", "earliest", "metadata.max.age.ms", "2000"));
        producer = new KafkaProducer<>(settings, new StringSerializer(), new StringSerializer());
        var consumer = new KafkaConsumer<>(settings, new StringDeserializer(), new StringDeserializer());
        consumer.subscribe(Pattern.compile("(payment|restaurant|order|delivery)\\..*"));
        listener = Thread.ofVirtual().start(() -> {
            try (consumer) {
                while (open) {
                    for (var record : consumer.poll(Duration.ofMillis(100))) {
                        seen.add(record);
                        if (repeatEverything && !record.topic().endsWith(".dead") && repeated.add(id(record))) {
                            send(record, id(record));
                        }
                    }
                }
            }
        });
    }

    static String id(ConsumerRecord<String, String> record) {
        return new String(record.headers().lastHeader("message-id").value());
    }

    static String type(ConsumerRecord<String, String> record) {
        try {
            return JSON.readTree(record.value()).get("type").asText();
        } catch (Exception e) {
            return "unreadable";
        }
    }

    /** All different messages about one order (a repeated one counts once), as sent. */
    List<ConsumerRecord<String, String>> of(String order) {
        var ids = new java.util.HashSet<String>();
        var found = new ArrayList<ConsumerRecord<String, String>>();
        for (var record : seen) {
            if (order.equals(record.key()) && !record.topic().endsWith(".dead") && ids.add(id(record))) {
                found.add(record);
            }
        }
        return found;
    }

    ConsumerRecord<String, String> await(String order, String type) {
        return Saga.until(Duration.ofSeconds(30), () -> type + " was never sent for " + order,
                () -> of(order).stream().filter(r -> type(r).equals(type)).findFirst().orElse(null));
    }

    long count(String order, String type) {
        return of(order).stream().filter(r -> type(r).equals(type)).count();
    }

    void send(ConsumerRecord<String, String> record, String id) {
        send(record.topic(), record.key(), record.value(), id);
    }

    void send(String topic, String key, String value, String id) {
        var copy = new ProducerRecord<>(topic, key, value);
        if (id != null) {
            copy.headers().add("message-id", id.getBytes());
        }
        try {
            producer.send(copy).get();
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    @Override
    public void close() throws Exception {
        open = false;
        listener.join();
        producer.close();
    }
}
