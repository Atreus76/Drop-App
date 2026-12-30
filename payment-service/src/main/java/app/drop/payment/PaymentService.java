package app.drop.payment;

import app.drop.messages.OrderReply;
import app.drop.messages.OrderReply.AuthorizationCancelled;
import app.drop.messages.OrderReply.CaptureFailed;
import app.drop.messages.OrderReply.PaymentAuthorized;
import app.drop.messages.OrderReply.PaymentCaptured;
import app.drop.messages.OrderReply.PaymentDeclined;
import app.drop.messages.PaymentCommand;
import app.drop.messages.PaymentCommand.AuthorizePayment;
import app.drop.messages.PaymentCommand.CancelAuthorization;
import app.drop.messages.PaymentCommand.CapturePayment;
import app.drop.messages.Topics;
import app.drop.payment.CardConfig.StripeProperties;
import app.drop.payment.CardProvider.NoClearAnswer;
import app.drop.payment.CardProvider.Result;
import app.drop.payment.Payment.Status;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Decides what happens to the money. It only touches the database: a command writes down what to ask the provider,
 * {@link PaymentWorker} asks, and the answer comes back here. No transaction is ever open while we wait for the provider.
 */
@Service
class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);
    private final PaymentRepository payments;
    private final Outbox outbox;
    private final Inbox inbox;
    private final Traces traces;
    private final Duration oneTry;
    private final Duration retryDelay;

    PaymentService(PaymentRepository payments, Outbox outbox, Inbox inbox, Traces traces, StripeProperties provider,
                   @Value("${drop.payment.retry-delay}") Duration retryDelay) {
        this.payments = payments;
        this.outbox = outbox;
        this.inbox = inbox;
        this.traces = traces;
        this.retryDelay = retryDelay;
        // One try makes at most two calls. It must be over before the next one starts.
        this.oneTry = provider.connectTimeout().plus(provider.readTimeout()).multipliedBy(2).plusSeconds(5);
    }

    @KafkaListener(topics = Topics.PAYMENT_COMMANDS)
    @Transactional
    public void receive(ConsumerRecord<String, String> record) {
        inbox.once(record, PaymentCommand.class, this::handle);
    }

    private void handle(PaymentCommand command) {
        switch (command) {
            case AuthorizePayment c -> hold(c);
            case CapturePayment c -> charge(c.orderId());
            case CancelAuthorization c -> release(c.orderId());
        }
    }

    private void hold(AuthorizePayment c) {
        var known = payments.lock(c.orderId());
        if (known.isEmpty()) {
            payments.save(new Payment(c.orderId(), c.attempt(), c.amount(), c.paymentMethod())).askedBy(traces.current());
        } else if (known.get().status() == Status.DECLINED && c.attempt() > known.get().attempt()) {
            known.get().hold(c.attempt(), c.paymentMethod());
            known.get().askedBy(traces.current());
        }
        // Otherwise it is an old command, or the order was already cancelled.
    }

    private void charge(UUID orderId) {
        var payment = payments.lock(orderId).orElseThrow(() -> new IllegalArgumentException("No payment for " + orderId));
        switch (payment.status()) {
            case HELD -> {
                payment.charge();
                payment.askedBy(traces.current());
            }
            case CHARGING -> { } // the answer will follow
            case CHARGED -> reply(new PaymentCaptured(orderId));
            default -> reply(new CaptureFailed(orderId, "There is no money on hold."));
        }
    }

    private void release(UUID orderId) {
        var payment = payments.lock(orderId).orElseGet(() -> payments.save(Payment.neverNeeded(orderId)));
        switch (payment.status()) {
            case HOLDING -> payment.releaseWhenKnown();
            case HELD, CHARGE_FAILED -> {
                payment.release();
                payment.askedBy(traces.current());
            }
            case DECLINED, RELEASED -> {
                payment.settle(Status.RELEASED);
                reply(new AuthorizationCancelled(orderId));
            }
            case RELEASING -> { } // the answer will follow
            case CHARGING, CHARGED ->
                    throw new IllegalArgumentException("Order " + orderId + " is charged. Only a refund can undo that.");
        }
    }

    /** Takes the payments whose time has come. */
    @Transactional
    public List<Payment> takeDue(int limit) {
        var due = payments.lockDue(limit);
        due.forEach(p -> p.startTry(Instant.now().plus(oneTry)));
        return due;
    }

    /** @param asked the payment as it was when the provider was asked */
    @Transactional
    public void answered(Payment asked, Result result) {
        var payment = payments.lock(asked.orderId()).orElseThrow();
        if (payment.status() != asked.status() || payment.attempt() != asked.attempt()) {
            return; // another try was faster and has done all this
        }
        var orderId = payment.orderId();
        switch (payment.status()) {
            case HOLDING -> {
                if (result.isYes()) {
                    payment.held(result.providerId());
                    if (payment.cancelRequested()) {
                        payment.release();
                    } else {
                        reply(new PaymentAuthorized(orderId, payment.attempt()));
                    }
                } else if (payment.cancelRequested()) {
                    payment.settle(Status.RELEASED);
                    reply(new AuthorizationCancelled(orderId));
                } else {
                    payment.settle(Status.DECLINED);
                    reply(new PaymentDeclined(orderId, payment.attempt(), result.declineReason()));
                }
            }
            case CHARGING -> {
                payment.settle(result.isYes() ? Status.CHARGED : Status.CHARGE_FAILED);
                reply(result.isYes() ? new PaymentCaptured(orderId) : new CaptureFailed(orderId, result.declineReason()));
            }
            case RELEASING -> {
                payment.settle(Status.RELEASED);
                reply(new AuthorizationCancelled(orderId));
            }
            default -> throw new IllegalStateException("Nobody asked about " + payment.status());
        }
    }

    /** Not knowing is not a failure: wait 1, 2, 4 ... up to 64 times the delay and ask the same question again. */
    @Transactional
    public void noClearAnswer(Payment asked, Exception e) {
        var payment = payments.lock(asked.orderId()).orElseThrow();
        if (payment.status() != asked.status() || payment.attempt() != asked.attempt()) {
            return;
        }
        var wait = retryDelay.multipliedBy(1L << Math.min(payment.tries() - 1, 6));
        payment.tryAgainAt(Instant.now().plus(wait));
        if (e instanceof NoClearAnswer answer && answer.newKeyIsSafe()) {
            payment.useNewKey();
        }
        if (payment.tries() >= 5) {
            log.error("ALERT: {} for order {} has no clear answer after {} tries: {}",
                    payment.status(), payment.orderId(), payment.tries(), e.toString());
        } else {
            log.warn("{} for order {} has no clear answer, asking again in {}: {}",
                    payment.status(), payment.orderId(), wait, e.toString());
        }
    }

    private void reply(OrderReply reply) {
        outbox.add(Topics.ORDER_REPLIES, reply);
    }
}
