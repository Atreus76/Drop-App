package dropapp.e2e;

import static dropapp.e2e.Api.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class Phase1OrderTest {
    static final long DELIVERY = 15_000;
    static String mine;
    static String theirs;
    String phoName;
    String pho;
    String nem;

    @BeforeEach
    void menu() {
        if (mine == null) {
            mine = Menu.restaurantOf(User.OWNER);
            theirs = Menu.restaurantOf(User.OTHER_OWNER);
        }
        phoName = Menu.unique("Phở bò tái");
        pho = Menu.add(User.OWNER, mine, phoName, 65_000);
        nem = Menu.add(User.OWNER, mine, Menu.unique("Nem rán"), 45_000);
    }

    @Test
    @DisplayName("P1-20 the order adds up")
    void totals() {
        JsonNode order = read(place(order(mine, List.of(line(pho, 2), line(nem, 1)))));
        assertThat(order.get("foodTotal").asLong()).isEqualTo(175_000);
        assertThat(order.get("deliveryFee").asLong()).isEqualTo(DELIVERY);
        assertThat(order.get("total").asLong()).isEqualTo(190_000);
        assertThat(order.get("restaurantName").asText()).isNotBlank();
        assertThat(order.get("deliveryAddress").asText()).isEqualTo("24 Hàng Bài, Hà Nội");
        assertThat(order.get("items")).hasSize(2);
        assertThat(order.get("driverNote").asText()).isEqualTo("Blue gate, second floor");
        assertThat(order.get("status").asText()).isEqualTo("PENDING_PAYMENT");
    }

    @Test
    @DisplayName("P1-21, P1-22, P1-24 a new price or name does not alter an old order")
    void menuChangeDoesNotAlterOldOrder() {
        String id = place(order(mine, List.of(line(pho, 2))));
        JsonNode before = read(id);

        Menu.change(User.OWNER, mine, pho, Map.of("price", 99_000, "name", Menu.unique("Renamed")));

        assertThat(read(id)).isEqualTo(before);
        assertThat(before.get("items").get(0).get("name").asText()).isEqualTo(phoName);
        assertThat(before.get("items").get(0).get("unitPrice").asLong()).isEqualTo(65_000);
        assertThat(read(place(order(mine, List.of(line(pho, 2))))).get("total").asLong())
                .as("a new order uses the new price").isEqualTo(2 * 99_000 + DELIVERY);
    }

    @Test
    @DisplayName("P1-23 deleting a dish does not alter an old order")
    void deletedDishStaysInOldOrder() {
        String id = place(order(mine, List.of(line(pho, 1))));
        JsonNode before = read(id);
        Menu.delete(User.OWNER, mine, pho);
        assertThat(read(id)).isEqualTo(before);
    }

    @Test
    @DisplayName("P1-25 a price sent by the customer is never used")
    void clientPriceIsIgnored() {
        var line = new HashMap<>(line(pho, 1));
        line.putAll(Map.of("price", 1, "unitPrice", 1));
        var body = new HashMap<>(order(mine, List.of(line)));
        body.putAll(Map.of("total", 1, "foodTotal", 1, "deliveryFee", 0));
        Reply reply = call(User.CUSTOMER, "POST", ORDERS, body);
        if (reply.status() != 400) {
            assertThat(reply.status()).as(reply.toString()).isEqualTo(201);
            assertThat(read(reply.json().get("id").asText()).get("total").asLong()).isEqualTo(65_000 + DELIVERY);
        }
    }

    @Test
    @DisplayName("P1-36 the customer is told when the price changed after they saw it")
    void expectedTotal() {
        var body = new HashMap<>(order(mine, List.of(line(pho, 1))));
        body.put("expectedTotal", 65_000 + DELIVERY);
        place(body);
        Menu.change(User.OWNER, mine, pho, Map.of("price", 70_000));
        refused(body, 409);
    }

    @Test
    @DisplayName("P1-26 a customer cannot see another customer's order")
    void orderIsPrivate() {
        String id = place(order(mine, List.of(line(pho, 1))));
        assertThat(get(User.OTHER_CUSTOMER, ORDERS + "/" + id).status()).isIn(403, 404);
        assertThat(get(null, ORDERS + "/" + id).status()).isEqualTo(401);
        assertThat(ids(User.OTHER_CUSTOMER)).doesNotContain(id);
        assertThat(ids(User.CUSTOMER)).contains(id);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "1.5", "2147483647", "9999999999", "null"})
    @DisplayName("P1-27, P1-35 an impossible quantity is refused")
    void badQuantity(String quantity) throws Exception {
        var line = new HashMap<String, Object>();
        line.put("menuItemId", pho);
        line.put("quantity", JSON.readTree(quantity));
        refused(order(mine, List.of(line)), 400);
    }

    @Test
    @DisplayName("P1-27 an empty order is refused")
    void emptyOrder() {
        refused(order(mine, List.of()), 400);
    }

    @Test
    @DisplayName("P1-04, P1-28, P1-29 only dishes on sale at this restaurant can be ordered")
    void unavailableDishes() {
        String foreign = Menu.add(User.OTHER_OWNER, theirs, Menu.unique("Foreign"), 1000);
        refused(order(mine, List.of(line(pho, 1), line(foreign, 1))), 422);
        refused(order(mine, List.of(line(UUID.randomUUID().toString(), 1))), 422);
        refused(order(UUID.randomUUID().toString(), List.of(line(pho, 1))), 422);
        Menu.change(User.OWNER, mine, pho, Map.of("available", false));
        refused(order(mine, List.of(line(pho, 1), line(nem, 1))), 409);
    }

    @Test
    @DisplayName("P1-30 an order needs an address")
    void noAddress() {
        var body = new HashMap<>(order(mine, List.of(line(pho, 1))));
        body.put("deliveryAddress", " ");
        refused(body, 400);
        body.put("deliveryAddress", "a\u0000b");
        refused(body, 400);
        body.remove("deliveryAddress");
        refused(body, 400);
    }

    @ParameterizedTest
    @CsvSource({"OWNER,403", "DRIVER,403", ",401"})
    @DisplayName("P1-31 only a customer places an order")
    void onlyCustomersOrder(User user, int expected) {
        assertThat(call(user, "POST", ORDERS, order(mine, List.of(line(pho, 1)))).status()).isEqualTo(expected);
    }

    @Test
    @DisplayName("P1-39 sending an order again with the same key does not order twice")
    void repeatedOrder() throws Exception {
        var body = order(mine, List.of(line(pho, 1)));
        var key = Map.of("Idempotency-Key", UUID.randomUUID().toString());
        String token = token(User.CUSTOMER);
        List<String> before = ids(User.CUSTOMER);
        try (var threads = Executors.newFixedThreadPool(8)) {
            var replies = threads.invokeAll(Collections.nCopies(8,
                    (Callable<Reply>) () -> callWithToken(token, "POST", ORDERS, body, key)));
            var orders = new HashSet<JsonNode>();
            for (var reply : replies) {
                assertThat(reply.get().status()).as(reply.get().toString()).isEqualTo(201);
                orders.add(reply.get().json());
            }
            assertThat(orders).as("everyone gets the same order").hasSize(1);
            String id = orders.iterator().next().get("id").asText();
            assertThat(ids(User.CUSTOMER)).contains(id).filteredOn(o -> !before.contains(o)).containsExactly(id);
            // Another customer with the same key has nothing to do with it.
            Reply other = callWithToken(token(User.OTHER_CUSTOMER), "POST", ORDERS, body, key);
            assertThat(other.status()).isEqualTo(201);
            assertThat(other.json().get("id").asText()).isNotEqualTo(id);
        }
    }

    @Test
    @DisplayName("P1-40 the same key with a different order is refused, not answered with the old order")
    void reusedKey() {
        String token = token(User.CUSTOMER);
        var key = Map.of("Idempotency-Key", UUID.randomUUID().toString());
        var body = new HashMap<>(order(mine, List.of(line(pho, 1))));
        assertThat(callWithToken(token, "POST", ORDERS, body, key).status()).isEqualTo(201);
        body.put("deliveryAddress", "1 Tràng Tiền, Hà Nội");
        Reply reply = callWithToken(token, "POST", ORDERS, body, key);
        assertThat(reply.status()).as(reply.toString()).isIn(409, 422);
    }

    @Test
    @DisplayName("P1-32 an unknown order id is a clean error")
    void unknownOrder() {
        assertThat(get(User.CUSTOMER, ORDERS + "/" + UUID.randomUUID()).status()).isEqualTo(404);
        assertThat(get(User.CUSTOMER, ORDERS + "/not-an-id").status()).isIn(400, 404);
    }

    static String place(Object body) {
        Reply reply = call(User.CUSTOMER, "POST", ORDERS, body);
        assertThat(reply.status()).as(reply.toString()).isEqualTo(201);
        return reply.json().get("id").asText();
    }

    static JsonNode read(String id) {
        Reply reply = get(User.CUSTOMER, ORDERS + "/" + id);
        assertThat(reply.status()).as(reply.toString()).isEqualTo(200);
        return reply.json();
    }

    static List<String> ids(User user) {
        Reply reply = get(user, ORDERS);
        assertThat(reply.status()).as(reply.toString()).isEqualTo(200);
        return reply.json().findValuesAsText("id");
    }

    /** Refused with one of these codes, and nothing was saved. */
    static void refused(Object body, Integer... codes) {
        List<String> before = ids(User.CUSTOMER);
        Reply reply = call(User.CUSTOMER, "POST", ORDERS, body);
        assertThat(reply.status()).as(reply.toString()).isIn((Object[]) codes);
        assertThat(ids(User.CUSTOMER)).isEqualTo(before);
    }
}
