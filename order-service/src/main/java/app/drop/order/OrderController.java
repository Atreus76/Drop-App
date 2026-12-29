package app.drop.order;

import app.drop.messages.Location;
import app.drop.order.OrderService.Basket;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/orders")
class OrderController {

    private static final int MAX_QUANTITY = 99;

    private final OrderService orders;
    private final OrderSaga saga;

    OrderController(OrderService orders, OrderSaga saga) {
        this.orders = orders;
        this.saga = saga;
    }

    @PostMapping
    ResponseEntity<OrderView> place(@Valid @RequestBody NewOrder request, @AuthenticationPrincipal Jwt user,
                                    @RequestHeader(name = "Idempotency-Key", required = false) UUID key) {
        var order = orders.place(userId(user), request.toBasket(), key);
        return ResponseEntity.created(URI.create("/api/orders/" + order.id())).body(OrderView.of(order));
    }

    @GetMapping
    List<OrderSummary> mine(@AuthenticationPrincipal Jwt user) {
        return orders.latest(userId(user)).stream().map(OrderSummary::of).toList();
    }

    @GetMapping("/{orderId}")
    OrderView one(@PathVariable UUID orderId, @AuthenticationPrincipal Jwt user) {
        return OrderView.of(orders.find(userId(user), orderId));
    }

    /** Answers before the money is on hold; the order shows the result. After a decline, call it again. */
    @PostMapping("/{orderId}/payment")
    @ResponseStatus(HttpStatus.ACCEPTED)
    OrderView pay(@PathVariable UUID orderId, @Valid @RequestBody NewPayment payment, @AuthenticationPrincipal Jwt user) {
        saga.pay(userId(user), orderId, payment.paymentMethod());
        return one(orderId, user);
    }

    @PostMapping("/{orderId}/cancel")
    OrderView cancel(@PathVariable UUID orderId, @AuthenticationPrincipal Jwt user) {
        saga.cancel(userId(user), orderId);
        return one(orderId, user);
    }

    private static UUID userId(Jwt user) {
        return UUID.fromString(user.getSubject());
    }

    record NewOrder(@NotNull UUID restaurantId,
                    @NotEmpty @Size(max = 50) List<@NotNull @Valid NewLine> items,
                    @NotNull @Size(max = 300) @Pattern(regexp = Text.VISIBLE, message = Text.VISIBLE_MESSAGE)
                    @Pattern(regexp = Text.STORABLE, message = Text.STORABLE_MESSAGE) String deliveryAddress,
                    @Size(max = 300) @Pattern(regexp = Text.STORABLE, message = Text.STORABLE_MESSAGE) String driverNote,
                    Long expectedTotal) {

        /** The same dish sent twice becomes one line. */
        Basket toBasket() {
            var quantities = new LinkedHashMap<UUID, Integer>();
            items.forEach(i -> quantities.merge(i.menuItemId(), i.quantity(), Integer::sum));
            if (quantities.values().stream().anyMatch(q -> q > MAX_QUANTITY)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED",
                        "You can order at most " + MAX_QUANTITY + " of one dish.");
            }
            var note = Text.trim(driverNote);
            return new Basket(restaurantId, quantities, Text.trim(deliveryAddress),
                    note == null || note.isEmpty() ? null : note, expectedTotal);
        }
    }

    /** An ID like pm_123 that the card provider gives for a card. The pattern keeps real card numbers out. */
    record NewPayment(@NotNull @Pattern(regexp = "pm_\\w{1,100}", message = "must be a card ID such as pm_card_visa")
                      String paymentMethod) {
    }

    record NewLine(@NotNull UUID menuItemId, @NotNull @Min(1) @Max(MAX_QUANTITY) Integer quantity) {
    }

    record LineView(UUID menuItemId, String name, long unitPrice, int quantity, long lineTotal) {
    }

    record OrderView(UUID id, long number, OrderStatus status, UUID restaurantId, String restaurantName,
                     List<LineView> items, long foodTotal, long deliveryFee, long total,
                     String deliveryAddress, String driverNote, Instant placedAt,
                     PaymentState paymentState, String paymentMessage, CancelReason cancelReason,
                     Instant deadline, boolean canCancel,
                     String driverName, Instant pickedUpAt, Instant deliveredAt,
                     Location pickup, Location dropoff) {

        static OrderView of(Order o) {
            return new OrderView(o.id(), o.number(), o.status(), o.restaurantId(), o.restaurantName(),
                    o.lines().stream()
                            .map(l -> new LineView(l.menuItemId(), l.name(), l.unitPrice(), l.quantity(), l.total()))
                            .toList(),
                    o.foodTotal(), o.deliveryFee(), o.total(), o.deliveryAddress(), o.driverNote(), o.placedAt(),
                    o.paymentState(), o.paymentMessage(), o.cancelReason(), o.deadline(), o.status().customerCanCancel(),
                    o.driverName(), o.pickedUpAt(), o.deliveredAt(), o.pickup(), o.dropoff());
        }
    }

    record OrderSummary(UUID id, long number, OrderStatus status, String restaurantName, long total, Instant placedAt,
                        Instant pickedUpAt) {
        static OrderSummary of(Order o) {
            return new OrderSummary(o.id(), o.number(), o.status(), o.restaurantName(), o.total(), o.placedAt(), o.pickedUpAt());
        }
    }
}
