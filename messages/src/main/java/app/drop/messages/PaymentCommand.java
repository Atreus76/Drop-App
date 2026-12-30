package app.drop.messages;

import com.fasterxml.jackson.annotation.JsonSubTypes;

import java.util.UUID;

/** What order-service asks payment-service to do. */
@JsonSubTypes({
        @JsonSubTypes.Type(PaymentCommand.AuthorizePayment.class),
        @JsonSubTypes.Type(PaymentCommand.CapturePayment.class),
        @JsonSubTypes.Type(PaymentCommand.CancelAuthorization.class)})
public sealed interface PaymentCommand extends OrderMessage {

    /**
     * Hold the amount on the card.
     *
     * @param attempt       1 for the first card, 2 for the next one after a decline, and so on
     * @param amount        whole đồng
     * @param paymentMethod the card provider's ID for the card, never a card number
     */
    record AuthorizePayment(UUID orderId, int attempt, long amount, String paymentMethod) implements PaymentCommand {
    }

    /** Charge the money that is on hold. */
    record CapturePayment(UUID orderId) implements PaymentCommand {
    }

    /** Release the hold. Safe to repeat, and safe when there is no hold. */
    record CancelAuthorization(UUID orderId) implements PaymentCommand {
    }
}
