package app.drop.tracking;

import java.util.UUID;

/** What one copy of this service tells all copies. Without a position, it means that the delivery has ended. */
record LiveUpdate(UUID orderId, Position position) {

    static LiveUpdate ended(UUID orderId) {
        return new LiveUpdate(orderId, null);
    }
}
