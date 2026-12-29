package app.drop.restaurant;

import app.drop.messages.Location;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/restaurants")
class RestaurantController {

    private static final long MAX_PRICE = 100_000_000;

    private final MenuService menus;

    RestaurantController(MenuService menus) {
        this.menus = menus;
    }

    @GetMapping
    List<RestaurantView> all() {
        return menus.restaurants().stream().map(RestaurantView::of).toList();
    }

    @GetMapping("/mine")
    List<RestaurantView> mine(@AuthenticationPrincipal Jwt user) {
        return menus.restaurantsOf(userId(user)).stream().map(RestaurantView::of).toList();
    }

    /** Items that are not on sale are included and marked, so that the owner can switch them back on. */
    @GetMapping("/{restaurantId}/menu")
    MenuView menu(@PathVariable UUID restaurantId) {
        var menu = menus.menu(restaurantId);
        return new MenuView(RestaurantView.of(menu.restaurant()), menu.items().stream().map(ItemView::of).toList());
    }

    @PostMapping("/{restaurantId}/menu/items")
    @ResponseStatus(HttpStatus.CREATED)
    ItemView add(@PathVariable UUID restaurantId, @Valid @RequestBody NewItem item, @AuthenticationPrincipal Jwt user) {
        return ItemView.of(menus.add(restaurantId, userId(user), Text.trim(item.name()),
                item.description() == null ? "" : Text.trim(item.description()),
                item.price(), item.available() == null || item.available()));
    }

    @PatchMapping("/{restaurantId}/menu/items/{itemId}")
    ItemView change(@PathVariable UUID restaurantId, @PathVariable UUID itemId,
                    @Valid @RequestBody ItemChange change, @AuthenticationPrincipal Jwt user) {
        return ItemView.of(menus.change(restaurantId, itemId, userId(user),
                Text.trim(change.name()),
                Text.trim(change.description()),
                change.price(), change.available()));
    }

    @DeleteMapping("/{restaurantId}/menu/items/{itemId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(@PathVariable UUID restaurantId, @PathVariable UUID itemId, @AuthenticationPrincipal Jwt user) {
        menus.remove(restaurantId, itemId, userId(user));
    }

    private static UUID userId(Jwt user) {
        return UUID.fromString(user.getSubject());
    }

    record NewItem(@NotNull @Size(max = 120) @Pattern(regexp = Text.VISIBLE, message = Text.VISIBLE_MESSAGE)
                   @Pattern(regexp = Text.STORABLE, message = Text.STORABLE_MESSAGE) String name,
                   @Size(max = 500) @Pattern(regexp = Text.STORABLE, message = Text.STORABLE_MESSAGE) String description,
                   @NotNull @Positive @Max(MAX_PRICE) Long price,
                   Boolean available) {
    }

    /** A field that is left out keeps its value. */
    record ItemChange(@Size(max = 120) @Pattern(regexp = Text.VISIBLE, message = Text.VISIBLE_MESSAGE)
                      @Pattern(regexp = Text.STORABLE, message = Text.STORABLE_MESSAGE) String name,
                      @Size(max = 500) @Pattern(regexp = Text.STORABLE, message = Text.STORABLE_MESSAGE) String description,
                      @Positive @Max(MAX_PRICE) Long price,
                      Boolean available) {
    }

    record RestaurantView(UUID id, String name, String description, Location location) {
        static RestaurantView of(Restaurant r) {
            return new RestaurantView(r.id(), r.name(), r.description(), r.location());
        }
    }

    record ItemView(UUID id, String name, String description, long price, boolean available) {
        static ItemView of(MenuItem i) {
            return new ItemView(i.id(), i.name(), i.description(), i.price(), i.available());
        }
    }

    record MenuView(RestaurantView restaurant, List<ItemView> items) {
    }
}
