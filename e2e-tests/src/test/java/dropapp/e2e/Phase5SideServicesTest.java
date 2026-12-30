package dropapp.e2e;

import static dropapp.e2e.Api.*;
import static dropapp.e2e.Saga.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Mails, search and reviews: they follow the orders, and no order waits for them. */
@Tag("outage")
class Phase5SideServicesTest {
    static final String OTHER_RESTAURANT = "22222222-2222-2222-2222-222222222222";
    static final String REVIEWS = "/api/reviews/orders/";
    static Messages messages;
    final List<String> orders = new ArrayList<>();
    Driver driver;

    @BeforeAll
    static void start() {
        Compose.run("stop", "driver-simulator");
        Compose.configure("tracking-service", Map.of("DRIVER_SILENCE", "6s"));
        pause(6000);
        messages = new Messages();
    }

    @AfterAll
    static void stop() throws Exception {
        messages.close();
        Compose.configure("tracking-service", Map.of());
    }

    @BeforeEach
    void goOnline() {
        driver = Driver.named("Courier").online(0.5);
    }

    @AfterEach
    void everythingAddsUp() {
        checkMoney(orders);
        Driver.checkNobodyIsStuck();
        driver.offline();
    }

    String confirmed() {
        String order = accepted(GOOD_CARD);
        orders.add(order);
        until(Duration.ofSeconds(20), () -> "no offer for " + read(order), () -> {
            driver.at(0.5);
            return driver.hasOffer(order) ? true : null;
        });
        assertThat(driver.job(order, "accept")).isEqualTo(204);
        await(order, "CONFIRMED");
        return order;
    }

    String delivered() {
        String order = confirmed();
        Phase4TrackingTest.finish(driver, order);
        return order;
    }

    String cancelled() {
        String order = placeAndPay(GOOD_CARD);
        orders.add(order);
        await(order, "WAITING_RESTAURANT");
        assertThat(cancel(order).status()).isEqualTo(200);
        await(order, "CANCELLED");
        return order;
    }

    // ---- mails ----

    @Test
    @DisplayName("P5-01, P5-09 one mail for each step, to the right customer")
    void mails() {
        String order = delivered();
        String gone = cancelled();
        Mails.await(order, "confirmed", "on_the_way", "delivered");
        Mails.await(gone, "cancelled");
        for (JsonNode mail : Mails.about(order)) {
            assertThat(mail.get("To").findValuesAsText("Address")).hasSize(1).allMatch(a -> a.startsWith("customer1@"));
            assertThat(mail.get("Subject").asText()).contains(read(order).get("number").asText());
            assertThat(Mails.text(mail)).contains(order);
        }
        assertThat(Mails.text(Mails.about(order).get(0))).contains("80,000 ₫").contains("Courier").contains("Bếp Cô Hạnh");
        assertThat(Mails.text(Mails.about(gone).get(0))).contains("not charged").contains("You cancelled it");
        assertThat(Mails.states(order)).containsExactly("SENT", "SENT", "SENT");
        for (User user : List.of(User.CUSTOMER, User.OWNER, User.DRIVER)) {
            assertThat(as(user, "GET", "/api/notifications/" + order, null).status()).as(user.name()).isEqualTo(403);
        }
        assertThat(callWithToken(null, "GET", "/api/notifications/" + order, null).status()).isEqualTo(401);
    }

    @Test
    @DisplayName("P5-02, P5-07 notification-service is down, and every event arrives twice")
    void notificationDown() {
        Compose.run("kill", "notification-service");
        String order;
        String gone;
        try {
            messages.repeatEverything = true;
            order = delivered();
            gone = cancelled();
            pause(1000);
        } finally {
            messages.repeatEverything = false;
            Compose.run("start", "notification-service");
        }
        Mails.await(order, "confirmed", "on_the_way", "delivered");
        Mails.await(gone, "cancelled");
        for (var record : messages.of(order)) {
            messages.send(record, Messages.id(record));
        }
        Compose.run("restart", "notification-service");
        pause(12_000);
        assertThat(Mails.kinds(order)).containsExactly("confirmed", "on_the_way", "delivered");
        assertThat(Mails.kinds(gone)).containsExactly("cancelled");
    }

