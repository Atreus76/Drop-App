package app.drop.tracking;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.adapter.standard.StandardWebSocketSession;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.util.UriTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ScheduledFuture;

/**
 * The WebSocket on which a customer follows a driver. The first message must be {@code {"token": "..."}}, because a
 * browser cannot send a header with a WebSocket, and a token in the address would end up in log files.
 */
@Component
class LiveHandler extends TextWebSocketHandler {

    static final CloseStatus NOT_LOGGED_IN = new CloseStatus(4401, "No valid token");
    static final CloseStatus NOTHING_TO_FOLLOW = new CloseStatus(4404, "Not your order, or not on its way");

    private static final Logger log = LoggerFactory.getLogger(LiveHandler.class);
    private static final UriTemplate ADDRESS = new UriTemplate("/api/tracking/orders/{orderId}/live");
    private static final Duration TIME_TO_LOG_IN = Duration.ofSeconds(5);
    private static final int SEND_MILLIS = 2_000;
    private static final String TIMER = "timer";

    private record Login(String token) {
    }

    private final Deliveries deliveries;
    private final Positions positions;
    private final LiveSessions sessions;
    private final JwtDecoder tokens;
    private final TaskScheduler scheduler;
    private final JsonMapper json;

    LiveHandler(Deliveries deliveries, Positions positions, LiveSessions sessions, JwtDecoder tokens,
                TaskScheduler scheduler, JsonMapper json) {
        this.deliveries = deliveries;
        this.positions = positions;
        this.sessions = sessions;
        this.tokens = tokens;
        this.scheduler = scheduler;
        this.json = json;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        if (session instanceof StandardWebSocketSession standard) {
            // Tomcat would wait 20 seconds for a customer whose phone is out of reach, and the others with it.
            standard.getNativeSession().getUserProperties()
                    .put("org.apache.tomcat.websocket.BLOCKING_SEND_TIMEOUT", (long) SEND_MILLIS);
        }
        closeAt(session, Instant.now().plus(TIME_TO_LOG_IN));
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        if (session.getAttributes().containsKey("loggedIn")) {
            return; // nothing else is expected from the customer
        }
        try {
            var token = tokens.decode(json.readValue(message.getPayload(), Login.class).token());
            session.getAttributes().put("loggedIn", true);
            closeAt(session, token.getExpiresAt());
            follow(session, UUID.fromString(ADDRESS.match(session.getUri().getPath()).get("orderId")), token);
        } catch (JwtException | JacksonException | NullPointerException e) {
            LiveSessions.close(session, NOT_LOGGED_IN);
        } catch (IllegalArgumentException e) {
            LiveSessions.close(session, NOTHING_TO_FOLLOW); // the order ID is not an ID
        } catch (DataAccessException e) {
            log.warn("Redis did not answer: {}", e.toString());
            LiveSessions.close(session, CloseStatus.SERVICE_RESTARTED); // the page tries again
        }
    }

    private void follow(WebSocketSession session, UUID orderId, Jwt token) {
        var delivery = deliveries.find(orderId).filter(d -> d.customerId().toString().equals(token.getSubject()));
        if (delivery.isEmpty()) {
            LiveSessions.close(session, NOTHING_TO_FOLLOW);
            return;
        }
        var safe = new ConcurrentWebSocketSessionDecorator(session, SEND_MILLIS, 16 * 1024);
        session.getAttributes().put("orderId", orderId);
        sessions.add(orderId, safe);
        // The delivery may have ended just before we were on the list, and then nobody would tell us.
        if (deliveries.find(orderId).isEmpty()) {
            LiveSessions.close(session, CloseStatus.NORMAL);
            return;
        }
        positions.latest(delivery.get().driverId()).ifPresent(p -> sessions.send(safe, p));
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        if (session.getAttributes().get(TIMER) instanceof ScheduledFuture<?> timer) {
            timer.cancel(false);
        }
        if (session.getAttributes().get("orderId") instanceof UUID orderId) {
            sessions.remove(orderId, session.getId());
        }
    }

    /** Replaces the timer before it: first for the login, then for the end of the token. */
    private void closeAt(WebSocketSession session, Instant time) {
        var timer = scheduler.schedule(() -> LiveSessions.close(session, NOT_LOGGED_IN), time);
        if (session.getAttributes().put(TIMER, timer) instanceof ScheduledFuture<?> before) {
            before.cancel(false);
        }
    }

    @Configuration
    @EnableWebSocket
    static class Address implements WebSocketConfigurer {

        private final LiveHandler handler;

        Address(LiveHandler handler) {
            this.handler = handler;
        }

        @Override
        public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
            // The gateway checks the origin; here every request comes from the gateway, under another host name. And a
            // foreign page has nothing to win: the login is a token in a message, not a cookie.
            registry.addHandler(handler, "/api/tracking/orders/*/live").setAllowedOriginPatterns("*");
        }
    }
}
