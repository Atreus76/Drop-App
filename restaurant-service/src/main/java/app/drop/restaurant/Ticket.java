package app.drop.restaurant;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OrderColumn;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** An order as the kitchen sees it. */
@Entity
class Ticket {

    enum Status {
        /** Waiting for a yes or no. */
        NEW,
        /** The restaurant said yes. Do not cook yet: the card is not charged. */
        ACCEPTED,
        REJECTED,
        COOKING,
        READY,
        /** The driver has the food. */
        COLLECTED,
        CANCELLED
    }

    @Embeddable
    record Item(String name, int quantity) {
    }

    @Id
    private UUID orderId;
    private UUID restaurantId;
    private long orderNumber;
    @Enumerated(EnumType.STRING)
    private Status status;
    @ElementCollection
    @CollectionTable(name = "ticket_item", joinColumns = @JoinColumn(name = "order_id"))
    @OrderColumn(name = "position")
    private List<Item> items = new ArrayList<>();
    private String driverName;
    private Instant answerBy;
    private Instant receivedAt;
    private Instant changedAt;

    protected Ticket() {
    }

    Ticket(UUID orderId, UUID restaurantId, long orderNumber, List<Item> items, Instant answerBy) {
        this.orderId = orderId;
        this.restaurantId = restaurantId;
        this.orderNumber = orderNumber;
        this.items.addAll(items);
        this.answerBy = answerBy;
        this.receivedAt = Instant.now();
        moveTo(Status.NEW);
    }

    /** Remembers a cancel that came before the request, so that the request does nothing when it arrives. */
    static Ticket neverNeeded(UUID orderId) {
        var ticket = new Ticket(orderId, null, 0, List.of(), null);
        ticket.moveTo(Status.CANCELLED);
        return ticket;
    }

    void moveTo(Status status) {
        this.status = status;
        this.changedAt = Instant.now();
    }

    void startCooking(String driverName) {
        this.driverName = driverName;
        moveTo(Status.COOKING);
    }

    UUID orderId() {
        return orderId;
    }

    UUID restaurantId() {
        return restaurantId;
    }

    long orderNumber() {
        return orderNumber;
    }

    Status status() {
        return status;
    }

    List<Item> items() {
        return List.copyOf(items);
    }

    /** Null until cooking starts. */
    String driverName() {
        return driverName;
    }

    Instant answerBy() {
        return answerBy;
    }

    Instant changedAt() {
        return changedAt;
    }
}