    @Test
    @DisplayName("P5-03, P5-05, P5-06 a silent mail server, a refused address, and death while sending")
    void badMailServer() throws Exception {
        try (var server = new FakeMail()) {
            server.silent = true;
            Compose.configure("notification-service", FakeMail.SETTINGS);
            var quick = new ArrayList<String>();
            Instant start = Instant.now();
            for (int i = 0; i < 6; i++) {
                quick.add(cancelled());
            }
            String full = delivered();
            assertThat(Duration.between(start, Instant.now())).as("orders do not wait for mails").isLessThan(Duration.ofSeconds(25));
            assertThat(server.connections).as("it tried").isPositive();
            assertThat(Mails.states(full)).containsOnly("WAITING");

            server.silent = false;
            quick.forEach(o -> until(Duration.ofSeconds(90), () -> "no mail for " + Mails.list(o), () -> server.count(o, "cancelled") == 1 ? true : null));
            until(Duration.ofSeconds(90), () -> "no mails for " + Mails.list(full), () -> server.count(full, "delivered") == 1 ? true : null);

            // P5-05: all mails go to customer1; so refuse them for one order, and look at another customer meanwhile.
            server.unknownAddress = "customer1@";
            String refused = cancelled();
            String other = cancelledByOther();
            until(Duration.ofSeconds(20), () -> "the other customer waits", () -> server.count(other, "cancelled") == 1 ? true : null);
            until(Duration.ofSeconds(60), () -> "never given up: " + Mails.list(refused), () -> Mails.states(refused).equals(List.of("FAILED")) ? true : null);
            assertThat(Mails.list(refused).get(0).get("tries").asInt()).isEqualTo(5);
            server.unknownAddress = "nobody";

            // P5-06: the server has the mail, but notification-service dies before it hears so.
            server.thinks = 4000;
            var dying = new ArrayList<String>();
            for (int i = 0; i < 6; i++) {
                dying.add(cancelled());
            }
            until(Duration.ofSeconds(10), () -> "nothing taken", () -> dying.stream().anyMatch(o -> server.count(o, "cancelled") > 0) ? true : null);
            Compose.run("kill", "notification-service");
            server.thinks = 0;
            Compose.run("start", "notification-service");
            dying.forEach(o -> until(Duration.ofSeconds(170), () -> "lost: " + Mails.list(o), () -> Mails.states(o).equals(List.of("SENT")) ? true : null));
            assertThat(dying).allSatisfy(o -> assertThat(server.count(o, "cancelled")).isBetween(1L, 2L));
        } finally {
            Compose.configure("notification-service", Map.of());
        }
    }

    private String cancelledByOther() {
        String token = token(User.OTHER_CUSTOMER);
        String dish = Menu.add(User.OWNER, RESTAURANT, Menu.unique("Other"), 10_000);
        Reply placed = callWithToken(token, "POST", ORDERS, Api.order(RESTAURANT, List.of(line(dish, 1))));
        String order = placed.json().get("id").asText();
        assertThat(callWithToken(token, "POST", ORDERS + "/" + order + "/cancel", null).status()).isEqualTo(200);
        return order;
    }

    @Test
    @DisplayName("P5-04 the mail server refuses for a while")
    void refusing() {
        Mails.refuse("Sender", 451);
        String order;
        try {
            order = delivered();
            until(Duration.ofSeconds(20), () -> "not tried again: " + Mails.list(order), () -> Mails.list(order).get(0).get("tries").asInt() >= 3 ? true : null);
            assertThat(Mails.kinds(order)).isEmpty();
        } finally {
            Mails.refuse(null, 0);
        }
        Mails.await(order, "confirmed", "on_the_way", "delivered");
    }

    @Test
    @DisplayName("P5-08 names with HTML, accents and line breaks stay text")
    void strangeNames() throws Exception {
        String order = confirmed();
        var real = messages.await(order, "OrderConfirmed");
        var event = (com.fasterxml.jackson.databind.node.ObjectNode) JSON.readTree(real.value());
        String copy = UUID.randomUUID().toString();
        event.put("orderId", copy);
        var details = (com.fasterxml.jackson.databind.node.ObjectNode) event.get("details");
        details.put("restaurantName", "Quán Ớt\r\nBcc: thief@example.com\r\n\r\n<script>alert(1)</script>");
        details.put("driverName", "Đỗ <b>Tí</b>\n.\nQUIT");
        messages.send(real.topic(), copy, event.toString(), UUID.randomUUID().toString());
        Mails.await(copy, "confirmed");
        JsonNode mail = Mails.about(copy).get(0);
        assertThat(mail.get("Bcc")).isNullOrEmpty();
        assertThat(mail.get("To").findValuesAsText("Address")).containsExactly("customer1@example.com");
        assertThat(mail.get("Subject").asText()).startsWith("Quán Ớt Bcc: thief@example.com <script>");
        JsonNode full = callAt(Mails.MAILPIT, null, "GET", "/api/v1/message/" + mail.get("ID").asText(), null, Map.of()).json();
        assertThat(full.get("HTML").asText()).isEmpty();
        assertThat(full.get("Text").asText()).contains("Đỗ <b>Tí</b> . QUIT will bring it to you").contains("We charged");
        Phase4TrackingTest.finish(driver, order);
    }

