package dropapp.e2e;

import static dropapp.e2e.Api.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** What customers find in their mailbox: Mailpit, and what the admin sees of it. */
final class Mails {
    static final String MAILPIT = env("MAILPIT_URL", "http://localhost:8025");

    /** The mails about an order, oldest first. */
    static List<JsonNode> about(String order) {
        Reply reply = callAt(MAILPIT, null, "GET", "/api/v1/search?limit=50&query=" + enc("message-id:" + order), null, Map.of());
        assertThat(reply.status()).as(reply.toString()).isEqualTo(200);
        var found = new ArrayList<JsonNode>();
        reply.json().get("messages").forEach(m -> {
            if (m.get("MessageID").asText().startsWith(order)) {
                found.add(m);
            }
        });
        Collections.reverse(found);
        return found;
    }

    static List<String> kinds(String order) {
        return about(order).stream().map(m -> m.get("MessageID").asText().replaceAll("^.*\\.([a-z_]+)@.*$", "$1")).toList();
    }

    static String text(JsonNode mail) {
        return callAt(MAILPIT, null, "GET", "/api/v1/message/" + mail.get("ID").asText(), null, Map.of()).json().get("Text").asText();
    }

    static void await(String order, String... kinds) {
        Saga.until(Duration.ofSeconds(90), () -> "mails about " + order + " are " + kinds(order) + ", the list is " + list(order),
                () -> kinds(order).size() >= kinds.length ? true : null);
        assertThat(kinds(order)).containsExactly(kinds);
    }

    /** How the admin sees them. */
    static JsonNode list(String order) {
        Reply reply = Saga.as(User.ADMIN, "GET", "/api/notifications/" + order, null);
        assertThat(reply.status()).as(reply.toString()).isEqualTo(200);
        return reply.json();
    }

    static List<String> states(String order) {
        return list(order).findValuesAsText("status");
    }

    /** Makes Mailpit refuse: null for normal. */
    static void refuse(String step, int code) {
        Object chaos = step == null ? Map.of() : Map.of(step, Map.of("ErrorCode", code, "Probability", 100));
        assertThat(callAt(MAILPIT, null, "PUT", "/api/v1/chaos", chaos, Map.of()).status()).isEqualTo(200);
    }

    private Mails() {}
}
