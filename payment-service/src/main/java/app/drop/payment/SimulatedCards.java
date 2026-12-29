package app.drop.payment;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

import java.net.SocketTimeoutException;
import java.util.List;
import java.util.UUID;

/**
 * Plays the card provider when there is no Stripe key. It keeps its own records, like a real provider, so tests can
 * check how often money really moved. Cards are chosen by ID; the first two are also real Stripe test cards.
 */
class SimulatedCards implements CardProvider {

    static final String GOOD = "pm_card_visa";
    static final String DECLINED = "pm_card_chargeDeclined";
    /** Moves the money, but the first answer gets lost. */
    static final String HOLD_TIMES_OUT = "pm_sim_holdTimesOut";
    static final String CHARGE_TIMES_OUT = "pm_sim_chargeTimesOut";
    /** The hold works and the charge is refused. */
    static final String CHARGE_FAILS = "pm_sim_chargeFails";

    private final JdbcClient db;

    SimulatedCards(JdbcClient db) {
        this.db = db;
    }

    @Override
    @Transactional(noRollbackFor = NoClearAnswer.class)
    public Result hold(UUID orderId, long amount, String card, String key) throws NoClearAnswer {
        if (!List.of(GOOD, HOLD_TIMES_OUT, CHARGE_TIMES_OUT, CHARGE_FAILS).contains(card)) {
            record(key, orderId, "DECLINE", amount);
            return Result.no("Your card was declined.");
        }
        var first = record(key, orderId, "HOLD", amount);
        loseAnswer(first && card.equals(HOLD_TIMES_OUT));
        // The card is part of the ID, so that charge() knows how to behave.
        return Result.yes("sim_" + card + "_" + orderId);
    }

    @Override
    @Transactional(noRollbackFor = NoClearAnswer.class)
    public Result charge(UUID orderId, String providerId, long amount, String key) throws NoClearAnswer {
        if (providerId.contains(CHARGE_FAILS)) {
            return Result.no("Your bank refused the charge.");
        }
        var first = record(key, orderId, "CHARGE", amount);
        loseAnswer(first && providerId.contains(CHARGE_TIMES_OUT));
        return Result.yes(providerId);
    }

    @Override
    @Transactional
    public void release(UUID orderId, String providerId, long amount, String key) {
        record(key, orderId, "RELEASE", amount);
    }

    List<Operation> operations(UUID orderId) {
        return db.sql("SELECT kind, amount FROM simulated_card_operation WHERE order_id = ? ORDER BY created_at")
                .param(orderId).query(Operation.class).list();
    }

    record Operation(String kind, long amount) {
    }

    /** @return false when this key was used before, so nothing happened now */
    private boolean record(String key, UUID orderId, String kind, long amount) {
        return db.sql("""
                        INSERT INTO simulated_card_operation (idempotency_key, order_id, kind, amount)
                        VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING""")
                .params(key, orderId, kind, amount).update() == 1;
    }

    private static void loseAnswer(boolean lose) throws NoClearAnswer {
        if (lose) {
            throw new NoClearAnswer(new SocketTimeoutException("simulated"));
        }
    }
}
