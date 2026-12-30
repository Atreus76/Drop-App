package app.drop.order;

import app.drop.order.StuckOrders.StuckOrder;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/admin/orders")
class AdminController {

    private final StuckOrders stuck;
    private final OrderSaga saga;

    AdminController(StuckOrders stuck, OrderSaga saga) {
        this.stuck = stuck;
        this.saga = saga;
    }

    @GetMapping("/stuck")
    List<StuckOrder> stuck(@AuthenticationPrincipal Jwt user) {
        return stuck.list(user.getTokenValue());
    }

    @PostMapping("/{orderId}/resend")
    @ResponseStatus(HttpStatus.ACCEPTED)
    void resend(@PathVariable UUID orderId) {
        saga.sendAgain(orderId);
    }
}