    @Test
    @DisplayName("P5-24 Keycloak is down when a mail is due")
    void keycloakDown() {
        String order = placeAndPay(GOOD_CARD);
        orders.add(order);
        await(order, "WAITING_RESTAURANT");
        Mails.list(order);
        Compose.run("stop", "keycloak");
        try {
            assertThat(cancel(order).status()).isEqualTo(200);
            await(order, "CANCELLED");
            pause(3000);
        } finally {
            Compose.run("up", "-d", "--no-deps", "--no-recreate", "--wait", "keycloak");
        }
        Mails.await(order, "cancelled");
        assertThat(Mails.states(order)).containsExactly("SENT");
    }

    // ---- search ----

    static JsonNode search(String words) {
        Reply reply = callWithToken(null, "GET", "/api/search?q=" + enc(words), null);
        assertThat(reply.status()).as(words + " " + reply).isEqualTo(200);
        return reply.json();
    }

    static boolean finds(String words, String dish) {
        return search(words).findValuesAsText("id").contains(dish);
    }

    static void awaitFound(String words, String dish, boolean found) {
        until(Duration.ofSeconds(15), () -> "\"" + words + "\" should " + (found ? "" : "not ") + "find it: " + search(words),
                () -> finds(words, dish) == found ? true : null);
    }

    /** Letters that no other dish has. */
    static String word() {
        return UUID.randomUUID().toString().replaceAll("[^a-f]", "").concat("qwxzqw").substring(0, 6) + "zx";
    }

    @Test
    @DisplayName("P5-10, P5-12 search with and without accents, and with strange input")
    void searching() {
        String word = word();
        String dish = Menu.add(User.OWNER, RESTAURANT, "Phở Đặc Biệt " + word, 70_000);
        awaitFound(word, dish, true);
        for (String words : List.of("phở " + word, "PHO " + word.toUpperCase(), "dac biet " + word, "  biệt   " + word + "  ", "ph " + word.substring(0, 4),
                "đặc " + word, "hanh " + word, word + " bếp cô")) {
            assertThat(finds(words, dish)).as(words).isTrue();
        }
        assertThat(finds(word.substring(0, 5) + "k" + word.substring(6), dish)).as("one wrong letter in " + word).isTrue();
        assertThat(finds("bún " + word, dish)).as("a word that is not there").isFalse();
        assertThat(search("Bếp Cô Hạnh").get(0).get("id").asText()).isEqualTo(RESTAURANT);
        for (String odd : List.of("%", "_", "'", "\\", "%%%", "' OR 1=1 --", ":word0", "a", "ㄅ", "🍜", "\u0000", "a\u0000b", "x".repeat(100), "a ".repeat(50), "(", "?", "{", "$1")) {
            Reply reply = callWithToken(null, "GET", "/api/search?q=" + enc(odd), null);
            assertThat(reply.status()).as("\"" + odd + "\" " + reply).isIn(200, 400);
        }
        assertThat(search("%")).isEmpty();
        assertThat(search("_")).isEmpty();
        for (String wrong : List.of("", "?q=", "?q=%20", "?q=" + "x".repeat(101))) {
            assertThat(callWithToken(null, "GET", "/api/search" + wrong, null).status()).as(wrong).isEqualTo(400);
        }
    }

