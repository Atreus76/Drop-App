package app.drop.order;

import app.drop.messages.Location;

import java.util.List;
import java.util.UUID;

/** The menu as restaurant-service sends it. Only the fields that an order needs. */
record Menu(Restaurant restaurant, List<Item> items) {

    record Restaurant(UUID id, String name, Location location) {
    }

    record Item(UUID id, String name, long price, boolean available) {
    }
}
