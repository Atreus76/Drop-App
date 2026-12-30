package app.drop.restaurant;

import app.drop.messages.RestaurantEvent.Dish;
import app.drop.messages.RestaurantEvent.MenuChanged;
import app.drop.messages.Topics;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
@Transactional
class MenuService {

    /** Keeps a whole menu below the 1 MB that Kafka takes. A message that is too big would block the outbox for good. */
    private static final int MAX_ITEMS = 200;

    private final RestaurantRepository restaurants;
    private final MenuItemRepository items;
    private final Outbox outbox;

    MenuService(RestaurantRepository restaurants, MenuItemRepository items, Outbox outbox) {
        this.restaurants = restaurants;
        this.items = items;
        this.outbox = outbox;
    }

    record Menu(Restaurant restaurant, List<MenuItem> items) {
    }

    @Transactional(readOnly = true)
    public List<Restaurant> restaurants() {
        return restaurants.findAllByOrderByName();
    }

    @Transactional(readOnly = true)
    public List<Restaurant> restaurantsOf(UUID ownerId) {
        return restaurants.findByOwnerIdOrderByName(ownerId);
    }

    @Transactional(readOnly = true)
    public Menu menu(UUID restaurantId) {
        return new Menu(restaurant(restaurantId), items.findByRestaurantIdOrderByCreatedAtAscIdAsc(restaurantId));
    }

    public MenuItem add(UUID restaurantId, UUID userId, String name, String description, long price, boolean available) {
        var restaurant = lockOwn(restaurantId, userId);
        if (items.countByRestaurantId(restaurantId) >= MAX_ITEMS) {
            throw new ApiException(HttpStatus.CONFLICT, "MENU_FULL", "A menu can have at most " + MAX_ITEMS + " dishes.");
        }
        var item = items.save(new MenuItem(restaurantId, name, description, price, available));
        announceChange(restaurant);
        return item;
    }

    public MenuItem change(UUID restaurantId, UUID itemId, UUID userId,
                           String name, String description, Long price, Boolean available) {
        var restaurant = lockOwn(restaurantId, userId);
        var item = item(restaurantId, itemId);
        item.change(name, description, price, available);
        announceChange(restaurant);
        return item;
    }

    public void remove(UUID restaurantId, UUID itemId, UUID userId) {
        var restaurant = lockOwn(restaurantId, userId);
        items.delete(item(restaurantId, itemId));
        announceChange(restaurant);
    }

    /**
     * Tells everyone the menu as it is, without a new version. Runs at every start: a search-service that is new or lost
     * its data learns the menus this way, and so does everyone after the demo data changed.
     */
    public void announce(UUID restaurantId) {
        restaurants.lock(restaurantId).ifPresent(this::send);
    }

    private void announceChange(Restaurant restaurant) {
        restaurant.menuChanged();
        send(restaurant);
    }

    private void send(Restaurant r) {
        outbox.add(Topics.RESTAURANT_EVENTS, new MenuChanged(r.id(), r.menuVersion(), r.name(), r.description(),
                items.findByRestaurantIdOrderByCreatedAtAscIdAsc(r.id()).stream()
                        .map(i -> new Dish(i.id(), i.name(), i.description(), i.price(), i.available())).toList()));
    }

    /** One change at a time per restaurant. Without the lock, two changes at once could each announce a menu without the other. */
    private Restaurant lockOwn(UUID restaurantId, UUID userId) {
        var restaurant = restaurants.lock(restaurantId).orElseThrow(MenuService::notFound);
        checkOwner(restaurant, userId);
        return restaurant;
    }

    public void checkOwner(UUID restaurantId, UUID userId) {
        checkOwner(restaurant(restaurantId), userId);
    }

    private static void checkOwner(Restaurant restaurant, UUID userId) {
        if (!restaurant.isOwnedBy(userId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "NOT_YOUR_RESTAURANT", "This restaurant belongs to someone else.");
        }
    }

    private Restaurant restaurant(UUID id) {
        return restaurants.findById(id).orElseThrow(MenuService::notFound);
    }

    private static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "RESTAURANT_NOT_FOUND", "There is no such restaurant.");
    }

    private MenuItem item(UUID restaurantId, UUID itemId) {
        return items.findByIdAndRestaurantId(itemId, restaurantId).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "ITEM_NOT_FOUND", "This dish is not on the menu."));
    }
}
