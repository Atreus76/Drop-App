package dropapp.e2e;

import static dropapp.e2e.Saga.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The platform's own simulator with 100 drivers, some of whom decline or do not answer. */
@Tag("outage")
class Phase3CityTest {
    @BeforeAll
    static void start() {
        Compose.configure("delivery-service", Map.of("OFFER_TIME", "5s"));
        Compose.configure("tracking-service", Map.of("DRIVER_SILENCE", "10s"));
        Compose.configure("driver-simulator", Map.of("DRIVERS", "100", "TICK_MS", "1000", "SPEED_KMH", "1500"));
        until(Duration.ofSeconds(30), () -> "drivers online: " + available(), () -> available() >= 100 ? true : null);
    }

    @AfterAll
    static void stop() {
        Compose.configure("driver-simulator", Map.of("DRIVERS", "0"));
        Compose.configure("delivery-service", Map.of());
        Compose.configure("tracking-service", Map.of());
    }

    static long available() {
        return Driver.all().values().stream().filter(d -> d.get("name").asText().matches("(?!Fleet).*")
                && d.get("status").asText().equals("AVAILABLE")).count();
    }

    @Test
    @DisplayName("P3-19, P3-24, P4-20, P5-22 50 orders, 100 drivers, two services killed on the way, and all side services down")
    void busyEvening() {
        Compose.run("kill", "notification-service", "search-service", "review-service", "mailpit");
        var orders = new ArrayList<String>();
        for (int i = 0; i < 50; i++) {
            orders.add(placeAndPay(GOOD_CARD));
        }
        orders.forEach(o -> awaitTicket(o, "NEW"));
        orders.forEach(o -> assertThat(answer(o, "accept").status()).isEqualTo(204));
        Compose.run("kill", "delivery-service");
        Compose.run("start", "delivery-service");
        Compose.killCopy(8091);
        var ready = new HashSet<String>();
        until(Duration.ofMinutes(3), () -> "not delivered: " + orders.stream().filter(o -> !status(o).equals("DELIVERED")).map(Saga::read).toList(), () -> {
            for (String order : orders) {
                if (!ready.contains(order) && status(order).equals("CONFIRMED") && answer(order, "ready").status() == 204) {
                    ready.add(order);
                }
            }
            return orders.stream().allMatch(o -> status(o).equals("DELIVERED")) ? true : null;
        });
        Compose.run("start", "tracking-service");
        checkMoney(orders);
        Driver.checkNobodyIsStuck();
        assertThat(List.copyOf(ready)).hasSize(50);
        Compose.run("start", "mailpit", "notification-service", "search-service", "review-service");
        orders.forEach(o -> Mails.await(o, "confirmed", "on_the_way", "delivered"));
        orders.forEach(Phase5SideServicesTest::awaitReviewable);
    }
}
