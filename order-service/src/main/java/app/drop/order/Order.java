package app.drop.order;

import jakarta.persistence.CollectionTable;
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
    private Long number;
    private UUID customerId;
    @Enumerated(EnumType.STRING)
    private OrderStatus status;
    private UUID restaurantId;
    private String restaurantName;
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
    @Version
    private Integer version;

    protected Order() {
    }

    Order(UUID customerId, UUID restaurantId, String restaurantName, List<OrderLine> lines,
          long deliveryFee, String deliveryAddress, String driverNote, UUID idempotencyKey) {
        this.id = UUID.randomUUID();
        this.customerId = customerId;
        this.status = OrderStatus.PENDING_PAYMENT;
        this.restaurantId = restaurantId;
        this.restaurantName = restaurantName;
        this.lines.addAll(lines);
        this.foodTotal = lines.stream().mapToLong(OrderLine::total).sum();
        this.deliveryFee = deliveryFee;
        this.deliveryAddress = deliveryAddress;
        this.driverNote = driverNote;
        this.idempotencyKey = idempotencyKey;
        // PostgreSQL keeps microseconds; cutting here makes the first answer equal to every later one.
        this.placedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    /** The only way to change the status. */
    void moveTo(OrderStatus next) {
        if (!status.canBecome(next)) {
            throw new IllegalStateException("Order " + id + " cannot go from " + status + " to " + next);
        }
        status = next;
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

    UUID restaurantId() {
        return restaurantId;
    }

    String restaurantName() {
        return restaurantName;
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
}
