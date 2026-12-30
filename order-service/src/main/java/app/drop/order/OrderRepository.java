package app.drop.order;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface OrderRepository extends JpaRepository<Order, UUID> {

    /** Every step of the saga starts with this lock, so two things that happen at once are handled one after the other. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM Order o WHERE o.id = :id")
    Optional<Order> lock(UUID id);

    @Query("SELECT o.id FROM Order o WHERE o.deadline <= :now ORDER BY o.deadline")
    List<UUID> findOverdue(Instant now, Limit limit);

    /**
     * Orders that have waited too long: for an answer, for a deadline that nobody acted on, or for people.
     * A waiting restaurant or driver search is not here: their deadlines end that.
     */
    @Query("""
            SELECT o FROM Order o WHERE o.status NOT IN (app.drop.order.OrderStatus.DELIVERED, app.drop.order.OrderStatus.CANCELLED)
              AND (o.deadline < :answerBefore
                OR o.stepSince < :answerBefore AND (
                       o.status IN (app.drop.order.OrderStatus.CHARGING, app.drop.order.OrderStatus.CANCELLING)
                    OR o.status = app.drop.order.OrderStatus.PENDING_PAYMENT AND o.paymentState = app.drop.order.PaymentState.HOLDING
                    OR o.status = app.drop.order.OrderStatus.CONFIRMED AND o.cookingSince IS NULL)
                OR o.stepSince < :workBefore AND o.status = app.drop.order.OrderStatus.CONFIRMED)
            ORDER BY o.stepSince""")
    List<Order> findStuck(Instant answerBefore, Instant workBefore, Limit limit);

    @EntityGraph(attributePaths = "lines")
    Optional<Order> findByIdAndCustomerId(UUID id, UUID customerId);

    @EntityGraph(attributePaths = "lines")
    Optional<Order> findByCustomerIdAndIdempotencyKey(UUID customerId, UUID idempotencyKey);

    List<Order> findTop50ByCustomerIdOrderByPlacedAtDesc(UUID customerId);
}
