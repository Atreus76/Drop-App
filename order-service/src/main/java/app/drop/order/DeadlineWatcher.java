package app.drop.order;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;

/** Finds orders whose deadline has passed. The deadlines are in the database, so a restart loses none. */
@Component
class DeadlineWatcher {

    private static final Logger log = LoggerFactory.getLogger(DeadlineWatcher.class);

    private final OrderRepository orders;
    private final OrderSaga saga;

    DeadlineWatcher(OrderRepository orders, OrderSaga saga) {
        this.orders = orders;
        this.saga = saga;
    }

    @Scheduled(fixedDelay = 500)
    void look() {
        for (var orderId : orders.findOverdue(Instant.now(), Limit.of(100))) {
            try {
                saga.timeOut(orderId);
            } catch (RuntimeException e) {
                log.error("ALERT: could not time out order {}", orderId, e); // the others still get their turn
            }
        }
    }
}
