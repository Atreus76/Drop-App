package app.drop.order;

import java.util.Set;

/**
 * Where an order stands, and where it may go next. The card is charged only on the way to CONFIRMED,
 * which is why a confirmed order can no longer be cancelled: after that, only a refund is possible.
 */
enum OrderStatus {
    /** Placing a hold on the card. */
    PENDING_PAYMENT,
    /** Asking the kitchen. */
    WAITING_RESTAURANT,
    /** Offering the job to drivers. */
    FINDING_DRIVER,
    /** The card is charged and cooking starts. */
    CONFIRMED,
    /** Undoing the steps that ran, last one first. */
    CANCELLING,
    DELIVERED,
    /** The customer was never charged. */
    CANCELLED;

    Set<OrderStatus> next() {
        return switch (this) {
            case PENDING_PAYMENT -> Set.of(WAITING_RESTAURANT, CANCELLING);
            case WAITING_RESTAURANT -> Set.of(FINDING_DRIVER, CANCELLING);
            case FINDING_DRIVER -> Set.of(CONFIRMED, CANCELLING);
            case CONFIRMED -> Set.of(DELIVERED);
            case CANCELLING -> Set.of(CANCELLED);
            case DELIVERED, CANCELLED -> Set.of();
        };
    }

    boolean canBecome(OrderStatus other) {
        return next().contains(other);
    }
}
