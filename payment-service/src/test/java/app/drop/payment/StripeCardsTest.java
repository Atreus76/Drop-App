package app.drop.payment;

import app.drop.payment.CardProvider.NoClearAnswer;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A small server gives answers in the shape of Stripe's. It has not been tried against Stripe itself. */
class StripeCardsTest {

    private static final UUID ORDER = UUID.randomUUID();
    private static final String HELD = "{\"id\": \"pi_1\", \"object\": \"payment_intent\", \"status\": \"requires_capture\"}";
    private static final String CHARGED = "{\"id\": \"pi_1\", \"object\": \"payment_intent\", \"status\": \"succeeded\"}";
    private static final String WRONG_STATE = """
            {"error": {"type": "invalid_request_error", "code": "payment_intent_unexpected_state", "message": "no"}}""";

    private static final String SERVER_ERROR = "{\"error\": {\"type\": \"api_error\", \"message\": \"oops\"}}";

    record Answer(int status, String body, long delay) {
    }

    record Request(String line, String key, String body) {
    }

    private final Queue<Answer> answers = new ConcurrentLinkedQueue<>();
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private StripeCards stripe;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            requests.add(new Request(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders().getFirst("Idempotency-Key"),
                    new String(exchange.getRequestBody().readAllBytes(), UTF_8)));
            var answer = answers.remove();
            try {
                Thread.sleep(answer.delay());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            var body = answer.body().getBytes(UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(answer.status(), body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor()); // a slow answer must not block the next request
        server.start();
        stripe = new StripeCards("sk_test_1", "http://127.0.0.1:" + server.getAddress().getPort(),
                Duration.ofSeconds(1), Duration.ofMillis(300));
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void holdsWithoutCharging() throws Exception {
        answers.add(new Answer(200, HELD, 0));
        assertThat(stripe.hold(ORDER, 145_000, "pm_card_visa", "key-1").providerId()).isEqualTo("pi_1");
        assertThat(requests).singleElement().satisfies(r -> {
            assertThat(r.line()).isEqualTo("POST /v1/payment_intents");
            assertThat(r.key()).isEqualTo("key-1");
            assertThat(r.body()).contains("amount=145000", "currency=vnd", "capture_method=manual", "confirm=true",
                    "payment_method=pm_card_visa");
        });
    }

    @Test
    void aDeclineIsAClearNo() throws Exception {
        answers.add(new Answer(402, """
                {"error": {"type": "card_error", "code": "card_declined", "message": "Your card was declined."}}""", 0));
        assertThat(stripe.hold(ORDER, 1, "pm_card_chargeDeclined", "k").declineReason()).isEqualTo("Your card was declined.");
    }

    @Test
    void afterATimeoutTheSameKeyIsUsedAgain() {
        answers.add(new Answer(200, CHARGED, 800));
        assertThatThrownBy(() -> stripe.charge(ORDER, "pi_1", 1, "k"))
                .isInstanceOfSatisfying(NoClearAnswer.class, e -> assertThat(e.newKeyIsSafe()).isFalse());
        assertThat(requests).singleElement().satisfies(r -> assertThat(r.key()).isEqualTo("k"));
    }

    @Test
    void afterAServerErrorThePaymentItselfIsAsked() throws Exception {
        answers.add(new Answer(500, SERVER_ERROR, 0));
        answers.add(new Answer(200, CHARGED, 0));
        assertThat(stripe.charge(ORDER, "pi_1", 1, "k").isYes()).isTrue();

        answers.add(new Answer(500, SERVER_ERROR, 0));
        answers.add(new Answer(200, HELD, 0)); // nothing happened
        assertThatThrownBy(() -> stripe.charge(ORDER, "pi_1", 1, "k"))
                .isInstanceOfSatisfying(NoClearAnswer.class, e -> assertThat(e.newKeyIsSafe()).isTrue());

        answers.add(new Answer(500, SERVER_ERROR, 0));
        answers.add(new Answer(500, SERVER_ERROR, 0)); // the question about the payment fails too
        assertThatThrownBy(() -> stripe.release(ORDER, "pi_1", 1, "k"))
                .isInstanceOfSatisfying(NoClearAnswer.class, e -> assertThat(e.newKeyIsSafe()).isFalse());
    }

    @Test
    void aPaymentThatIsAlreadyChargedIsAYes() throws Exception {
        answers.add(new Answer(400, WRONG_STATE, 0));
        answers.add(new Answer(200, CHARGED, 0));
        assertThat(stripe.charge(ORDER, "pi_1", 1, "k").isYes()).isTrue();
    }

    @Test
    void aHoldThatIsAlreadyGoneIsReleased() throws Exception {
        answers.add(new Answer(400, WRONG_STATE, 0));
        answers.add(new Answer(200, HELD.replace("requires_capture", "canceled"), 0));
        stripe.release(ORDER, "pi_1", 1, "k");
        assertThat(requests).hasSize(2);
    }
}
