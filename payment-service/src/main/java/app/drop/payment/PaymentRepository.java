package app.drop.payment;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface PaymentRepository extends JpaRepository<Payment, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM Payment p WHERE p.orderId = :orderId")
    Optional<Payment> lock(UUID orderId);

    /** SKIP LOCKED: two copies of this service share the work instead of waiting for each other. */
    @Query(nativeQuery = true, value = """
            SELECT * FROM payment WHERE next_try_at <= now()
            ORDER BY next_try_at LIMIT :limit FOR UPDATE SKIP LOCKED""")
    List<Payment> lockDue(int limit);
}
