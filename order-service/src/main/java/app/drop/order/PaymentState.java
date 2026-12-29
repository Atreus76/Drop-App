package app.drop.order;

/** What order-service knows about the money. payment-service knows the details. */
enum PaymentState {
    /** The customer has not chosen a card yet. */
    NONE,
    /** Asked for a hold; no answer yet. */
    HOLDING,
    /** This card was refused. The customer may try another one. */
    DECLINED,
    HELD,
    CHARGED,
    /** The hold is gone and nothing was charged. */
    RELEASED;

    /** True when there is a hold, or when there could be one. */
    boolean mayHoldMoney() {
        return this == HOLDING || this == HELD;
    }
}
