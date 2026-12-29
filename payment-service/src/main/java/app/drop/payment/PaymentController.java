package app.drop.payment;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** For admins, and for tests that count charges. */
@RestController
class PaymentController {

    private final PaymentRepository payments;
    private final CardProvider provider;

    PaymentController(PaymentRepository payments, CardProvider provider) {
        this.payments = payments;
        this.provider = provider;
    }

    @GetMapping("/api/payments/{orderId}")
    PaymentView one(@PathVariable UUID orderId) {
        var p = payments.findById(orderId).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "PAYMENT_NOT_FOUND", "There is no payment for this order."));
        return new PaymentView(p.orderId(), p.status(), p.amount(), p.attempt(), p.tries(), p.providerId(),
                provider instanceof SimulatedCards cards ? cards.operations(orderId) : null);
    }

    /** @param simulatedOperations what the simulated provider really did, or null with Stripe */
    record PaymentView(UUID orderId, Payment.Status status, long amount, int attempt, int tries, String providerId,
                       List<SimulatedCards.Operation> simulatedOperations) {
    }
}
