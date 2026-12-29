package app.drop.payment;

import app.drop.messages.Message;
import app.drop.messages.OrderReply.AuthorizationCancelled;
import app.drop.messages.OrderReply.CaptureFailed;
import app.drop.messages.OrderReply.PaymentAuthorized;
import app.drop.messages.OrderReply.PaymentCaptured;
import app.drop.messages.OrderReply.PaymentDeclined;
import app.drop.messages.PaymentCommand;
import app.drop.messages.PaymentCommand.AuthorizePayment;
import app.drop.messages.PaymentCommand.CancelAuthorization;
import app.drop.messages.PaymentCommand.CapturePayment;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(properties = "drop.payment.retry-delay=100ms")
@Import({Containers.class, SentMessages.class})
class PaymentTest {

    @Autowired
    PaymentService payments;
    @Autowired
    SimulatedCards cards;
    @Autowired
    SentMessages sent;

    private final UUID order = UUID.randomUUID();

    @Test
    void holdThenCharge() {
        command(hold(1, SimulatedCards.GOOD));
        expectReplies(new PaymentAuthorized(order, 1));
        expectMoney("HOLD");
        command(new CapturePayment(order));
        expectReplies(new PaymentAuthorized(order, 1), new PaymentCaptured(order));
        expectMoney("HOLD", "CHARGE");
    }

    @Test
    void aDuplicateChargeCommandChargesOnce() {
        command(hold(1, SimulatedCards.GOOD));
        expectReplies(new PaymentAuthorized(order, 1));
        var duplicate = sent.record(new CapturePayment(order), UUID.randomUUID());
        payments.receive(duplicate);
        payments.receive(duplicate);
        expectReplies(new PaymentAuthorized(order, 1), new PaymentCaptured(order));
        expectMoney("HOLD", "CHARGE");
    }

    @Test
    void aTimeoutIsAskedAgainAndMovesMoneyOnce() {
        command(hold(1, SimulatedCards.CHARGE_TIMES_OUT));
        expectReplies(new PaymentAuthorized(order, 1));
        command(new CapturePayment(order));
        expectReplies(new PaymentAuthorized(order, 1), new PaymentCaptured(order));
        expectMoney("HOLD", "CHARGE");
    }

    @Test
    void aSecondCardAfterADecline() {
        command(hold(1, SimulatedCards.DECLINED));
        expectReplies(new PaymentDeclined(order, 1, "Your card was declined."));
        command(hold(2, SimulatedCards.GOOD));
        expectReplies(new PaymentDeclined(order, 1, "Your card was declined."), new PaymentAuthorized(order, 2));
        expectMoney("DECLINE", "HOLD");
    }

    @Test
    void aCancelDuringAnUnclearHoldReleasesItOnceItIsKnown() {
        command(hold(1, SimulatedCards.HOLD_TIMES_OUT));
        command(new CancelAuthorization(order));
        expectReplies(new AuthorizationCancelled(order));
        expectMoney("HOLD", "RELEASE");
    }

    @Test
    void cancelIsSafeToRepeatAndSafeWithNothingToUndo() {
        command(new CancelAuthorization(order));
        command(new CancelAuthorization(order));
        command(hold(1, SimulatedCards.GOOD)); // came too late: no hold
        expectReplies(new AuthorizationCancelled(order), new AuthorizationCancelled(order));
        expectMoney();
    }

    @Test
    void aRefusedChargeIsReportedAndTheHoldReleased() {
        command(hold(1, SimulatedCards.CHARGE_FAILS));
        expectReplies(new PaymentAuthorized(order, 1));
        command(new CapturePayment(order));
        expectReplies(new PaymentAuthorized(order, 1), new CaptureFailed(order, "Your bank refused the charge."));
        command(new CancelAuthorization(order));
        await().untilAsserted(() -> assertThat(sent.about(order)).contains(new AuthorizationCancelled(order)));
        expectMoney("HOLD", "RELEASE");
    }

    private AuthorizePayment hold(int attempt, String card) {
        return new AuthorizePayment(order, attempt, 145_000, card);
    }

    private void command(PaymentCommand command) {
        payments.receive(sent.record(command, UUID.randomUUID()));
    }

    private void expectReplies(Message... replies) {
        await().untilAsserted(() -> assertThat(sent.about(order)).containsExactly(replies));
    }

    private void expectMoney(String... kinds) {
        assertThat(cards.operations(order)).extracting(SimulatedCards.Operation::kind).containsExactly(kinds);
    }
}
