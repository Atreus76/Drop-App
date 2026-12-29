package app.drop.restaurant;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/restaurants/{restaurantId}/tickets")
class TicketController {

    private final TicketService tickets;

    TicketController(TicketService tickets) {
        this.tickets = tickets;
    }

    @GetMapping
    List<TicketView> board(@PathVariable UUID restaurantId, @AuthenticationPrincipal Jwt user) {
        return tickets.board(restaurantId, userId(user)).stream().map(TicketView::of).toList();
    }

    @PostMapping("/{orderId}/accept")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void accept(@PathVariable UUID restaurantId, @PathVariable UUID orderId, @AuthenticationPrincipal Jwt user) {
        tickets.accept(restaurantId, orderId, userId(user));
    }

    @PostMapping("/{orderId}/reject")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void reject(@PathVariable UUID restaurantId, @PathVariable UUID orderId, @AuthenticationPrincipal Jwt user) {
        tickets.reject(restaurantId, orderId, userId(user));
    }

    @PostMapping("/{orderId}/ready")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void ready(@PathVariable UUID restaurantId, @PathVariable UUID orderId, @AuthenticationPrincipal Jwt user) {
        tickets.ready(restaurantId, orderId, userId(user));
    }

    private static UUID userId(Jwt user) {
        return UUID.fromString(user.getSubject());
    }

    record TicketView(UUID orderId, long orderNumber, Ticket.Status status, List<Ticket.Item> items,
                      String driverName, Instant answerBy, Instant changedAt) {
        static TicketView of(Ticket t) {
            return new TicketView(t.orderId(), t.orderNumber(), t.status(), t.items(), t.driverName(), t.answerBy(), t.changedAt());
        }
    }
}