    @Test
    @DisplayName("P5-11, P5-15 search follows the menu, and is not confused by old news")
    void searchFollows() {
        String word = word();
        String dish = Menu.add(User.OWNER, RESTAURANT, "Bún " + word, 50_000);
        awaitFound(word, dish, true);
        String renamed = word();
        Menu.change(User.OWNER, RESTAURANT, dish, Map.of("name", "Cơm " + renamed, "price", 51_000));
        awaitFound(renamed, dish, true);
        assertThat(finds(word, dish)).isFalse();
        assertThat(search(renamed).findValuesAsText("price")).contains("51000");
        Menu.change(User.OWNER, RESTAURANT, dish, Map.of("available", false));
        awaitFound(renamed, dish, false);
        Menu.change(User.OWNER, RESTAURANT, dish, Map.of("available", true));
        awaitFound(renamed, dish, true);

        var old = messages.seen.stream().filter(r -> r.topic().equals("restaurant.events") && RESTAURANT.equals(r.key())
                && Messages.type(r).equals("MenuChanged")).toList();
        assertThat(old).hasSizeGreaterThan(3);
        old.reversed().forEach(r -> messages.send(r, Messages.id(r)));
        pause(2500);
        assertThat(finds(renamed, dish)).isTrue();
        assertThat(finds(word, dish)).isFalse();
        Menu.delete(User.OWNER, RESTAURANT, dish);
        awaitFound(renamed, dish, false);
    }

    @Test
    @DisplayName("P5-13, P5-14 search is down while a customer orders and the menu changes")
    void searchDown() {
        String word = word();
        String dish = Menu.add(User.OWNER, RESTAURANT, "Nem " + word, 50_000);
        awaitFound(word, dish, true);
        Compose.run("kill", "search-service");
        String added;
        String newWord = word();
        try {
            Instant start = Instant.now();
            assertThat(callWithToken(null, "GET", "/api/search?q=nem", null).status()).isEqualTo(503);
            assertThat(Duration.between(start, Instant.now())).isLessThan(Duration.ofSeconds(6));
            Menu.delete(User.OWNER, RESTAURANT, dish);
            added = Menu.add(User.OWNER, RESTAURANT, "Chả " + newWord, 50_000);
            delivered();
        } finally {
            Compose.run("up", "-d", "--no-deps", "--no-recreate", "--wait", "search-service");
        }
        awaitFound(newWord, added, true);
        awaitFound(word, dish, false);
    }

    @Test
    @DisplayName("P5-26 the largest possible menu does not hold up the kitchen")
    void largestMenu() throws Exception {
        String owner = token(User.OTHER_OWNER);
        String path = items(OTHER_RESTAURANT);
        String heavy = "\u0001".repeat(500); // six characters each in JSON
        var added = new ArrayList<String>();
        try {
            for (int i = 0; ; i++) {
                Reply reply = callWithToken(owner, "POST", path, Map.of("name", "Big " + i + " " + "\u0001".repeat(110), "description", heavy, "price", 1000, "available", true));
                if (reply.status() == 409) {
                    assertThat(reply.json().get("code").asText()).isEqualTo("MENU_FULL");
                    break;
                }
                assertThat(reply.status()).as(i + " " + reply).isEqualTo(201);
                added.add(reply.json().get("id").asText());
                assertThat(i).isLessThan(201);
            }
            Instant start = Instant.now();
            String order = confirmed();
            Phase4TrackingTest.finish(driver, order);
            assertThat(Duration.between(start, Instant.now())).as("an order at another restaurant").isLessThan(Duration.ofSeconds(25));
            awaitFound("big " + (added.size() - 1), added.getLast(), true);
        } finally {
            added.forEach(id -> callWithToken(owner, "DELETE", item(OTHER_RESTAURANT, id), null));
        }
        awaitFound("big " + (added.size() - 1), added.getLast(), false);
    }

    // ---- reviews ----

    static Reply review(User user, String order, Object stars, String text) {
        var body = new HashMap<String, Object>();
        body.put("stars", stars);
        body.put("text", text);
        return as(user, "PUT", REVIEWS + order, body);
    }

    static long[] rating() {
        Reply reply = callWithToken(null, "GET", "/api/reviews?restaurantId=" + RESTAURANT, null);
        assertThat(reply.status()).as(reply.toString()).isEqualTo(200);
        long count = reply.json().get("count").asLong();
        double average = reply.json().get("average").asDouble();
        return new long[] {count, Math.round(average * 100)};
    }

    static void awaitReviewable(String order) {
        until(Duration.ofSeconds(20), () -> "never reviewable: " + order, () -> as(User.CUSTOMER, "GET", REVIEWS + order, null).status() == 200 ? true : null);
    }

