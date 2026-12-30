package app.drop.restaurant;

import app.drop.messages.RestaurantEvent.MenuChanged;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** What restaurant-service tells the others about its menus. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("demo")
@Import({Containers.class, SentMessages.class})
class MenuEventsTest {

    private static final UUID SON = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000012");

    @Autowired
    MenuService menus;
    @Autowired
    SentMessages sent;

    @Test
    void menusAreAnnouncedAtTheStart() {
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(announced()).isNotEmpty());
        assertThat(announced().getFirst().dishes()).hasSize(3);
    }

    @Test
    void ofManyChangesAtOnceTheHighestVersionHasThemAll() throws Exception {
        var before = menus.menu(SON).restaurant().menuVersion();
        List<MenuItem> added;
        try (var threads = Executors.newFixedThreadPool(8)) {
            var tasks = IntStream.range(0, 8).mapToObj(i -> threads.submit(() -> menus.add(SON, OWNER, "Dish " + i, "", 1000, true))).toList();
            added = new java.util.ArrayList<>();
            for (var task : tasks) {
                added.add(task.get());
            }
        }
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(announced().getLast().version()).isEqualTo(before + 8));
        assertThat(announced().getLast().dishes()).hasSize(11);
        assertThat(announced()).extracting(MenuChanged::version).isSorted();
        added.forEach(item -> menus.remove(SON, item.id(), OWNER));
    }

    private List<MenuChanged> announced() {
        return sent.about(SON).stream().map(MenuChanged.class::cast).toList();
    }
}
