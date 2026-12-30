package app.drop.order;

import app.drop.messages.Location;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.Generated;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "orders")
class Order {

    @Id
    private UUID id;
    /** Short number for people, given by the database. */
    @Generated
    @Column(insertable = false, updatable = false)
    private Long number;
    private UUID customerId;
    @Enumerated(EnumType.STRING)
    private OrderStatus status;
    private UUID restaurantId;
    private String restaurantName;
    /** Where the driver collects the food. */
    private double pickupLat;
    private double pickupLng;
    private double dropoffLat;
    private double dropoffLng;
    @ElementCollection
    @CollectionTable(name = "order_line", joinColumns = @JoinColumn(name = "order_id"))
    @OrderColumn(name = "position")
    private List<OrderLine> lines = new ArrayList<>();
    /** Whole đồng. */
    private long foodTotal;
    private long deliveryFee;
    private String deliveryAddress;
    private String driverNote;
    private Instant placedAt;
    private UUID idempotencyKey;
    @Enumerated(EnumType.STRING)
    private PaymentState paymentState;
    private int paymentAttempt;
    private String paymentMessage;
    @Enumerated(EnumType.STRING)
    private CancelReason cancelReason;
    @Enumerated(EnumType.STRING)
    private UndoStep undoing;
    private Instant deadline;
    private UUID driverId;
    private String driverName;
    private Instant pickedUpAt;
    private Instant deliveredAt;
    /** When the saga last got further. */
    private Instant stepSince;
    private Instant cookingSince;
    @Version
    private Integer version;

    /** The steps that can be undone, in the order in which they are undone. */
    enum UndoStep {
        DRIVER, TICKET, HOLD
    }

    protected Order() {
    }

    Order(UUID customerId, UUID restaurantId, String restaurantName, Location pickup, List<OrderLine> lines,
          long deliveryFee, String deliveryAddress, String driverNote, UUID idempotencyKey,
          Duration timeToPay) {
        this.id = UUID.randomUUID();
        this.customerId = customerId;
        this.status = OrderStatus.PENDING_PAYMENT;
        this.restaurantId = restaurantId;
        this.restaurantName = restaurantName;
        this.pickupLat = pickup.lat();
        this.pickupLng = pickup.lng();
        var dropoff = AddressBook.locate(deliveryAddress, pickup);
        this.dropoffLat = dropoff.lat();
        this.dropoffLng = dropoff.lng();
        this.lines.addAll(lines);
        this.foodTotal = lines.stream().mapToLong(OrderLine::total).sum();
        this.deliveryFee = deliveryFee;
        this.deliveryAddress = deliveryAddress;
        this.driverNote = driverNote;
        this.idempotencyKey = idempotencyKey;
        // PostgreSQL keeps microseconds; cutting here makes the first answer equal to every later one.
        this.placedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        this.stepSince = placedAt;
        this.paymentState = PaymentState.NONE;
        this.deadline = placedAt.plus(timeToPay);
    }

    /** The only way to change the status. Each status has its own deadline or none, so the old one always ends. */
    void moveTo(OrderStatus next) {
        if (!status.canBecome(next)) {
            throw new IllegalStateException("Order " + id + " cannot go from " + status + " to " + next);
        }
        status = next;
        deadline = null;
        stepSince = Instant.now();
    }

    void answerWithin(Duration time) {
        deadline = Instant.now().truncatedTo(ChronoUnit.MICROS).plus(time);
    }

    /** @return the number of this attempt */
    int startPayment() {
        paymentState = PaymentState.HOLDING;
        paymentMessage = null;
        stepSince = Instant.now();
        return ++paymentAttempt;
    }

    void payment(PaymentState state, String message) {
        paymentState = state;
        paymentMessage = message;
    }

    void driver(UUID id, String name) {
        driverId = id;
        driverName = name;
    }

    void pickedUp(Instant at) {
        pickedUpAt = at;
        stepSince = Instant.now();
    }

    void cookingStarted() {
        if (cookingSince == null) {
            cookingSince = Instant.now();
        }
    }

    void delivered(Instant at) {
        moveTo(OrderStatus.DELIVERED);
        deliveredAt = at;
    }

    void startCancelling(CancelReason reason) {
        moveTo(OrderStatus.CANCELLING);
        cancelReason = reason;
    }

    void undo(UndoStep step) {
        undoing = step;
        stepSince = Instant.now();
    }

    boolean isPast(Instant now) {
        return deadline != null && !deadline.isAfter(now);
    }

    UUID id() {
        return id;
    }

    Long number() {
        return number;
    }

    OrderStatus status() {
        return status;
    }

    UUID customerId() {
        return customerId;
    }

    PaymentState paymentState() {
        return paymentState;
    }

    int paymentAttempt() {
        return paymentAttempt;
    }

    String paymentMessage() {
        return paymentMessage;
    }

    CancelReason cancelReason() {
        return cancelReason;
    }

    UndoStep undoing() {
        return undoing;
    }

    Instant deadline() {
        return deadline;
    }

    UUID restaurantId() {
        return restaurantId;
    }

    String restaurantName() {
        return restaurantName;
    }

    Location pickup() {
        return new Location(pickupLat, pickupLng);
    }

    Location dropoff() {
        return new Location(dropoffLat, dropoffLng);
    }

    UUID driverId() {
        return driverId;
    }

    String driverName() {
        return driverName;
    }

    Instant pickedUpAt() {
        return pickedUpAt;
    }

    Instant deliveredAt() {
        return deliveredAt;
    }

    Instant stepSince() {
        return stepSince;
    }

    Instant cookingSince() {
        return cookingSince;
    }

    List<OrderLine> lines() {
        return List.copyOf(lines);
    }

    long foodTotal() {
        return foodTotal;
    }

    long deliveryFee() {
        return deliveryFee;
    }

    long total() {
        return foodTotal + deliveryFee;
    }

    String deliveryAddress() {
        return deliveryAddress;
    }

    String driverNote() {
        return driverNote;
    }

    Instant placedAt() {
        return placedAt;
    }

    /** Whether the saga has sent a command that can safely be sent again. A hold is not one: it carries the card. */
    boolean waitsForAnAnswer() {
        return switch (status) {
            case CHARGING, CANCELLING -> true;
            case CONFIRMED -> cookingSince == null;
            default -> false;
        };
    }
}
