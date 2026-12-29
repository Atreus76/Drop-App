package dropapp.e2e;

import static dropapp.e2e.Api.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class Phase1MenuTest {
    static String mine;
    static String theirs;

    @BeforeAll
    static void findRestaurants() {
        mine = Menu.restaurantOf(User.OWNER);
        theirs = Menu.restaurantOf(User.OTHER_OWNER);
        assertThat(mine).isNotEqualTo(theirs);
    }

    @Test
    @DisplayName("P1-01, P1-02, P1-08 a new dish appears on the menu exactly as sent")
    void addedDishIsVisible() {
        String name = Menu.unique("Phở bò tái");
        String id = Menu.add(User.OWNER, mine, name, 65_000);
        JsonNode dish = Menu.find(mine, id);
        assertThat(dish).isNotNull();
        assertThat(dish.get("name").asText()).isEqualTo(name);
        assertThat(dish.get("description").asText()).isEqualTo("Made by a test");
        assertThat(dish.get("price").decimalValue()).isEqualByComparingTo("65000");
        assertThat(dish.get("available").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("P1-01 menus are public")
    void menuNeedsNoLogin() {
        assertThat(get(null, RESTAURANTS).status()).isEqualTo(200);
        assertThat(get(null, menu(mine)).status()).isEqualTo(200);
        assertThat(get(null, menu(java.util.UUID.randomUUID().toString())).status()).isEqualTo(404);
    }

    @Test
    @DisplayName("P1-03 a changed price is visible")
    void changedPriceIsVisible() {
        String id = Menu.add(User.OWNER, mine, Menu.unique("Nem rán"), 45_000);
        Menu.change(User.OWNER, mine, id, Map.of("price", 50_000));
        JsonNode dish = Menu.find(mine, id);
        assertThat(dish.get("price").asLong()).isEqualTo(50_000);
        assertThat(dish.get("description").asText()).as("other fields are kept").isEqualTo("Made by a test");
    }

    @ParameterizedTest
    @CsvSource({"CUSTOMER,403", "DRIVER,403", ",401"})
    @DisplayName("P1-05 only a restaurant edits a menu")
    void othersCannotEdit(User user, int expected) {
        String id = Menu.add(User.OWNER, mine, Menu.unique("Bún chả"), 60_000);
        assertThat(call(user, "POST", items(mine), dish("Intruder", 1)).status()).isEqualTo(expected);
        assertThat(call(user, "PATCH", item(mine, id), Map.of("price", 1)).status()).isEqualTo(expected);
        assertThat(call(user, "DELETE", item(mine, id), null).status()).isEqualTo(expected);
        assertThat(Menu.find(mine, id).get("price").asLong()).isEqualTo(60_000);
    }

    @Test
    @DisplayName("P1-06 an owner cannot edit another owner's menu, by either restaurant id")
    void ownerCannotEditAnotherMenu() {
        String id = Menu.add(User.OTHER_OWNER, theirs, Menu.unique("Cơm thịt kho"), 55_000);
        assertThat(call(User.OWNER, "POST", items(theirs), dish("Intruder", 1)).status()).isIn(403, 404);
        assertThat(call(User.OWNER, "PATCH", item(theirs, id), Map.of("price", 1)).status()).isIn(403, 404);
        assertThat(call(User.OWNER, "DELETE", item(theirs, id), null).status()).isIn(403, 404);
        // Own restaurant in the path, someone else's dish: passes a check that looks at the path only.
        assertThat(call(User.OWNER, "PATCH", item(mine, id), Map.of("price", 1)).status()).isIn(403, 404);
        assertThat(call(User.OWNER, "DELETE", item(mine, id), null).status()).isIn(403, 404);
        assertThat(Menu.find(theirs, id).get("price").asLong()).isEqualTo(55_000);
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "0.5", "\"abc\"", "null"})
    @DisplayName("P1-07 a price is a whole number of đồng, not negative")
    void badPrice(String price) throws Exception {
        Object value = JSON.readTree(price);
        int before = Menu.read(mine).size();
        var dish = new java.util.HashMap<>(dish(Menu.unique("Bad price"), 1));
        dish.put("price", value);
        assertThat(call(User.OWNER, "POST", items(mine), dish).status()).isEqualTo(400);
        assertThat(Menu.read(mine).size()).isEqualTo(before);

        if (!price.equals("null")) { // in a PATCH, null may mean "not changed"
            String id = Menu.add(User.OWNER, mine, Menu.unique("Good price"), 1000);
            assertThat(call(User.OWNER, "PATCH", item(mine, id), Map.of("price", value)).status()).isEqualTo(400);
            assertThat(Menu.find(mine, id).get("price").asLong()).isEqualTo(1000);
        }
    }

    @Test
    @DisplayName("P1-07 a dish needs a name")
    void blankName() {
        assertThat(call(User.OWNER, "POST", items(mine), dish("  ", 1000)).status()).isEqualTo(400);
        String id = Menu.add(User.OWNER, mine, Menu.unique("Named"), 1000);
        for (String blank : List.of(" ", "\u2003", "\u00a0")) { // also the spaces that people paste from documents
            assertThat(call(User.OWNER, "PATCH", item(mine, id), Map.of("name", blank)).status())
                    .as("name U+%04X", (int) blank.charAt(0)).isEqualTo(400);
        }
    }

    @Test
    @DisplayName("P1-37 two people editing different fields of one dish both succeed")
    void simultaneousEditsAreBothKept() throws Exception {
        String id = Menu.add(User.OWNER, mine, Menu.unique("Edited twice"), 1000);
        String token = token(User.OWNER);
        try (var threads = Executors.newFixedThreadPool(2)) {
            for (int round = 1; round <= 20; round++) {
                int price = 1000 + round;
                boolean available = round % 2 == 0;
                var edits = threads.invokeAll(List.<Callable<Reply>>of(
                        () -> callWithToken(token, "PATCH", item(mine, id), Map.of("price", price)),
                        () -> callWithToken(token, "PATCH", item(mine, id), Map.of("available", available))));
                Reply first = edits.get(0).get();
                Reply second = edits.get(1).get();
                assertThat(List.of(first.status(), second.status())).allMatch(s -> s == 200 || s == 409);
                JsonNode dish = Menu.find(mine, id);
                // An edit may be refused (409), but one that was confirmed must not be undone.
                if (first.status() == 200) {
                    assertThat(dish.get("price").asInt()).as("price confirmed in round " + round).isEqualTo(price);
                }
                if (second.status() == 200) {
                    assertThat(dish.get("available").asBoolean()).as("on sale confirmed in round " + round).isEqualTo(available);
                }
            }
        }
    }

    @Test
    @DisplayName("P1-38 text the database cannot store is a clean 400")
    void nulCharacter() {
        assertThat(call(User.OWNER, "POST", items(mine), dish("a\u0000b", 1000)).status()).isEqualTo(400);
    }
}
