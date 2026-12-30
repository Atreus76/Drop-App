package app.drop.order;

import app.drop.order.DropProperties.Stuck;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.data.domain.Limit;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;

/**
 * Finds orders that wait longer than their step allows, and says why. Which orders are stuck comes from our own
 * database alone, so the list also works when everything else is down. Only the reason needs others.
 */
@Service
class StuckOrders {

    private static final int MAX = 100;
    /** Asking for each one takes time, and an admin starts at the top. */
    private static final int MAX_PAYMENT_QUESTIONS = 20;

    enum Reason {
        /** Our message has not reached Kafka yet. */
        MESSAGE_NOT_SENT,
        /** The service that has to answer is down. Its message waits in Kafka. */
        SERVICE_DOWN,
        /** payment-service keeps asking the card provider. */
        PROVIDER_NO_ANSWER,
        /** The service is up and has not answered. Its message may be among the dead letters. */
        NO_REPLY,
        DEADLINE_MISSED,
        NOT_COLLECTED,
        NOT_DELIVERED
    }

    record Why(Reason code, String text) {
    }

    /** @param canResend whether sending the command again can help */
    record StuckOrder(UUID orderId, long number, String restaurantName, OrderStatus status, Order.UndoStep undoing,
                      Instant waitingSince, PaymentState paymentState, Why why, boolean canResend) {
    }

    private record Payment(int tries) {
    }

    private final OrderRepository orders;
    private final JdbcClient db;
    private final Stuck settings;
    private final RestClient http;

    StuckOrders(OrderRepository orders, JdbcClient db, DropProperties properties, RestClient.Builder builder, MeterRegistry metrics) {
        this.orders = orders;
        this.db = db;
        this.settings = properties.stuck();
        var timeout = Duration.ofMillis(800);
        this.http = builder.requestFactory(ClientHttpRequestFactoryBuilder.detect()
                .build(HttpClientSettings.defaults().withTimeouts(timeout, timeout))).build();
        Gauge.builder("orders.stuck", this, s -> s.find().size()).description("At most " + MAX).register(metrics);
    }

    /** @param token of the admin, to ask payment-service in their name */
    List<StuckOrder> list(String token) {
        var up = new HashMap<String, Boolean>(); // each service is asked once at most, and only if someone waits for it
        var questions = new int[1];
        return find().stream().map(o -> new StuckOrder(o.id(), o.number(), o.restaurantName(), o.status(), o.undoing(),
                o.stepSince(), o.paymentState(), why(o, up, questions, token), canResend(o))).toList();
    }

    private List<Order> find() {
        var now = Instant.now();
        return orders.findStuck(now.minus(settings.after()), now.minus(settings.afterWork()), Limit.of(MAX));
    }

    private Why why(Order o, HashMap<String, Boolean> up, int[] questions, String token) {
        if (o.deadline() != null && o.deadline().isBefore(Instant.now().minus(settings.after()))) {
            return new Why(Reason.DEADLINE_MISSED, "Its time ran out, but order-service did not cancel it");
        }
        if (o.status() == OrderStatus.CONFIRMED && o.cookingSince() != null) {
            return o.pickedUpAt() == null
                    ? new Why(Reason.NOT_COLLECTED, "The kitchen is cooking, or the driver has not collected the food")
                    : new Why(Reason.NOT_DELIVERED, "The driver has the food and has not delivered it");
        }
        if (db.sql("SELECT count(*) FROM outbox WHERE order_id = ?").param(o.id()).query(Long.class).single() > 0) {
            return new Why(Reason.MESSAGE_NOT_SENT, "Our message is still waiting for Kafka");
        }
        var needs = switch (o.status()) {
            case CONFIRMED -> "restaurant-service";
            case CANCELLING -> switch (o.undoing()) {
                case DRIVER -> "delivery-service";
                case TICKET -> "restaurant-service";
                case HOLD -> "payment-service";
            };
            default -> "payment-service";
        };
        if (!up.computeIfAbsent(needs, this::isUp)) {
            return new Why(Reason.SERVICE_DOWN, needs + " is down. It gets the message when it is back");
        }
        if (needs.equals("payment-service") && questions[0]++ < MAX_PAYMENT_QUESTIONS) {
            var tries = triesOfPayment(o.id(), token);
            if (tries > 1) {
                return new Why(Reason.PROVIDER_NO_ANSWER, "The card provider gave no clear answer in " + tries + " tries. We keep asking");
            }
        }
        return new Why(Reason.NO_REPLY, needs + " is up but has not answered");
    }

    private static boolean canResend(Order o) {
        return switch (o.status()) {
            case CHARGING, CANCELLING -> true;
            case CONFIRMED -> o.cookingSince() == null;
            default -> false;
        };
    }

    private boolean isUp(String service) {
        try {
            http.get().uri(address(service) + "/actuator/health/readiness").retrieve().toBodilessEntity();
            return true;
        } catch (RestClientException e) {
            return false;
        }
    }

    private int triesOfPayment(UUID orderId, String token) {
        try {
            var payment = http.get().uri(address("payment-service") + "/api/payments/{id}", orderId)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token).retrieve().body(Payment.class);
            return payment == null ? 0 : payment.tries();
        } catch (RestClientException e) {
            return 0; // unknown to it, or it went down just now
        }
    }

    private String address(String service) {
        return switch (service) {
            case "payment-service" -> settings.services().payment();
            case "restaurant-service" -> settings.services().restaurant();
            default -> settings.services().delivery();
        };
    }
}
