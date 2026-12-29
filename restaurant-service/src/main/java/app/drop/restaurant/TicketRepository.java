package app.drop.restaurant;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface TicketRepository extends JpaRepository<Ticket, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM Ticket t WHERE t.orderId = :orderId")
    Optional<Ticket> lock(UUID orderId);

    @Query("""
            SELECT DISTINCT t FROM Ticket t LEFT JOIN FETCH t.items
            WHERE t.restaurantId = :restaurantId AND t.status IN :statuses ORDER BY t.receivedAt""")
    List<Ticket> board(UUID restaurantId, Collection<Ticket.Status> statuses);
}
