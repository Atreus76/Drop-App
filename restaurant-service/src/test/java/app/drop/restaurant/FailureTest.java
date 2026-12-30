package app.drop.restaurant;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.sql.DriverManager;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@ActiveProfiles("demo")
@Import({Containers.class, SentMessages.class})
class FailureTest {

    private static final String WAITING = "FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND query ILIKE 'select%'";

    @LocalServerPort
    int port;
    @Autowired
    PostgreSQLContainer postgres;

    @Test
    void aConnectionLostInTheMiddleOfAQueryAsksToTryAgain() throws Exception {
        try (var db = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             var sql = db.createStatement(); var client = HttpClient.newHttpClient()) {
            db.setAutoCommit(false);
            sql.execute("LOCK TABLE restaurant IN ACCESS EXCLUSIVE MODE"); // so that the query has to wait
            var reply = client.sendAsync(HttpRequest.newBuilder(URI.create("http://localhost:%d/api/restaurants".formatted(port))).build(),
                    BodyHandlers.ofString());
            await().atMost(Duration.ofSeconds(10)).until(() -> {
                sql.execute("SELECT pg_stat_clear_snapshot()");
                try (var count = sql.executeQuery("SELECT count(*) " + WAITING)) {
                    return count.next() && count.getInt(1) > 0;
                }
            });
            sql.execute("SELECT pg_terminate_backend(pid) " + WAITING); // as PostgreSQL itself does when it stops
            assertThat(reply.get().statusCode()).isEqualTo(503);
            assertThat(reply.get().body()).contains("\"code\":\"SERVICE_UNAVAILABLE\"");
        }
    }
}
