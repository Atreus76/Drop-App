package app.drop.payment;

import com.stripe.StripeClient;
import com.stripe.exception.CardException;
import com.stripe.exception.InvalidRequestException;
import com.stripe.exception.StripeException;
import com.stripe.model.PaymentIntent;
import com.stripe.net.RequestOptions;
import com.stripe.param.PaymentIntentCancelParams;
import com.stripe.param.PaymentIntentCaptureParams;
import com.stripe.param.PaymentIntentCreateParams;
import com.stripe.param.PaymentIntentCreateParams.CaptureMethod;

import java.time.Duration;
import java.util.UUID;

/** Stripe: a hold is a PaymentIntent that is confirmed now and captured later. */
class StripeCards implements CardProvider {

    private final StripeClient stripe;

    StripeCards(String secretKey, String apiBase, Duration connectTimeout, Duration readTimeout) {
        this.stripe = StripeClient.builder()
                .setApiKey(secretKey)
                .setApiBase(apiBase)
                .setConnectTimeout((int) connectTimeout.toMillis())
                .setReadTimeout((int) readTimeout.toMillis())
                .setMaxNetworkRetries(0) // PaymentWorker asks again, also after a restart
                .build();
    }

    @Override
    public Result hold(UUID orderId, long amount, String paymentMethod, String key) throws NoClearAnswer {
        var params = PaymentIntentCreateParams.builder()
                .setAmount(amount) // Stripe counts đồng in whole units too
                .setCurrency("vnd")
                .setPaymentMethod(paymentMethod)
                .addAllowedPaymentMethodType(PaymentIntentCreateParams.AllowedPaymentMethodType.CARD)
                .setCaptureMethod(CaptureMethod.MANUAL)
                .setConfirm(true)
                // The customer is not there to answer a question from the bank, so a card that asks one is declined.
                .setErrorOnRequiresAction(true)
                .putMetadata("order_id", orderId.toString())
                .build();
        try {
            return Result.yes(stripe.v1().paymentIntents().create(params, options(key)).getId());
        } catch (CardException e) {
            return Result.no(e.getUserMessage() != null ? e.getUserMessage() : "Your card was declined.");
        } catch (InvalidRequestException e) {
            if (isRepeatable(e)) throw new NoClearAnswer(e);
            return Result.no("This card can't be used.");
        } catch (StripeException e) {
            throw new NoClearAnswer(e);
        }
    }

    @Override
    public Result charge(UUID orderId, String id, long amount, String key) throws NoClearAnswer {
        try {
            stripe.v1().paymentIntents().capture(id, PaymentIntentCaptureParams.builder().build(), options(key));
            return Result.yes(id);
        } catch (StripeException e) {
            if (!mayHaveSettled(e)) throw new NoClearAnswer(e);
            // Perhaps it was charged after all. The payment itself knows.
            return switch (find(id).getStatus()) {
                case "succeeded" -> Result.yes(id);
                case "canceled" -> Result.no("The hold on your card has expired.");
                default -> {
                    if (isServerError(e)) throw new NoClearAnswer(e, true);
                    yield Result.no("Your bank refused the charge.");
                }
            };
        }
    }

    @Override
    public void release(UUID orderId, String id, long amount, String key) throws NoClearAnswer {
        try {
            stripe.v1().paymentIntents().cancel(id, PaymentIntentCancelParams.builder().build(), options(key));
        } catch (StripeException e) {
            if (!mayHaveSettled(e)) throw new NoClearAnswer(e);
            if (!find(id).getStatus().equals("canceled")) throw new NoClearAnswer(e, isServerError(e));
        }
    }

    private PaymentIntent find(String id) throws NoClearAnswer {
        try {
            return stripe.v1().paymentIntents().retrieve(id);
        } catch (StripeException e) {
            throw new NoClearAnswer(e);
        }
    }

    /**
     * True for a refusal and for a server error. Stripe saves a server error with the key and repeats it for at least
     * a day, so asking again with that key would never help; looking at the payment does.
     */
    private static boolean mayHaveSettled(StripeException e) {
        return isServerError(e) || (e instanceof InvalidRequestException || e instanceof CardException) && !isRepeatable(e);
    }

    private static boolean isServerError(StripeException e) {
        return e.getStatusCode() != null && e.getStatusCode() >= 500;
    }

    /** 409: the first request with this key is still running. 429: too many requests. */
    private static boolean isRepeatable(StripeException e) {
        return e.getStatusCode() != null && (e.getStatusCode() == 409 || e.getStatusCode() == 429);
    }

    private static RequestOptions options(String idempotencyKey) {
        return RequestOptions.builder().setIdempotencyKey(idempotencyKey).build();
    }
}
