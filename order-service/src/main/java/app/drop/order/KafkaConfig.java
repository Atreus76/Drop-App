package app.drop.order;

import app.drop.messages.Topics;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin.NewTopics;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.util.backoff.ExponentialBackOff;
import org.springframework.util.backoff.FixedBackOff;
import tools.jackson.core.JacksonException;

import java.util.stream.Stream;

@Configuration
@EnableScheduling
class KafkaConfig {

    private static final Logger log = LoggerFactory.getLogger(KafkaConfig.class);
    private static final int PARTITIONS = 3;

    /** The topics this service reads or writes. Creating one that exists does nothing. */
    @Bean
    NewTopics topics() {
        return new NewTopics(Stream.of(Topics.PAYMENT_COMMANDS, Topics.RESTAURANT_COMMANDS, Topics.DELIVERY_COMMANDS,
                        Topics.ORDER_REPLIES, Topics.DELIVERY_EVENTS, Topics.ORDER_EVENTS)
                .flatMap(topic -> Stream.of(topic, deadLetters(topic)))
                .map(topic -> TopicBuilder.name(topic).partitions(PARTITIONS).build())
                .toArray(NewTopic[]::new));
    }

    private static String deadLetters(String topic) {
        return topic + ".dead";
    }

    /** Tries a failed message again after 1, 2, 4 and 8 seconds, then puts it aside so that the others can go on. */
    @Bean
    DefaultErrorHandler errorHandler(KafkaTemplate<String, String> kafka, MeterRegistry metrics) {
        var putAside = new DeadLetterPublishingRecoverer(kafka,
                (record, e) -> new TopicPartition(deadLetters(record.topic()), record.partition()));
        var tries = new ExponentialBackOff(1_000, 2);
        tries.setMaxAttempts(4);
        var handler = new DefaultErrorHandler((record, e) -> {
            log.error("ALERT: message put aside in {}, key {}", deadLetters(record.topic()), record.key(), e);
            metrics.counter("messages.dead", "topic", record.topic()).increment();
            putAside.accept(record, e);
        }, tries);
        // A message that cannot be read now cannot be read later.
        handler.addNotRetryableExceptions(IllegalArgumentException.class, JacksonException.class);
        // The message is fine when the database is away: wait for as long as it takes.
        handler.setBackOffFunction((record, e) ->
                isDatabaseAway(e) ? new FixedBackOff(2_000, FixedBackOff.UNLIMITED_ATTEMPTS) : null);
        return handler;
    }

    private static boolean isDatabaseAway(Throwable e) {
        for (var cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof CannotCreateTransactionException || cause instanceof CannotGetJdbcConnectionException
                    || cause instanceof TransientDataAccessException) {
                return true;
            }
        }
        return false;
    }

    /** Counts from zero. Otherwise the first message put aside would look like a counter that always stood at one. */
    @Bean
    ApplicationListener<ApplicationReadyEvent> countDeadMessages(KafkaListenerEndpointRegistry listeners, MeterRegistry metrics) {
        return ready -> listeners.getListenerContainers().stream()
                .flatMap(l -> Stream.of(l.getContainerProperties().getTopics()))
                .forEach(topic -> metrics.counter("messages.dead", "topic", topic));
    }
}
