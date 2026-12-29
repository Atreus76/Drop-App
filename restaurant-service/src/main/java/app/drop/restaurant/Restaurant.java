package app.drop.restaurant;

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

    boolean isOwnedBy(UUID userId) {
        return ownerId.equals(userId);
    }
}
