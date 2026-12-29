package dropapp.e2e;

import static dropapp.e2e.Api.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Menu steps shared by the menu and order tests. Each test adds its own dishes, so tests do not disturb each other. */
final class Menu {
    static {
        // Leave the demo menu as it was. A dish that a test removed itself answers 404 here, which is fine.
        Runtime.getRuntime().addShutdownHook(new Thread(() -> Menu.added.forEach((path, owner) -> call(owner, "DELETE", path, null))));
    }

    private static final Map<String, User> added = new ConcurrentHashMap<>();

    /** The restaurant an owner may edit: found by trying, so the tests need no fixed ids. */
    static String restaurantOf(User owner) {
        for (JsonNode restaurant : get(User.CUSTOMER, RESTAURANTS).json()) {
            String id = restaurant.get("id").asText();
            Reply reply = call(owner, "POST", items(id), dish(unique("probe"), 1000));
            if (reply.status() == 201) {
                delete(owner, id, reply.json().get("id").asText());
                return id;
            }
        }
        throw new AssertionError(owner + " cannot add a dish to any restaurant");
    }

    static String add(User owner, String restaurant, String name, long price) {
        Reply reply = call(owner, "POST", items(restaurant), dish(name, price));
        assertThat(reply.status()).as(reply.toString()).isEqualTo(201);
        String id = reply.json().get("id").asText();
        added.put(item(restaurant, id), owner);
        return id;
    }

    static void change(User owner, String restaurant, String item, Object change) {
        Reply reply = call(owner, "PATCH", item(restaurant, item), change);
        assertThat(reply.status()).as(reply.toString()).isBetween(200, 204);
    }

    static void delete(User owner, String restaurant, String item) {
        Reply reply = call(owner, "DELETE", item(restaurant, item), null);
        assertThat(reply.status()).as(reply.toString()).isBetween(200, 204);
    }

    /** The whole menu, as a customer sees it. */
    static JsonNode read(String restaurant) {
        Reply reply = get(User.CUSTOMER, menu(restaurant));
        assertThat(reply.status()).as(reply.toString()).isEqualTo(200);
        JsonNode json = reply.json();
        return json.isArray() ? json : json.get("items");
    }

    static JsonNode find(String restaurant, String item) {
        for (JsonNode dish : read(restaurant)) {
            if (dish.get("id").asText().equals(item)) {
                return dish;
            }
        }
        return null;
    }

    static String unique(String name) {
        return name + " " + UUID.randomUUID().toString().substring(0, 8);
    }

    private Menu() {}
}
