package app.drop.restaurant;

import app.drop.messages.Location;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;

import java.util.UUID;

@Entity
class Restaurant {

    @Id
    private UUID id;
    private UUID ownerId;
    private String name;
    private String description;
    private double lat;
    private double lng;

    protected Restaurant() {
    }

    UUID id() {
        return id;
    }

    String name() {
        return name;
    }

    String description() {
        return description;
    }

    Location location() {
        return new Location(lat, lng);
    }

    boolean isOwnedBy(UUID userId) {
        return ownerId.equals(userId);
    }
}
