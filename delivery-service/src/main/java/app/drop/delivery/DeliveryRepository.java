package app.drop.delivery;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface DeliveryRepository extends JpaRepository<Delivery, UUID> {

    /** Always taken before a driver is changed. One fixed sequence of locks means no deadlocks. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT d FROM Delivery d WHERE d.orderId = :orderId")
    Optional<Delivery> lock(UUID orderId);

    @Query("SELECT d.orderId FROM Delivery d WHERE d.dueAt <= :now ORDER BY d.dueAt")
    List<UUID> findDue(Instant now, Limit limit);
}
