package app.drop.restaurant;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.DynamicUpdate;

import java.time.Instant;
import java.util.UUID;

/** DynamicUpdate writes only the columns that changed, so two people who edit different fields both succeed. */
@Entity
@DynamicUpdate
@Table(name = "menu_item")
class MenuItem {

    @Id
    private UUID id;
    private UUID restaurantId;
    private String name;
    private String description;
    /** Whole đồng. */
    private long price;
    private boolean available;
    private Instant createdAt;

    protected MenuItem() {
    }

    MenuItem(UUID restaurantId, String name, String description, long price, boolean available) {
        this.id = UUID.randomUUID();
        this.restaurantId = restaurantId;
        this.name = name;
        this.description = description;
        this.price = price;
        this.available = available;
        this.createdAt = Instant.now();
    }

    /** Changes only the values that are given. */
    void change(String name, String description, Long price, Boolean available) {
        if (name != null) this.name = name;
        if (description != null) this.description = description;
        if (price != null) this.price = price;
        if (available != null) this.available = available;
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

    long price() {
        return price;
    }

    boolean available() {
        return available;
    }
}