    @Test
    @DisplayName("P5-16, P5-17, P5-18, P5-19 one review per delivered order, by its customer")
    void reviews() throws Exception {
        String cooking = confirmed();
        assertThat(review(User.CUSTOMER, cooking, 5, "Too early").status()).isEqualTo(404);
        Phase4TrackingTest.finish(driver, cooking);
        String order = cooking;
        awaitReviewable(order);
        assertThat(review(User.CUSTOMER, cancelled(), 5, "Never came").status()).isEqualTo(404);
        assertThat(review(User.OTHER_CUSTOMER, order, 1, "Not mine").status()).isEqualTo(404);
        assertThat(as(User.OTHER_CUSTOMER, "GET", REVIEWS + order, null).status()).isEqualTo(404);
        for (User user : List.of(User.OWNER, User.DRIVER, User.ADMIN)) {
            assertThat(review(user, order, 5, "Great").status()).as(user.name()).isEqualTo(403);
        }
        assertThat(callWithToken(null, "PUT", REVIEWS + order, Map.of("stars", 5)).status()).isEqualTo(401);
        for (Object stars : new Object[] {0, 6, -1, 4.5, "five", null, 1e30}) {
            assertThat(review(User.CUSTOMER, order, stars, "x").status()).as("" + stars).isEqualTo(400);
        }
        assertThat(review(User.CUSTOMER, order, 5, "x".repeat(1001)).status()).isEqualTo(400);
        assertThat(review(User.CUSTOMER, order, 5, "a\u0000b").status()).isEqualTo(400);

        long before = rating()[0];
        String text = Menu.unique("Ngon quá! 🍜 <b>");
        Reply written = review(User.CUSTOMER, order, 5, text);
        assertThat(written.status()).as(written.toString()).isEqualTo(200);
        assertThat(rating()[0]).isEqualTo(before + 1);
        Reply all = callWithToken(null, "GET", "/api/reviews?restaurantId=" + RESTAURANT, null);
        assertThat(all.json().findValuesAsText("text")).contains(text);
        assertThat(all.body()).doesNotContain("customer1").doesNotContain(order);
        try (var threads = Executors.newCachedThreadPool()) {
            var both = threads.invokeAll(java.util.Collections.nCopies(8, (Callable<Integer>) () -> review(User.CUSTOMER, order, 2, "Changed").status()));
            for (var one : both) {
                assertThat(one.get()).isEqualTo(200);
            }
        }
        assertThat(rating()[0]).as("still one review").isEqualTo(before + 1);
        assertThat(as(User.CUSTOMER, "GET", REVIEWS + order, null).json().get("stars").asInt()).isEqualTo(2);
        assertThat(review(User.CUSTOMER, order, 4, null).status()).as("the text is optional").isEqualTo(200);
    }

    @Test
    @DisplayName("P5-20, P5-21 review-service is down during deliveries; then all reviews are written at once")
    void reviewsDown() throws Exception {
        long[] before = rating();
        var done = new ArrayList<String>();
        Compose.run("kill", "review-service");
        try {
            for (int i = 0; i < 5; i++) {
                done.add(delivered());
            }
            assertThat(callWithToken(null, "GET", "/api/ratings", null).status()).isEqualTo(503);
        } finally {
            Compose.run("up", "-d", "--no-deps", "--no-recreate", "--wait", "review-service");
        }
        done.forEach(Phase5SideServicesTest::awaitReviewable);
        try (var threads = Executors.newCachedThreadPool()) {
            var work = new ArrayList<Callable<Integer>>();
            for (int i = 0; i < 5; i++) {
                int stars = i + 1;
                work.add(() -> review(User.CUSTOMER, done.get(stars - 1), stars, "At once").status());
            }
            for (var one : threads.invokeAll(work)) {
                assertThat(one.get()).isEqualTo(200);
            }
        }
        long[] after = rating();
        assertThat(after[0]).isEqualTo(before[0] + 5);
        double expected = (before[0] * before[1] / 100.0 + 15) / after[0];
        assertThat(after[1] / 100.0).isCloseTo(expected, org.assertj.core.data.Offset.offset(0.02));
        until(Duration.ofSeconds(10), () -> "search has another rating", () -> {
            JsonNode hit = search("Bếp Cô Hạnh").get(0);
            return hit.get("reviewCount").asLong() == after[0] && Math.round(hit.get("average").asDouble() * 100) == after[1] ? true : null;
        });
    }
}
