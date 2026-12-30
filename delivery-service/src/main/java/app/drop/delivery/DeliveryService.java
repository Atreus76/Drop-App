package app.drop.delivery;

import app.drop.delivery.Delivery.Status;
import app.drop.messages.DeliveryCommand;
import app.drop.messages.DeliveryCommand.AssignDriver;
import app.drop.messages.DeliveryCommand.ReleaseDriver;
import app.drop.messages.DeliveryEvent.DeliveryCompleted;
import app.drop.messages.DeliveryEvent.OrderPickedUp;
import app.drop.messages.Location;
import app.drop.messages.OrderReply.DriverAssigned;
import app.drop.messages.OrderReply.DriverReleased;
import app.drop.messages.RestaurantEvent;
import app.drop.messages.RestaurantEvent.FoodReady;
import app.drop.messages.RestaurantEvent.MenuChanged;
import app.drop.messages.Topics;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Finds a driver: offer the job to the nearest one, wait, and offer it to the next one if it is not accepted.
 * It never gives up by itself. order-service watches the clock and sends ReleaseDriver when time is up.
 * <p>
 * Every method locks the delivery first. So "the driver accepts" and "the order is cancelled" are always handled one
 * after the other, never at once.
 */
@Service
@Transactional
class DeliveryService {

    private static final Duration SEARCH_AGAIN = Duration.ofSeconds(1);

    private final DeliveryRepository deliveries;
    private final Drivers drivers;
    private final Outbox outbox;
    private final Inbox inbox;
    private final Duration offerTime;

    DeliveryService(DeliveryRepository deliveries, Drivers drivers, Outbox outbox, Inbox inbox,
                    @Value("${drop.offer-time}") Duration offerTime) {
        this.deliveries = deliveries;
        this.drivers = drivers;
        this.outbox = outbox;
        this.inbox = inbox;
        this.offerTime = offerTime;
    }

    // What order-service and the restaurant say

    @KafkaListener(topics = Topics.DELIVERY_COMMANDS)
    public void receiveCommand(ConsumerRecord<String, String> record) {
        inbox.once(record, DeliveryCommand.class, command -> {
            switch (command) {
                case AssignDriver c -> {
                    // It can exist already: then the order was cancelled first.
                    if (deliveries.lock(c.orderId()).isEmpty()) {
                        deliveries.save(new Delivery(c));
                    }
                }
                case ReleaseDriver c -> release(c.orderId());
            }
        });
    }

    private void release(UUID orderId) {
        var delivery = deliveries.lock(orderId).orElseGet(() -> deliveries.save(Delivery.neverNeeded(orderId)));
        if (delivery.status() == Status.PICKED_UP || delivery.status() == Status.DELIVERED) {
            throw new IllegalArgumentException("Order " + orderId + " is on the road. It can't be cancelled any more.");
        }
        delivery.moveTo(Status.RELEASED);
        drivers.free(orderId);
        outbox.add(Topics.ORDER_REPLIES, new DriverReleased(orderId));
    }

    @KafkaListener(topics = Topics.RESTAURANT_EVENTS)
    public void receiveEvent(ConsumerRecord<String, String> record) {
        inbox.once(record, RestaurantEvent.class, event -> {
            switch (event) {
                case FoodReady e -> deliveries.lock(e.orderId()).ifPresent(Delivery::foodIsReady);
                case MenuChanged e -> { } // for search-service
            }
        });
    }

    // What the clock says

    /** Where to search, or empty when nothing is due any more. */
    @Transactional(readOnly = true)
    public Optional<Location> searchAround(UUID orderId) {
        return deliveries.findById(orderId).filter(d -> d.isDue(Instant.now())).map(Delivery::pickup);
    }

    /**
     * Called when a search or an offer is due. Checks again, because something may have happened in the meantime.
     *
     * @param nearest drivers near the restaurant, nearest first. They may have moved or taken a job by now: only the
     *                claim in our own database decides who gets this one.
     */
    public void continueSearch(UUID orderId, List<UUID> nearest) {
        var delivery = deliveries.lock(orderId).orElseThrow();
        if (!delivery.isDue(Instant.now())) {
            return;
        }
        if (delivery.status() == Status.OFFERED) {
            drivers.free(orderId); // no answer in time
        }
        // A few candidates, because another order may take the first one between our question and our claim.
        for (var driverId : drivers.free(orderId, nearest, 5)) {
            if (drivers.claim(driverId, orderId)) {
                drivers.rememberOffer(orderId, driverId);
                delivery.offerTo(driverId, Instant.now().plus(offerTime));
                return;
            }
        }
        delivery.searchFrom(Instant.now().plus(SEARCH_AGAIN));
    }

    // What the driver does. Doing the same thing twice is fine: a phone repeats a request when the answer gets lost.

    public void accept(UUID driverId, UUID orderId) {
        var delivery = own(driverId, orderId);
        if (delivery.status() != Status.OFFERED) {
            return;
        }
        if (!drivers.startJob(driverId, orderId)) {
            throw new IllegalStateException("Driver " + driverId + " and order " + orderId + " do not agree");
        }
        delivery.moveTo(Status.ASSIGNED);
        var name = drivers.find(driverId).orElseThrow().name();
        outbox.add(Topics.ORDER_REPLIES, new DriverAssigned(orderId, driverId, name));
    }

    public void decline(UUID driverId, UUID orderId) {
        var delivery = own(driverId, orderId);
        if (delivery.status() != Status.OFFERED) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_ACCEPTED", "You have already accepted this job.");
        }
        drivers.free(orderId);
        delivery.searchFrom(Instant.now()); // SearchClock asks the next one in a moment
    }

    public void pickUp(UUID driverId, UUID orderId) {
        var delivery = own(driverId, orderId);
        switch (delivery.status()) {
            case OFFERED -> throw notAccepted();
            case ASSIGNED -> {
                if (!delivery.foodReady()) {
                    throw new ApiException(HttpStatus.CONFLICT, "FOOD_NOT_READY", "The food is not ready yet.");
                }
                delivery.moveTo(Status.PICKED_UP);
                outbox.add(Topics.DELIVERY_EVENTS, new OrderPickedUp(orderId, Instant.now()));
            }
            default -> { }
        }
    }

    public void deliver(UUID driverId, UUID orderId) {
        var delivery = own(driverId, orderId);
        switch (delivery.status()) {
            case OFFERED -> throw notAccepted();
            case ASSIGNED -> throw new ApiException(HttpStatus.CONFLICT, "NOT_PICKED_UP", "Collect the food first.");
            case PICKED_UP -> {
                delivery.moveTo(Status.DELIVERED);
                drivers.free(orderId);
                outbox.add(Topics.DELIVERY_EVENTS, new DeliveryCompleted(orderId, Instant.now()));
            }
            default -> { }
        }
    }

    /** The delivery, if this driver has it. A cancelled or expired offer is gone, also for someone who just pressed "accept". */
    private Delivery own(UUID driverId, UUID orderId) {
        return deliveries.lock(orderId)
                .filter(d -> driverId.equals(d.driverId()) && d.status() != Status.RELEASED)
                .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "OFFER_GONE", "This job is not yours any more."));
    }

    private static ApiException notAccepted() {
        return new ApiException(HttpStatus.CONFLICT, "NOT_ACCEPTED", "Accept the job first.");
    }
}
