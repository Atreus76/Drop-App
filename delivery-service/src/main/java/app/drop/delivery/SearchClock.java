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

    private final DeliveryRepository deliveries;
    private final DeliveryService service;
    private final TrackingClient tracking;

    SearchClock(DeliveryRepository deliveries, DeliveryService service, TrackingClient tracking) {
        this.deliveries = deliveries;
        this.service = service;
        this.tracking = tracking;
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
        service.searchAround(orderId).ifPresent(restaurant ->
                service.continueSearch(orderId, tracking.nearestDrivers(restaurant)));
    }
}
