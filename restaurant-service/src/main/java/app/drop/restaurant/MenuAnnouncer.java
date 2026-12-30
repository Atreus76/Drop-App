package app.drop.restaurant;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Announces every menu once when this service starts. */
@Component
class MenuAnnouncer {

    private final RestaurantRepository restaurants;
    private final MenuService menus;

    MenuAnnouncer(RestaurantRepository restaurants, MenuService menus) {
        this.restaurants = restaurants;
        this.menus = menus;
    }

    @EventListener(ApplicationReadyEvent.class)
    void announceAll() {
        restaurants.allIds().forEach(menus::announce);
    }
}
