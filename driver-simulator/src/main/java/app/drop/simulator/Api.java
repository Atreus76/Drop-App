package app.drop.simulator;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** The driver API, called as the simulator: one login that may play any driver. */
class Api {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(TIMEOUT).build();
    private final JsonMapper json = JsonMapper.shared();
    private final String gateway;
    private final String tokenUrl;
    private final String secret;
    private String token;
    private Instant tokenEnds = Instant.MIN;

    Api(String gateway, String tokenUrl, String secret) {
        this.gateway = gateway;
        this.tokenUrl = tokenUrl;
        this.secret = secret;
    }

    record Reply(int status, JsonNode body) {
    }

    Reply call(UUID driver, String method, String path, Object body) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create(gateway + "/api/driver" + path)).timeout(TIMEOUT)
                .header("Authorization", "Bearer " + token())
                .header("X-Driver-Id", driver.toString())
                .header("Content-Type", "application/json")
                .method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofString(json.writeValueAsString(body)))
                .build();
        var reply = http.send(request, BodyHandlers.ofString());
        return new Reply(reply.statusCode(), json.readTree(reply.body().isEmpty() ? "null" : reply.body()));
    }

    private synchronized String token() throws IOException, InterruptedException {
        if (Instant.now().isBefore(tokenEnds)) {
            return token;
        }
        var form = "grant_type=client_credentials&client_id=driver-simulator&client_secret="
                + URLEncoder.encode(secret, StandardCharsets.UTF_8);
        var reply = http.send(HttpRequest.newBuilder(URI.create(tokenUrl)).timeout(TIMEOUT)
                .header("Content-Type", "application/x-www-form-urlencoded").POST(BodyPublishers.ofString(form)).build(),
                BodyHandlers.ofString());
        if (reply.statusCode() != 200) {
            throw new IOException("Login failed with " + reply.statusCode());
        }
        var body = json.readTree(reply.body());
        token = body.get("access_token").asString();
        tokenEnds = Instant.now().plusSeconds(body.get("expires_in").asInt() - 30);
        return token;
    }
}
