package app.drop.payment;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;

import java.time.Instant;
import java.util.UUID;

/**
 * The money of one order. The statuses that end in -ING mean "the provider has to be asked"; {@link PaymentWorker}
 * does that and keeps asking until the answer is clear.
 */
@Entity
class Payment {

    enum Status {
        HOLDING, HELD, DECLINED, CHARGING, CHARGED, CHARGE_FAILED, RELEASING, RELEASED
    }

    @Id
    private UUID orderId;
    @Enumerated(EnumType.STRING)
    private Status status;
    private int attempt;
    private long amount;
    private String paymentMethod;
    private String providerId;
    private boolean cancelRequested;
    private int tries;
    private int keyVersion;
    private Instant nextTryAt;
    private String trace;

    protected Payment() {
    }

    Payment(UUID orderId, int attempt, long amount, String paymentMethod) {
        this.orderId = orderId;
        this.amount = amount;
        hold(attempt, paymentMethod);
    }

    /** Remembers that this order must never be paid, for a cancel that comes before anything else. */
    static Payment neverNeeded(UUID orderId) {
        var payment = new Payment();
        payment.orderId = orderId;
        payment.status = Status.RELEASED;
        return payment;
    }

    void hold(int attempt, String paymentMethod) {
        this.attempt = attempt;
        this.paymentMethod = paymentMethod;
        askProvider(Status.HOLDING);
    }

    void charge() {
        askProvider(Status.CHARGING);
    }

    void release() {
        askProvider(Status.RELEASING);
    }

    void releaseWhenKnown() {
        cancelRequested = true;
    }

    void held(String providerId) {
        this.providerId = providerId;
        settle(Status.HELD);
    }

    /** Nothing left to ask. */
    void settle(Status status) {
        this.status = status;
        this.nextTryAt = null;
    }

    private void askProvider(Status status) {
        this.status = status;
        this.tries = 0;
        this.nextTryAt = Instant.now();
    }

    /** Takes the payment for one try. If this process dies, another try starts when the time is over. */
    void startTry(Instant until) {
        tries++;
        nextTryAt = until;
    }

    void tryAgainAt(Instant time) {
        nextTryAt = time;
    }

    void useNewKey() {
        keyVersion++;
    }

    /** The same question always has the same key, also after a restart. A new card is a new question. */
    String idempotencyKey() {
        var question = switch (status) {
            case HOLDING -> "hold-" + orderId + "-" + attempt;
            case CHARGING -> "charge-" + orderId;
            case RELEASING -> "release-" + orderId;
            default -> throw new IllegalStateException("Nothing to ask for " + status);
        };
        return keyVersion == 0 ? question : question + "-v" + keyVersion;
    }

    /** Remembers which trace asked for this, for {@link PaymentWorker}. */
    void askedBy(String trace) {
        this.trace = trace;
    }

    String trace() {
        return trace;
    }

    UUID orderId() {
        return orderId;
    }

    Status status() {
        return status;
    }

    int attempt() {
        return attempt;
    }

    long amount() {
        return amount;
    }

    String paymentMethod() {
        return paymentMethod;
    }

    String providerId() {
        return providerId;
    }

    boolean cancelRequested() {
        return cancelRequested;
    }

    int tries() {
        return tries;
    }
}
