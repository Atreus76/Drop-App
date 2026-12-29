package app.drop.payment;

import java.util.UUID;

/**
 * The company that moves the money. Every call carries an idempotency key: asking again with the same key
 * gives the first answer again and never moves money twice.
 */
interface CardProvider {

    /** Puts the amount on hold. */
    Result hold(UUID orderId, long amount, String paymentMethod, String idempotencyKey) throws NoClearAnswer;

    /** Takes the money that is on hold. */
    Result charge(UUID orderId, String providerId, long amount, String idempotencyKey) throws NoClearAnswer;

    /** Gives up the hold. Also fine when the hold is already gone. */
    void release(UUID orderId, String providerId, long amount, String idempotencyKey) throws NoClearAnswer;

    /** A clear answer: yes with the provider's ID, or no with a reason that the customer may read. */
    record Result(String providerId, String declineReason) {

        static Result yes(String providerId) {
            return new Result(providerId, null);
        }

        static Result no(String reason) {
            return new Result(null, reason);
        }

        boolean isYes() {
            return declineReason == null;
        }
    }

    /** Timeout, lost connection or an error on their side. The money may or may not have moved, so ask again. */
    class NoClearAnswer extends Exception {

        private final boolean newKeyIsSafe;

        NoClearAnswer(Throwable cause) {
            this(cause, false);
        }

        /** @param newKeyIsSafe true only when we know that nothing happened and that the old key is used up */
        NoClearAnswer(Throwable cause, boolean newKeyIsSafe) {
            super(cause.toString(), cause);
            this.newKeyIsSafe = newKeyIsSafe;
        }

        boolean newKeyIsSafe() {
            return newKeyIsSafe;
        }
    }
}
