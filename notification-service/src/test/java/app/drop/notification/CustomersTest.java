package app.drop.notification;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** What goes over the wire to Keycloak. */
class CustomersTest {

    private static final UUID LINH = UUID.randomUUID();

    private final List<String> logins = new CopyOnWriteArrayList<>();
    private volatile String goodToken = "one";
    private HttpServer keycloak;
    private Customers customers;

    @BeforeEach
    void start() throws IOException {
        keycloak = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        keycloak.createContext("/realms/drop/protocol/openid-connect/token", call -> {
            logins.add(call.getRequestHeaders().getFirst("Content-Type") + " " + new String(call.getRequestBody().readAllBytes(), UTF_8));
            answer(call, 200, "{\"access_token\": \"" + goodToken + "\", \"expires_in\": 900, \"token_type\": \"Bearer\"}");
        });
        keycloak.createContext("/admin/realms/drop/users/", call -> {
            if (!("Bearer " + goodToken).equals(call.getRequestHeaders().getFirst("Authorization"))) {
                answer(call, 401, "{}");
            } else if (call.getRequestURI().getPath().endsWith(LINH.toString())) {
                answer(call, 200, "{\"id\": \"x\", \"email\": \"linh@example.com\", \"firstName\": \"Linh\"}");
            } else {
                answer(call, 404, "{}");
            }
        });
        keycloak.start();
        customers = new Customers(new NotificationProperties(null, null, null, null, null, new NotificationProperties.Keycloak(
                "http://localhost:" + keycloak.getAddress().getPort(), "drop", "me", "secret")), RestClient.builder());
    }

    @AfterEach
    void stop() {
        keycloak.stop(0);
    }

    @Test
    void logsInOnceAndFindsTheAddress() {
        assertThat(customers.find(LINH)).contains(new Customers.Customer("linh@example.com", "Linh"));
        assertThat(customers.find(UUID.randomUUID())).isEmpty();
        assertThat(logins).containsExactly("application/x-www-form-urlencoded grant_type=client_credentials&client_id=me&client_secret=secret");
    }

    @Test
    void logsInAgainWhenTheTokenIsNoLongerGood() {
        customers.find(LINH);
        goodToken = "two";
        assertThatThrownBy(() -> customers.find(LINH)).isInstanceOf(HttpClientErrorException.class); // tried again later
        assertThat(customers.find(LINH)).isPresent();
    }

    private static void answer(com.sun.net.httpserver.HttpExchange call, int status, String json) throws IOException {
        var body = json.getBytes(UTF_8);
        call.getResponseHeaders().add("Content-Type", "application/json");
        call.sendResponseHeaders(status, body.length);
        try (call; var out = call.getResponseBody()) {
            out.write(body);
        }
    }
}
