package app.drop.order;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
class OrderService {

    private final OrderRepository orders;
    private final MenuClient menus;
    private final DropProperties properties;

    OrderService(OrderRepository orders, MenuClient menus, DropProperties properties) {
        this.orders = orders;
        this.menus = menus;
        this.properties = properties;
    }

    /** What the customer asked for: which dishes and how many. Prices never come from the customer. */
    record Basket(UUID restaurantId, Map<UUID, Integer> quantities, String deliveryAddress, String driverNote,
                  Long expectedTotal) {

        Basket {
            quantities = new LinkedHashMap<>(quantities);
        }
    }

    /**
     * Not transactional on purpose: no database connection is held while we wait for restaurant-service.
     *
     * @param key when a customer sends the same key again, because the first answer got lost, they get the first
     *            order again and not a second one. May be null.
     */
    Order place(UUID customerId, Basket basket, UUID key) {
        var first = placedWith(customerId, key);
        if (first.isPresent()) {
            return sameAs(basket, first.get());
        }
        var menu = menus.menuOf(basket.restaurantId()).orElseThrow(() -> new ApiException(
                HttpStatus.UNPROCESSABLE_CONTENT, "RESTAURANT_NOT_FOUND", "There is no such restaurant."));

        var order = new Order(customerId, menu.restaurant().id(), menu.restaurant().name(), menu.restaurant().location(),
                copyFromMenu(menu, basket.quantities()), properties.deliveryFee(),
                basket.deliveryAddress(), basket.driverNote(), key,
                properties.deadlines().payment());

        if (basket.expectedTotal() != null && basket.expectedTotal() != order.total()) {
            throw new ApiException(HttpStatus.CONFLICT, "PRICE_CHANGED",
                    "The menu changed while you were ordering. Please check the new total.");
        }
        try {
            return orders.save(order);
        } catch (DataIntegrityViolationException e) {
            // Both requests arrived at the same moment. The database let only one through.
            return sameAs(basket, placedWith(customerId, key).orElseThrow(() -> e));
        }
    }

    /** A known key with a different basket: the customer changed something after an answer got lost. Never guess. */
    private static Order sameAs(Basket basket, Order first) {
        var quantities = first.lines().stream().collect(Collectors.toMap(OrderLine::menuItemId, OrderLine::quantity));
        if (first.restaurantId().equals(basket.restaurantId()) && quantities.equals(basket.quantities())
                && first.deliveryAddress().equals(basket.deliveryAddress())
                && Objects.equals(first.driverNote(), basket.driverNote())) {
            return first;
        }
        var e = new ApiException(HttpStatus.CONFLICT, "ORDER_ALREADY_PLACED",
                "Your first try did go through, so this order was already placed, without your latest changes.");
        e.getBody().setProperty("orderId", first.id());
        throw e;
    }

    private Optional<Order> placedWith(UUID customerId, UUID key) {
        return key == null ? Optional.empty() : orders.findByCustomerIdAndIdempotencyKey(customerId, key);
    }

    @Transactional(readOnly = true)
    public Order find(UUID customerId, UUID orderId) {
        return orders.findByIdAndCustomerId(orderId, customerId).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "You have no such order."));
    }

    /** The 50 newest orders, without their lines. */
    @Transactional(readOnly = true)
    public List<Order> latest(UUID customerId) {
        return orders.findTop50ByCustomerIdOrderByPlacedAtDesc(customerId);
    }

    private static List<OrderLine> copyFromMenu(Menu menu, Map<UUID, Integer> quantities) {
        var items = menu.items().stream().collect(Collectors.toMap(Menu.Item::id, i -> i));
        return quantities.entrySet().stream().map(wanted -> {
            var item = items.get(wanted.getKey());
            if (item == null) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "ITEM_NOT_ON_MENU",
                        "A dish in your basket is not on this restaurant's menu.");
            }
            if (!item.available()) {
                throw new ApiException(HttpStatus.CONFLICT, "ITEM_UNAVAILABLE", item.name() + " is not on sale right now.");
            }
            return new OrderLine(item.id(), item.name(), item.price(), wanted.getValue());
        }).toList();
    }
}
