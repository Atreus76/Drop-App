package dropapp.e2e;

import static dropapp.e2e.Api.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** Steps of an order, and the one rule that every order must obey in the end. */
final class Saga {
    static final String RESTAURANT = "11111111-1111-1111-1111-111111111111";
    static final String TICKETS = RESTAURANTS + "/" + RESTAURANT + "/tickets";
    static final String GOOD_CARD = "pm_card_visa";
    static final String BAD_CARD = "pm_card_chargeDeclined";
    static final long PRICE = 65_000;
    static final long TOTAL = PRICE + 15_000;

    private static String dish;
    /** Asking Keycloak for a token each time would slow down the waiting loops. Tokens live 15 minutes. */
    private static final Map<User, String> tokens = new ConcurrentHashMap<>();
    private static Instant tokensUntil = Instant.MIN;

    static synchronized Reply as(User user, String method, String path, Object body) {
        if (Instant.now().isAfter(tokensUntil)) {
            tokens.clear();
            tokensUntil = Instant.now().plusSeconds(600);
        }
        return callWithToken(tokens.computeIfAbsent(user, Api::token), method, path, body);
    }

    static String place() {
        synchronized (Saga.class) {
            if (dish == null) {
                dish = Menu.add(User.OWNER, RESTAURANT, Menu.unique("Saga"), PRICE);
            }
        }
        Reply reply = as(User.CUSTOMER, "POST", ORDERS, order(RESTAURANT, List.of(line(dish, 1))));
        assertThat(reply.status()).as(reply.toString()).isEqualTo(201);
        return reply.json().get("id").asText();
    }

    static Reply pay(String order, String card) {
        return as(User.CUSTOMER, "POST", ORDERS + "/" + order + "/payment", Map.of("paymentMethod", card));
    }

    static Reply cancel(String order) {
        return as(User.CUSTOMER, "POST", ORDERS + "/" + order + "/cancel", null);
    }

    static String placeAndPay(String card) {
        String order = place();
        assertThat(pay(order, card).status()).isEqualTo(202);
        return order;
    }

    static Reply answer(String order, String what) {
        return as(User.OWNER, "POST", TICKETS + "/" + order + "/" + what, null);
    }

    /** Paid and accepted: from here on the platform has to finish by itself, if a {@link Fleet} is on the road. */
    static String accepted(String card) {
        String order = placeAndPay(card);
        await(order, "WAITING_RESTAURANT");
        awaitTicket(order, "NEW");
        assertThat(answer(order, "accept").status()).isEqualTo(204);
        return order;
    }

    static JsonNode read(String order) {
        Reply reply = as(User.CUSTOMER, "GET", ORDERS + "/" + order, null);
        assertThat(reply.status()).as(reply.toString()).isEqualTo(200);
        return reply.json();
    }

    static String status(String order) {
        return read(order).get("status").asText();
    }

    static JsonNode await(String order, String... statuses) {
        return await(Duration.ofSeconds(60), order, statuses);
    }

    static JsonNode await(Duration limit, String order, String... statuses) {
        return until(limit, () -> "order " + order + " should be " + Arrays.toString(statuses) + " but is " + read(order), () -> {
            JsonNode now = read(order);
            return Arrays.asList(statuses).contains(now.get("status").asText()) ? now : null;
        });
    }

    /** The ticket's status as the owner sees it, or GONE when it is not on the board. */
    static String ticket(String order) {
        Reply reply = as(User.OWNER, "GET", TICKETS, null);
        assertThat(reply.status()).as(reply.toString()).isEqualTo(200);
        for (JsonNode ticket : reply.json()) {
            if (ticket.get("orderId").asText().equals(order)) {
                return ticket.get("status").asText();
            }
        }
        return "GONE";
    }

    static void awaitTicket(String order, String status) {
        until(Duration.ofSeconds(60), () -> "ticket " + order + " should be " + status + " but is " + ticket(order),
                () -> ticket(order).equals(status) ? true : null);
    }

    /** What the simulated card provider really did, such as [HOLD, CHARGE]. */
    static List<String> money(String order) {
        Reply reply = as(User.ADMIN, "GET", "/api/payments/" + order, null);
        if (reply.status() == 404) {
            return List.of();
        }
        assertThat(reply.status()).as(reply.toString()).isEqualTo(200);
        reply.json().get("simulatedOperations").forEach(o -> assertThat(o.get("amount").asLong()).isEqualTo(TOTAL));
        return reply.json().get("simulatedOperations").findValuesAsText("kind");
    }

    /** Charged exactly once if and only if confirmed; and no hold is left open on a cancelled order. */
    static void checkMoney(Collection<String> orders) {
        for (String order : orders) {
            var expected = switch (await(order, "CONFIRMED", "DELIVERED", "CANCELLED").get("status").asText()) {
                case "CONFIRMED", "DELIVERED" -> List.of("HOLD", "CHARGE");
                default -> money(order).contains("HOLD") ? List.of("HOLD", "RELEASE") : List.<String>of();
            };
            assertThat(money(order)).as("money of " + read(order)).filteredOn(kind -> !kind.equals("DECLINE")).isEqualTo(expected);
        }
    }

    static <T> T until(Duration limit, Supplier<String> problem, Supplier<T> look) {
        Instant end = Instant.now().plus(limit);
        while (true) {
            T found = null;
            AssertionError failed = null;
            try {
                found = look.get();
            } catch (AssertionError e) { // a service may be starting
                failed = e;
            }
            if (found != null) {
                return found;
            }
            if (Instant.now().isAfter(end)) {
                throw failed != null ? failed : new AssertionError(problem.get());
            }
            pause(200);
        }
    }

    static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private Saga() {}
}
