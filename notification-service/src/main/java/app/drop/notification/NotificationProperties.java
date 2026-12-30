package app.drop.notification;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.time.ZoneId;

/**
 * @param webAddress where customers open the app
 * @param from       the sender of every mail
 * @param timeZone   for the times in the mails
 * @param retryDelay the wait after the first failed try. It doubles each time, up to one minute
 * @param giveUpAfter older news is of no use to anyone
 */
@ConfigurationProperties("drop.notification")
record NotificationProperties(String webAddress, String from, ZoneId timeZone, Duration retryDelay, Duration giveUpAfter,
                              Keycloak keycloak) {

    record Keycloak(String url, String realm, String clientId, String clientSecret) {
    }
}
