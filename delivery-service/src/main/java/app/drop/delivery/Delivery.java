package app.drop.delivery;

import app.drop.messages.DeliveryCommand.AssignDriver;
import app.drop.messages.Location;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;

import java.time.Instant;
import java.util.UUID;

/** The way of one order from the restaurant to the customer. */
@Entity
class Delivery {

    enum Status {
        SEARCHING,
        /** One driver is thinking about it. */
        OFFERED,
        /** A driver accepted and goes to the restaurant. */
        ASSIGNED,
        PICKED_UP,
        DELIVERED,
        /** The order was cancelled. */
        RELEASED
    }

    @Id
    private UUID orderId;
    @Enumerated(EnumType.STRING)
    private Status status;
    private long orderNumber;
    private String restaurantName = "";
    private double pickupLat;
    private double pickupLng;
    private double dropoffLat;
    private double dropoffLng;
    private String deliveryAddress = "";
    private String driverNote;
    private UUID driverId;
    private boolean foodReady;
    private Instant dueAt;

    protected Delivery() {
    }

    Delivery(AssignDriver command) {
        orderId = command.orderId();
        orderNumber = command.orderNumber();
        restaurantName = command.restaurantName();
        pickupLat = command.pickup().lat();
        pickupLng = command.pickup().lng();
        dropoffLat = command.dropoff().lat();
        dropoffLng = command.dropoff().lng();
        deliveryAddress = command.deliveryAddress();
        driverNote = command.driverNote();
        searchFrom(Instant.now());
    }

    /** Remembers a release that came before the request, so that the request does nothing when it arrives. */
    static Delivery neverNeeded(UUID orderId) {
        var delivery = new Delivery();
        delivery.orderId = orderId;
        delivery.status = Status.RELEASED;
        return delivery;
    }

    void searchFrom(Instant time) {
        status = Status.SEARCHING;
        driverId = null;
        dueAt = time;
    }

    void offerTo(UUID driverId, Instant until) {
        status = Status.OFFERED;
        this.driverId = driverId;
        dueAt = until;
    }

    /** For the steps after the search, where nothing is due any more. */
    void moveTo(Status status) {
        this.status = status;
        dueAt = null;
    }

    void foodIsReady() {
        foodReady = true;
    }

    boolean isDue(Instant now) {
        return dueAt != null && !dueAt.isAfter(now);
    }

    UUID orderId() {
        return orderId;
    }

    Status status() {
        return status;
    }

    long orderNumber() {
        return orderNumber;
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

    String deliveryAddress() {
        return deliveryAddress;
    }

    String driverNote() {
        return driverNote;
    }

    UUID driverId() {
        return driverId;
    }

    boolean foodReady() {
        return foodReady;
    }

    Instant dueAt() {
        return dueAt;
    }
}
