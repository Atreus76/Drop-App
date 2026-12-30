package app.drop.tracking;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.concurrent.Executors;

/**
 * Redis Pub/Sub between the copies of this service. A driver's position reaches one copy, and the customer may be
 * connected to another, so every update goes to all of them. Each passes it on to its own customers, if any.
 */
@Component
class LiveChannel {

    private static final ChannelTopic TOPIC = new ChannelTopic("live");

    private final StringRedisTemplate redis;
    private final JsonMapper json;

    LiveChannel(StringRedisTemplate redis, JsonMapper json) {
        this.redis = redis;
        this.json = json;
    }

    void publish(LiveUpdate update) {
        redis.convertAndSend(TOPIC.getTopic(), json.writeValueAsString(update));
    }

    @Configuration
    static class Receiving {

        @Bean
        RedisMessageListenerContainer liveUpdates(RedisConnectionFactory redis, LiveSessions sessions, JsonMapper json) {
            var container = new RedisMessageListenerContainer();
            container.setConnectionFactory(redis);
            // One thread, so that the updates of an order keep their sequence.
            container.setTaskExecutor(Executors.newSingleThreadExecutor(r -> new Thread(r, "live-updates")));
            container.setSubscriptionExecutor(Executors.newSingleThreadExecutor(r -> new Thread(r, "live-subscription")));
            container.setRecoveryInterval(1_000);
            container.setAutoStartup(false); // see StartListening
            container.addMessageListener((message, pattern) ->
                    sessions.receive(json.readValue(message.getBody(), LiveUpdate.class)), TOPIC);
            return container;
        }
    }

    /**
     * Starts to listen, and tries again until Redis answers. By default one missed second while the service starts
     * would end the whole service. Once it listens, the container itself comes back after an outage.
     */
    @Component
    static class StartListening {

        private static final Logger log = LoggerFactory.getLogger(LiveChannel.class);

        private final RedisMessageListenerContainer liveUpdates;

        StartListening(RedisMessageListenerContainer liveUpdates) {
            this.liveUpdates = liveUpdates;
        }

        @Scheduled(fixedDelay = 1_000)
        void ifNotYet() {
            if (liveUpdates.isRunning()) {
                return;
            }
            try {
                liveUpdates.start();
            } catch (RuntimeException e) {
                log.warn("Can't listen for live updates yet: {}", e.toString());
                liveUpdates.stop(); // or the next start would do nothing
            }
        }
    }
}
