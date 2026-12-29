package dropapp.e2e;

import static dropapp.e2e.Api.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Stops a container, so it needs Docker on the same machine. Skip with -DexcludedGroups=outage. */
@Tag("outage")
class Phase1OutageTest {
    static final String SERVICE = env("RESTAURANT_CONTAINER", "restaurant-service");

    @Test
    @DisplayName("P1-33, P1-34 restaurant-service is down")
    void restaurantServiceDown() throws Exception {
        String restaurant = Menu.restaurantOf(User.OWNER);
        String dish = Menu.add(User.OWNER, restaurant, Menu.unique("Outage"), 65_000);
        var body = order(restaurant, List.of(line(dish, 1)));
        String old = Phase1OrderTest.place(body);
        List<String> before = Phase1OrderTest.ids(User.CUSTOMER);

        compose("stop", SERVICE);
        try {
            assertThat(Phase1OrderTest.read(old).get("total").asLong()).isEqualTo(80_000);
            for (int i = 0; i < 5; i++) {
                Instant start = Instant.now();
                Reply reply = call(User.CUSTOMER, "POST", ORDERS, body);
                assertThat(reply.status()).as(reply.toString()).isEqualTo(503);
                assertThat(Duration.between(start, Instant.now())).isLessThan(Duration.ofSeconds(10));
            }
            assertThat(Phase1OrderTest.ids(User.CUSTOMER)).isEqualTo(before);
        } finally {
            compose("start", SERVICE);
        }

        Instant deadline = Instant.now().plusSeconds(120);
        Reply reply;
        do {
            Thread.sleep(2000);
            reply = call(User.CUSTOMER, "POST", ORDERS, body);
        } while (reply.status() != 201 && Instant.now().isBefore(deadline));
        assertThat(reply.status()).as("orders work again: " + reply).isEqualTo(201);
    }

    private static void compose(String... args) throws Exception {
        var command = new java.util.ArrayList<>(List.of("docker", "compose"));
        command.addAll(List.of(args));
        int exit = new ProcessBuilder(command).directory(new File(env("COMPOSE_DIR", ".."))).inheritIO().start().waitFor();
        assertThat(exit).as(String.join(" ", command)).isZero();
    }
}
