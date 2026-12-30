package app.drop.restaurant;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface RestaurantRepository extends JpaRepository<Restaurant, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM Restaurant r WHERE r.id = :id")
    Optional<Restaurant> lock(UUID id);

    @Query("SELECT r.id FROM Restaurant r")
    List<UUID> allIds();

    List<Restaurant> findAllByOrderByName();

    List<Restaurant> findByOwnerIdOrderByName(UUID ownerId);
}
