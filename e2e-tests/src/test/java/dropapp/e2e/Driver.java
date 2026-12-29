package dropapp.e2e;

import static dropapp.e2e.Api.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** A driver played by the tests, through the simulator's login. */
record Driver(String id, String name) {
    /** Right at the restaurant "Bếp Cô Hạnh"; read from the API once. */
    private static JsonNode restaurant;
    private static String token;
    private static Instant tokenUntil = Instant.MIN;

    static Driver named(String name) {
        return new Driver(UUID.randomUUID().toString(), name);
    }

    static synchronized JsonNode restaurant() {
        if (restaurant == null) {
            restaurant = get(null, menu(Saga.RESTAURANT)).json().get("restaurant").get("location");
        }
        return restaurant;
    }

    /** A point this many km north of the restaurant. */
    static Map<String, Object> away(double km) {
        return Map.of("lat", restaurant().get("lat").asDouble() + km / 111.2, "lng", restaurant().get("lng").asDouble());
    }

    static synchronized String simulatorToken() {
        if (Instant.now().isAfter(tokenUntil)) {
            try {
                var reply = HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                                URI.create(KEYCLOAK + "/realms/" + REALM + "/protocol/openid-connect/token"))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(
                                "grant_type=client_credentials&client_id=driver-simulator&client_secret=driver-simulator"))
                        .build(), HttpResponse.BodyHandlers.ofString());
                token = JSON.readTree(reply.body()).get("access_token").asText();
            } catch (Exception e) {
                throw new AssertionError(e);
            }
            tokenUntil = Instant.now().plusSeconds(200);
        }
        return token;
    }

    Reply send(String method, String path, Object body) {
        return callWithToken(simulatorToken(), method, "/api/driver" + path, body, Map.of("X-Driver-Id", id));
    }

    Driver online(double km) {
        Reply reply = send("PUT", "/online", Map.of("name", name));
        assertThat(reply.status()).as(reply.toString()).isEqualTo(200);
        report(away(km));
        return this;
    }

    JsonNode at(double km) {
        report(away(km));
        Reply reply = send("GET", "", null);
        assertThat(reply.status()).as(reply.toString()).isEqualTo(200);
        return reply.json();
    }

    /** The position, which is also the sign of life. */
    void report(Object point) {
        Reply reply = position(GATEWAY, point);
        assertThat(reply.status()).as(reply.toString()).isEqualTo(204);
    }

    /** @param copy the gateway, or one certain copy of tracking-service */
    Reply position(String copy, Object point) {
        return callAt(copy, simulatorToken(), "PUT", "/api/tracking/position", point, Map.of("X-Driver-Id", id));
    }

    int offline() {
        return send("POST", "/offline", null).status();
    }

    int job(String order, String step) {
        return send("POST", "/job/" + order + "/" + step, null).status();
    }

    /** How an admin sees all drivers: ID to [status, order]. */
    static Map<String, JsonNode> all() {
        Reply reply = Saga.as(User.ADMIN, "GET", "/api/drivers", null);
        assertThat(reply.status()).as(reply.toString()).isEqualTo(200);
        var drivers = new HashMap<String, JsonNode>();
        reply.json().forEach(d -> drivers.put(d.get("id").asText(), d));
        return drivers;
    }

    String status() {
        return all().get(id).get("status").asText();
    }

    boolean hasOffer(String order) {
        JsonNode me = all().get(id);
        return me.get("status").asText().equals("OFFERED") && me.get("orderId").asText().equals(order);
    }

    void awaitOffer(String order) {
        Saga.until(Duration.ofSeconds(15), () -> name + " got no offer for " + order + ": " + all().get(id) + ", " + Saga.read(order),
                () -> hasOffer(order) ? true : null);
    }

    void awaitStatus(String status) {
        Saga.until(Duration.ofSeconds(20), () -> name + " should be " + status + " but is " + all().get(id),
                () -> status().equals(status) ? true : null);
    }

    /** A driver has a job exactly when the job's order needs them. */
    static void checkNobodyIsStuck() {
        Saga.until(Duration.ofSeconds(30), () -> "someone is stuck", () -> {
            for (JsonNode driver : all().values()) {
                boolean needed = !driver.get("orderId").isNull()
                        && java.util.List.of("CHARGING", "CONFIRMED").contains(Saga.status(driver.get("orderId").asText()));
                assertThat(driver.get("status").asText().equals("BUSY")).as("busy: " + driver).isEqualTo(needed);
                assertThat(driver.get("status").asText()).as(driver.toString()).isNotEqualTo("OFFERED");
            }
            return true;
        });
    }
}
