package app.drop.payment;

import app.drop.payment.CardProvider.NoClearAnswer;
import app.drop.payment.CardProvider.Result;
import jakarta.annotation.PreDestroy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;

/** Asks the card provider, a limited number of payments at a time. */
@Component
class PaymentWorker {

    private static final int MAX = 16;

    private final PaymentService payments;
    private final CardProvider provider;
    private final Traces traces;
    private final ExecutorService threads = Executors.newFixedThreadPool(MAX);
    private final Semaphore free = new Semaphore(MAX);

    PaymentWorker(PaymentService payments, CardProvider provider, Traces traces) {
        this.payments = payments;
        this.provider = provider;
        this.traces = traces;
    }

    @Scheduled(fixedDelay = 100)
    void askForAllThatAreDue() {
        var limit = free.availablePermits(); // only this method takes permits, so they stay available
        if (limit == 0) {
            return;
        }
        for (var payment : payments.takeDue(limit)) {
            free.acquireUninterruptibly();
            threads.submit(() -> {
                try {
                    traces.goOn(payment.trace(), "ask card provider", payment.orderId(), () -> ask(payment));
                } finally {
                    free.release();
                }
            });
        }
    }

    private void ask(Payment p) {
        try {
            var result = switch (p.status()) {
                case HOLDING -> provider.hold(p.orderId(), p.amount(), p.paymentMethod(), p.idempotencyKey());
                case CHARGING -> provider.charge(p.orderId(), p.providerId(), p.amount(), p.idempotencyKey());
                case RELEASING -> {
                    provider.release(p.orderId(), p.providerId(), p.amount(), p.idempotencyKey());
                    yield Result.yes(p.providerId());
                }
                default -> throw new IllegalStateException("Nothing to ask for " + p.status());
            };
            payments.answered(p, result);
        } catch (NoClearAnswer | RuntimeException e) {
            payments.noClearAnswer(p, e);
        }
    }

    @PreDestroy
    void stop() {
        threads.close();
    }
}
