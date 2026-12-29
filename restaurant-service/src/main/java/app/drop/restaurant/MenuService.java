package app.drop.restaurant;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
@Transactional
class MenuService {

    private final RestaurantRepository restaurants;
    private final MenuItemRepository items;

    MenuService(RestaurantRepository restaurants, MenuItemRepository items) {
        this.restaurants = restaurants;
        this.items = items;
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
        checkOwner(restaurantId, userId);
        return items.save(new MenuItem(restaurantId, name, description, price, available));
    }

    public MenuItem change(UUID restaurantId, UUID itemId, UUID userId,
                           String name, String description, Long price, Boolean available) {
        checkOwner(restaurantId, userId);
        var item = item(restaurantId, itemId);
        item.change(name, description, price, available);
        return item;
    }

    public void remove(UUID restaurantId, UUID itemId, UUID userId) {
        checkOwner(restaurantId, userId);
        items.delete(item(restaurantId, itemId));
    }

    private void checkOwner(UUID restaurantId, UUID userId) {
        if (!restaurant(restaurantId).isOwnedBy(userId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "NOT_YOUR_RESTAURANT", "This restaurant belongs to someone else.");
        }
    }

    private Restaurant restaurant(UUID id) {
        return restaurants.findById(id).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "RESTAURANT_NOT_FOUND", "There is no such restaurant."));
    }

    private MenuItem item(UUID restaurantId, UUID itemId) {
        return items.findByIdAndRestaurantId(itemId, restaurantId).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "ITEM_NOT_FOUND", "This dish is not on the menu."));
    }
}
