package app.drop.tracking;

import io.lettuce.core.resource.Delay;
import io.netty.resolver.DefaultAddressResolverGroup;
import org.springframework.boot.data.redis.autoconfigure.ClientResourcesBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

@Configuration
class RedisConfig {

    /**
     * Finds Redis again quickly, also under a new address. By default, the Redis client looks up names itself and
     * remembers an address for as long as the network says, which is 10 minutes with Docker. Java's own lookup
     * remembers it for one second (see the Dockerfile). And the client would wait up to 30 seconds between two tries.
     */
    @Bean
    ClientResourcesBuilderCustomizer findRedisAgain() {
        return resources -> resources
                .addressResolverGroup(DefaultAddressResolverGroup.INSTANCE)
                .reconnectDelay(Delay.constant(Duration.ofSeconds(1)));
    }
}
