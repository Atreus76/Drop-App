package dropapp.e2e;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

/**
 * Plays Stripe's PaymentIntents: remembers what happened to the money and repeats its first answer for a known
 * idempotency key, as Stripe does. An order's behaviour is chosen by the order's ID, before it is paid.
 */
final class FakeStripe implements AutoCloseable {
    static final int PORT = 12111;

    enum Trouble {
        /** Does the work, but never answers the first request. */
        LOSES_ANSWER,
        /** Loses the first request: no answer, and nothing happened. */
        LOSES_REQUEST,
        /** Does the work, answers 500, and gives that same 500 again for the same key, as Stripe documents. */
        SAVES_500,
        /** Does nothing, answers 500, and gives that same 500 again for the same key. */
        FAILS_500,
        /** Answers 429 once, without doing anything. */
        TOO_BUSY,
        /** Refuses the card. */
        DECLINES
    }

    record Intent(String id, String order, long amount, Map<String, String> asked, List<String> log) {
        String status() {
            return log.contains("cancel") ? "canceled" : log.contains("capture") ? "succeeded" : "requires_capture";
        }
    }

    record Answer(int status, String body) {}

    final Map<String, Intent> intents = new ConcurrentHashMap<>();
    private final Map<String, Answer> answers = new ConcurrentHashMap<>();
    /** "create", "capture" or "cancel" plus the order, for example "capture 1234". */
    private final Map<String, Trouble> troubles = new ConcurrentHashMap<>();
    private final Map<String, Long> delays = new ConcurrentHashMap<>();
    final List<String> calls = new CopyOnWriteArrayList<>();
    private final HttpServer server;

    FakeStripe() throws Exception {
        server = HttpServer.create(new InetSocketAddress(PORT), 0);
        server.createContext("/v1/payment_intents", this::handle);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
    }

    void trouble(String step, String order, Trouble trouble) {
        troubles.put(step + " " + order, trouble);
    }

    void delay(String step, String order, long millis) {
        delays.put(step + " " + order, millis);
    }

    /** What happened to the money of an order, such as [create, capture]. Two holds would show up as two creates. */
    List<String> money(String order) {
        return intents.values().stream().filter(i -> i.order().equals(order)).flatMap(i -> i.log().stream()).toList();
    }

    Intent intentOf(String order) {
        return intents.values().stream().filter(i -> i.order().equals(order)).findFirst().orElseThrow();
    }

    long callsFor(String step, String order) {
        return calls.stream().filter((step + " " + order)::equals).count();
    }

    private void handle(HttpExchange exchange) throws java.io.IOException {
        try (exchange) {
            var form = parse(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String[] path = exchange.getRequestURI().getPath().split("/"); // "", v1, payment_intents, id, step
            if (exchange.getRequestMethod().equals("GET")) {
                Intent intent = intents.get(path[3]);
                calls.add("retrieve " + intent.order());
                reply(exchange, ok(intent));
                return;
            }
            String step = path.length > 4 ? path[4] : "create";
            String order = path.length > 3 ? intents.get(path[3]).order() : form.get("metadata[order_id]");
            String key = exchange.getRequestHeaders().getFirst("Idempotency-Key");
            String name = step + " " + order;
            calls.add(name);
            if (key == null) {
                reply(exchange, error(400, "invalid_request_error", "The tests require an idempotency key"));
                return;
            }
            Long delay = delays.remove(name);
            if (delay != null) {
                Thread.sleep(delay);
            }
            Trouble trouble = troubles.get(name);
            if (trouble == Trouble.LOSES_REQUEST || trouble == Trouble.TOO_BUSY) {
                troubles.remove(name);
                if (trouble == Trouble.TOO_BUSY) {
                    reply(exchange, error(429, "rate_limit_error", "Too many requests"));
                } else {
                    Thread.sleep(20_000);
                }
                return;
            }
            Answer answer;
            synchronized (this) {
                answer = answers.get(key);
                if (answer == null) {
                    answer = work(step, order, path, form, trouble);
                    answers.put(key, answer);
                }
            }
            if (trouble == Trouble.LOSES_ANSWER) {
                troubles.remove(name);
                Thread.sleep(20_000);
                return;
            }
            reply(exchange, answer);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private Answer work(String step, String order, String[] path, Map<String, String> form, Trouble trouble) {
        if (trouble == Trouble.DECLINES) {
            return error(402, "card_error", "Your card was declined.");
        }
        if (trouble == Trouble.FAILS_500) {
            troubles.remove(step + " " + order);
            return error(500, "api_error", "Something went wrong on our side");
        }
        Intent intent;
        if (step.equals("create")) {
            intent = new Intent("pi_" + UUID.randomUUID().toString().replace("-", ""), order,
                    Long.parseLong(form.get("amount")), form, new CopyOnWriteArrayList<>());
            intents.put(intent.id(), intent);
        } else {
            intent = intents.get(path[3]);
            if (!intent.status().equals("requires_capture")) {
                return error(400, "invalid_request_error", "This PaymentIntent's status is " + intent.status());
            }
        }
        intent.log().add(step);
        return trouble == Trouble.SAVES_500 ? error(500, "api_error", "Something went wrong on our side") : ok(intent);
    }

    private static Answer ok(Intent intent) {
        ObjectNode json = Api.JSON.createObjectNode();
        json.put("id", intent.id()).put("object", "payment_intent").put("status", intent.status())
                .put("amount", intent.amount()).put("currency", "vnd").put("livemode", false);
        return new Answer(200, json.toString());
    }

    private static Answer error(int status, String type, String message) {
        ObjectNode json = Api.JSON.createObjectNode();
        json.putObject("error").put("type", type).put("message", message)
                .put("code", type.equals("card_error") ? "card_declined" : "error");
        return new Answer(status, json.toString());
    }

    private static void reply(HttpExchange exchange, Answer answer) throws java.io.IOException {
        byte[] bytes = answer.body().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(answer.status(), bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private static Map<String, String> parse(String body) {
        var form = new HashMap<String, String>();
        for (String pair : body.split("&")) {
            String[] parts = pair.split("=", 2);
            if (parts.length == 2) {
                form.put(URLDecoder.decode(parts[0], StandardCharsets.UTF_8), URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
            }
        }
        return form;
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
