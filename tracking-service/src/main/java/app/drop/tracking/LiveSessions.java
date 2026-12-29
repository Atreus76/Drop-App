package app.drop.tracking;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** The customers who are connected to this copy of the service, by order. */
@Component
class LiveSessions {

    private static final Logger log = LoggerFactory.getLogger(LiveSessions.class);

    private final Map<UUID, Set<WebSocketSession>> byOrder = new ConcurrentHashMap<>();
    private final JsonMapper json;

    LiveSessions(JsonMapper json) {
        this.json = json;
    }

    void add(UUID orderId, WebSocketSession session) {
        byOrder.compute(orderId, (id, sessions) -> {
            var all = sessions == null ? ConcurrentHashMap.<WebSocketSession>newKeySet() : sessions;
            all.add(session);
            return all;
        });
    }

    void remove(UUID orderId, String sessionId) {
        byOrder.computeIfPresent(orderId, (id, sessions) -> {
            sessions.removeIf(s -> s.getId().equals(sessionId));
            return sessions.isEmpty() ? null : sessions;
        });
    }

    void receive(LiveUpdate update) {
        var sessions = byOrder.get(update.orderId());
        if (sessions == null) {
            return;
        }
        for (var session : sessions) {
            if (update.position() == null) {
                close(session, CloseStatus.NORMAL);
            } else {
                send(session, update.position());
            }
        }
    }

    /** Only what is newer than the last one: the position at the start can also arrive as a live one, or after it. */
    void send(WebSocketSession session, Position position) {
        var newest = (Instant) session.getAttributes().merge("newest", position.at(),
                (last, now) -> ((Instant) now).isAfter((Instant) last) ? now : last);
        if (newest != position.at()) {
            return;
        }
        try {
            session.sendMessage(new TextMessage(json.writeValueAsString(position)));
        } catch (IOException | RuntimeException e) {
            log.debug("A customer is gone", e);
            close(session, CloseStatus.SESSION_NOT_RELIABLE);
        }
    }

    static void close(WebSocketSession session, CloseStatus status) {
        try {
            session.close(status);
        } catch (IOException | RuntimeException e) {
            log.debug("Could not say goodbye", e); // the connection is gone already
        }
    }
}
