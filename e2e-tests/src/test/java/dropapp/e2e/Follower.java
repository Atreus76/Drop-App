package dropapp.e2e;

import static dropapp.e2e.Api.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/** A customer's page that follows a driver on a WebSocket. */
final class Follower implements AutoCloseable, WebSocket.Listener {
    static final String COPY_1 = "http://localhost:8091";
    static final String COPY_2 = "http://localhost:8092";

    final List<JsonNode> seen = new CopyOnWriteArrayList<>();
    volatile Integer closed;
    WebSocket socket;
    private final StringBuilder text = new StringBuilder();

    /** Connects without logging in. */
    static Follower connect(String host, String order) {
        try {
            var follower = new Follower();
            follower.socket = HttpClient.newHttpClient().newWebSocketBuilder().connectTimeout(Duration.ofSeconds(5))
                    .buildAsync(URI.create(host.replaceFirst("http", "ws") + "/api/tracking/orders/" + order + "/live"), follower)
                    .get(10, TimeUnit.SECONDS);
            return follower;
        } catch (Exception e) {
            throw new AssertionError("cannot connect to " + host + ": " + e, e);
        }
    }

    static Follower follow(String host, String order, String token) {
        return connect(host, order).send("{\"token\":\"" + token + "\"}");
    }

    /** As the page does: connects again until a position arrives. */
    static Follower eventually(String host, String order, String token) {
        return Saga.until(Duration.ofSeconds(30), () -> "nothing to see of " + order, () -> {
            var follower = follow(host, order, token);
            for (int i = 0; i < 10 && follower.closed == null; i++) {
                if (!follower.seen.isEmpty()) {
                    return follower;
                }
                Saga.pause(200);
            }
            follower.close();
            return null;
        });
    }

    Follower send(String message) {
        try {
            socket.sendText(message, true).get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            // the server may have hung up in the middle of it
        }
        return this;
    }

    boolean saw(double lat) {
        return seen.stream().anyMatch(p -> Math.abs(p.get("lat").asDouble() - lat) < 0.00002); // Redis rounds a little
    }

    void awaitSight(double lat) {
        Saga.until(Duration.ofSeconds(5), () -> "never saw " + lat + ", only " + seen + ", closed " + closed, () -> saw(lat) ? true : null);
    }

    int awaitClose(int seconds) {
        return Saga.until(Duration.ofSeconds(seconds), () -> "still open, saw " + seen, () -> closed);
    }

    @Override
    public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
        text.append(data);
        if (last) {
            try {
                seen.add(JSON.readTree(text.toString()));
            } catch (Exception e) {
                throw new AssertionError(e);
            }
            text.setLength(0);
        }
        socket.request(1);
        return null;
    }

    @Override
    public CompletionStage<?> onClose(WebSocket socket, int code, String reason) {
        closed = code;
        return null;
    }

    @Override
    public void onError(WebSocket socket, Throwable error) {
        closed = 1006;
    }

    @Override
    public void close() {
        socket.abort();
    }
}
