package app.drop.payment;

import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.time.Duration;

@Configuration
@EnableConfigurationProperties(CardConfig.StripeProperties.class)
class CardConfig {

    @ConfigurationProperties("drop.stripe")
    record StripeProperties(String secretKey, String apiBase, Duration connectTimeout, Duration readTimeout) {
    }

    @Bean
    CardProvider cardProvider(StripeProperties stripe, JdbcClient db) {
        var log = LoggerFactory.getLogger(CardConfig.class);
        if (stripe.secretKey().isBlank()) {
            log.info("No Stripe key: using simulated cards");
            return new SimulatedCards(db);
        }
        if (!stripe.secretKey().startsWith("sk_test_") && !stripe.secretKey().startsWith("rk_test_")) {
            throw new IllegalStateException("Only Stripe test keys are allowed. This project must never move real money.");
        }
        log.info("Using Stripe in test mode");
        return new StripeCards(stripe.secretKey(), stripe.apiBase(), stripe.connectTimeout(), stripe.readTimeout());
    }
}
