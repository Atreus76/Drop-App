package app.drop.delivery;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.UUID;

/** Continues every search whose time has come. The times are in the database, so a restart loses none. */
@Component
class SearchClock {

    private static final Logger log = LoggerFactory.getLogger(SearchClock.class);
    private static final int NEAREST = 100;
    private static final int EVERYONE = 5000;

    private final DeliveryRepository deliveries;
    private final DeliveryService service;
    private final TrackingClient tracking;
    private final Drivers drivers;

    SearchClock(DeliveryRepository deliveries, DeliveryService service, TrackingClient tracking, Drivers drivers) {
        this.deliveries = deliveries;
        this.service = service;
        this.tracking = tracking;
        this.drivers = drivers;
    }

    @Scheduled(fixedDelay = 200)
    void look() {
        for (var orderId : deliveries.findDue(Instant.now(), Limit.of(100))) {
            try {
                search(orderId);
            } catch (RuntimeException e) {
                log.error("ALERT: could not search a driver for order {}", orderId, e); // the others still get their turn
            }
        }
    }

    /** Asks tracking-service between two transactions, so that no lock or connection is held while we wait. */
    private void search(UUID orderId) {
        service.searchAround(orderId).ifPresent(restaurant -> {
            var nearest = tracking.nearestDrivers(restaurant, NEAREST);
            if (!nearest.isEmpty() && !drivers.isAnyoneFree(orderId, nearest)) {
                // Tracking does not know who is busy. In a rush, the nearest may all be waiting for food already.
                nearest = tracking.nearestDrivers(restaurant, EVERYONE);
            }
            service.continueSearch(orderId, nearest);
        });
    }
}
