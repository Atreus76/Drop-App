package dropapp.e2e;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Everything the tests assume about the platform's public API: addresses, users, paths, fields.
 * When the API changes, this is the only file to edit.
 */
final class Api {
    static final String GATEWAY = env("GATEWAY_URL", "http://localhost:8080");
    static final String KEYCLOAK = env("KEYCLOAK_URL", "http://localhost:8180");
    static final String REALM = env("KEYCLOAK_REALM", "drop");
    static final String CLIENT = env("KEYCLOAK_CLIENT", "drop-tests");

    enum User {
        CUSTOMER("customer1", "CUSTOMER"), OTHER_CUSTOMER("customer2", "CUSTOMER"),
        OWNER("owner1", "RESTAURANT"), OTHER_OWNER("owner2", "RESTAURANT"),
        DRIVER("driver1", "DRIVER"), ADMIN("admin1", "ADMIN");

        final String username;
        final String role;

        User(String username, String role) {
            this.username = username;
            this.role = role;
        }

        String password() {
            return env("TEST_PASSWORD", "password");
        }
    }

    static final String ME = "/api/me";
    static final String RESTAURANTS = "/api/restaurants";
    static final String ORDERS = "/api/orders";

    static String menu(String restaurant) {
        return RESTAURANTS + "/" + restaurant + "/menu";
    }

    static String items(String restaurant) {
        return menu(restaurant) + "/items";
    }

    static String item(String restaurant, String item) {
        return items(restaurant) + "/" + item;
    }

    static Map<String, Object> dish(String name, Object price) {
        return Map.of("name", name, "description", "Made by a test", "price", price, "available", true);
    }

    static Map<String, Object> line(String item, Object quantity) {
        return Map.of("menuItemId", item, "quantity", quantity);
    }

    static Map<String, Object> order(String restaurant, List<Map<String, Object>> lines) {
        return Map.of("restaurantId", restaurant, "deliveryAddress", "24 Hàng Bài, Hà Nội",
                "driverNote", "Blue gate, second floor", "items", lines);
    }

    // ---- plumbing ----

    static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    record Reply(int status, String body) {
        JsonNode json() {
            try {
                return JSON.readTree(body);
            } catch (Exception e) {
                throw new AssertionError("Not JSON (status " + status + "): " + body, e);
            }
        }
    }

    static Reply login(String username, String password) {
        String form = "grant_type=password&scope=openid&client_id=" + enc(CLIENT)
                + "&username=" + enc(username) + "&password=" + enc(password);
        return send(HttpRequest.newBuilder(URI.create(KEYCLOAK + "/realms/" + REALM + "/protocol/openid-connect/token"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(BodyPublishers.ofString(form)));
    }

    /** A new token for each call, so a slow run never fails because a token expired. */
    static String token(User user) {
        Reply reply = login(user.username, user.password());
        if (reply.status() != 200) {
            throw new AssertionError("Cannot log in as " + user.username + ": " + reply);
        }
        return reply.json().get("access_token").asText();
    }

    static Reply call(User user, String method, String path, Object body) {
        return callWithToken(user == null ? null : token(user), method, path, body);
    }

    static Reply get(User user, String path) {
        return call(user, "GET", path, null);
    }

    static Reply callWithToken(String token, String method, String path, Object body) {
        return callWithToken(token, method, path, body, Map.of());
    }

    static Reply callWithToken(String token, String method, String path, Object body, Map<String, String> headers) {
        return callAt(GATEWAY, token, method, path, body, headers);
    }

    static Reply callAt(String host, String token, String method, String path, Object body, Map<String, String> headers) {
        try {
            var request = HttpRequest.newBuilder(URI.create(host + path)).method(method,
                    body == null ? BodyPublishers.noBody() : BodyPublishers.ofString(JSON.writeValueAsString(body)));
            if (body != null) {
                request.header("Content-Type", "application/json");
            }
            headers.forEach(request::header);
            if (token != null) {
                request.header("Authorization", "Bearer " + token);
            }
            return send(request);
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    private static Reply send(HttpRequest.Builder request) {
        try {
            var response = HTTP.send(request.timeout(Duration.ofSeconds(30)).build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new Reply(response.statusCode(), response.body());
        } catch (Exception e) {
            throw new AssertionError("Request failed: " + e, e);
        }
    }

    static String enc(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    static String env(String name, String fallback) {
        return System.getenv().getOrDefault(name, fallback);
    }

    private Api() {}
}
