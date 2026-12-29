package app.drop.restaurant;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

interface RestaurantRepository extends JpaRepository<Restaurant, UUID> {

    List<Restaurant> findAllByOrderByName();

    List<Restaurant> findByOwnerIdOrderByName(UUID ownerId);
}
