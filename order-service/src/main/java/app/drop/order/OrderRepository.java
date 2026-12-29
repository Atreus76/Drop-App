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

    @EntityGraph(attributePaths = "lines")
    Optional<Order> findByIdAndCustomerId(UUID id, UUID customerId);

    @EntityGraph(attributePaths = "lines")
    Optional<Order> findByCustomerIdAndIdempotencyKey(UUID customerId, UUID idempotencyKey);

    List<Order> findTop50ByCustomerIdOrderByPlacedAtDesc(UUID customerId);
}
