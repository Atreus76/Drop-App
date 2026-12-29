package app.drop.order;

import jakarta.persistence.Embeddable;

import java.util.UUID;

/** A copy of a menu item as it was when the order was placed. */
@Embeddable
record OrderLine(UUID menuItemId, String name, long unitPrice, int quantity) {

    long total() {
        return unitPrice * quantity;
    }
}
