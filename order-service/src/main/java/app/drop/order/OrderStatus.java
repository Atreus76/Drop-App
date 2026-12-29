package app.drop.order;

import java.util.Set;

/**
 * Where an order stands, and where it may go next. A confirmed order can no longer be cancelled:
 * the card is charged, so only a refund is possible.
 */
enum OrderStatus {
    /** Placing a hold on the card. */
    PENDING_PAYMENT,
    /** Asking the kitchen. */
    WAITING_RESTAURANT,
    /** Offering the job to drivers. */
    FINDING_DRIVER,
    /** Everyone said yes and the charge is on its way. Too late to cancel: we may not know yet if money moved. */
    CHARGING,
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
            case WAITING_RESTAURANT -> Set.of(CHARGING, CANCELLING); // from phase 3 on: FINDING_DRIVER
            case FINDING_DRIVER -> Set.of(CHARGING, CANCELLING);
            case CHARGING -> Set.of(CONFIRMED, CANCELLING);
            case CONFIRMED -> Set.of(DELIVERED);
            case CANCELLING -> Set.of(CANCELLED);
            case DELIVERED, CANCELLED -> Set.of();
        };
    }

    /** The customer may cancel until we ask for the charge. A charge that fails can still lead to CANCELLING. */
    boolean customerCanCancel() {
        return this == PENDING_PAYMENT || this == WAITING_RESTAURANT || this == FINDING_DRIVER;
    }

    boolean canBecome(OrderStatus other) {
        return next().contains(other);
    }
}
