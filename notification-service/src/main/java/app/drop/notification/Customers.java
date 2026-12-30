package app.drop.notification;

import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Asks Keycloak for a customer's mail address when a mail is about to go out. So addresses are in no message and no
 * second database, and a changed one is right at once.
 */
@Component
class Customers {

    record Customer(String email, String firstName) {
    }

    private record Token(String access_token, long expires_in) {
    }

    private record Login(String token, Instant until) {
    }

    private final NotificationProperties.Keycloak keycloak;
    private final RestClient http;
    private volatile Login login;

    Customers(NotificationProperties properties, RestClient.Builder builder) {
        this.keycloak = properties.keycloak();
        this.http = builder.baseUrl(keycloak.url()).requestFactory(ClientHttpRequestFactoryBuilder.detect().build(
                HttpClientSettings.defaults().withConnectTimeout(Duration.ofSeconds(1)).withReadTimeout(Duration.ofSeconds(3)))).build();
    }

    /** Empty when there is no such customer, or none with an address. */
    Optional<Customer> find(UUID id) {
        try {
            var customer = http.get().uri("/admin/realms/{realm}/users/{id}", keycloak.realm(), id)
                    .headers(h -> h.setBearerAuth(token())).retrieve().body(Customer.class);
            if (customer == null || customer.email() == null || customer.email().isBlank()) {
                return Optional.empty();
            }
            return Optional.of(customer.firstName() == null ? new Customer(customer.email(), "there") : customer);
        } catch (HttpClientErrorException.NotFound e) {
            return Optional.empty();
        } catch (HttpClientErrorException e) {
            if (e.getStatusCode() == HttpStatus.UNAUTHORIZED) {
                login = null; // Keycloak was set up anew; the next try logs in again
            }
            throw e;
        }
    }

    private String token() {
        var current = login;
        if (current == null || current.until().isBefore(Instant.now())) {
            var form = new LinkedMultiValueMap<String, String>();
            form.add("grant_type", "client_credentials");
            form.add("client_id", keycloak.clientId());
            form.add("client_secret", keycloak.clientSecret());
            var token = http.post().uri("/realms/{realm}/protocol/openid-connect/token", keycloak.realm())
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form).retrieve().body(Token.class);
            current = new Login(token.access_token(), Instant.now().plusSeconds(token.expires_in() - 30));
            login = current;
        }
        return current.token();
    }
}
