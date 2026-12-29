package dropapp.e2e;

import static dropapp.e2e.Api.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class Phase0LoginTest {

    @ParameterizedTest
    @EnumSource(User.class)
    @DisplayName("P0-01, P0-08 each user reaches the service and has exactly its own role")
    void loggedInUserReachesTheService(User user) {
        Reply reply = get(user, ME);
        assertThat(reply.status()).as(reply.toString()).isEqualTo(200);
        assertThat(reply.json().get("username").asText()).isEqualTo(user.username);
        assertThat(reply.json().get("roles")).extracting(JsonNode::asText)
                .filteredOn(role -> Arrays.asList("CUSTOMER", "RESTAURANT", "DRIVER", "ADMIN").contains(role))
                .containsExactly(user.role);
    }

    @Test
    @DisplayName("P0-02 no token")
    void noToken() {
        assertThat(get(null, ME).status()).isEqualTo(401);
    }

    @Test
    @DisplayName("P0-03 a random string is not a token")
    void garbageToken() {
        assertThat(callWithToken("not-a-token", "GET", ME, null).status()).isEqualTo(401);
    }

    @Test
    @DisplayName("P0-04 a customer cannot promote themselves by editing the token")
    void tamperedToken() throws Exception {
        String[] parts = token(User.CUSTOMER).split("\\.");
        String forged = parts[0] + "." + promote(parts[1]) + "." + parts[2];
        assertThat(callWithToken(forged, "GET", ME, null).status()).isEqualTo(401);
    }

    @Test
    @DisplayName("P0-05 an unsigned token is refused")
    void unsignedToken() throws Exception {
        String payload = promote(token(User.CUSTOMER).split("\\.")[1]);
        String header = base64("{\"alg\":\"none\",\"typ\":\"JWT\"}");
        assertThat(callWithToken(header + "." + payload + ".", "GET", ME, null).status()).isEqualTo(401);
    }

    @Test
    @DisplayName("P0-06 a wrong password gives no token")
    void wrongPassword() {
        Reply reply = login(User.CUSTOMER.username, "wrong-password");
        assertThat(reply.status()).isIn(400, 401);
        assertThat(reply.json().get("error").asText()).isEqualTo("invalid_grant");
    }

    @Test
    @DisplayName("P0-07 an unknown path is a clean 404")
    void unknownPath() {
        Reply reply = get(User.CUSTOMER, "/api/no-such-thing");
        assertThat(reply.status()).isEqualTo(404);
        assertThat(reply.body()).doesNotContain("Exception", "\tat ");
    }

    private static String promote(String payload) throws Exception {
        ObjectNode claims = (ObjectNode) JSON.readTree(Base64.getUrlDecoder().decode(payload));
        claims.putArray("roles").add("ADMIN");
        claims.putObject("realm_access").putArray("roles").add("ADMIN");
        return base64(claims.toString());
    }

    private static String base64(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }
}
