package app.drop.search;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.DriverManager;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** With a real server, because a failure takes another way inside it than an answer. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "spring.datasource.hikari.connection-timeout=1000")
@Import(Containers.class)
class FailureTest {

    @LocalServerPort
    int port;
    @Autowired
    JdbcClient db;
    @Autowired
    PostgreSQLContainer postgres;

    @Test
    void withoutItsDatabaseItAsksToTryAgain() throws Exception {
        assertThat(search().statusCode()).isEqualTo(200);
        var elsewhere = postgres.getJdbcUrl().replace("/" + postgres.getDatabaseName(), "/postgres");
        try (var admin = DriverManager.getConnection(elsewhere, postgres.getUsername(), postgres.getPassword());
             var sql = admin.createStatement()) {
            sql.execute("ALTER DATABASE %s ALLOW_CONNECTIONS false".formatted(postgres.getDatabaseName()));
            try {
                sql.execute("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = '%s'".formatted(postgres.getDatabaseName()));
                var reply = search();
                assertThat(reply.statusCode()).isEqualTo(503);
                assertThat(reply.body()).contains("\"code\":\"SERVICE_UNAVAILABLE\"");
            } finally {
                sql.execute("ALTER DATABASE %s ALLOW_CONNECTIONS true".formatted(postgres.getDatabaseName()));
            }
        }
        await().atMost(Duration.ofSeconds(20)).until(() -> search().statusCode() == 200);
    }

    @Test
    void aMistakeOfOursIsNotReportedAsAMissingLogin() throws Exception {
        db.sql("ALTER TABLE rating RENAME TO gone").update();
        try {
            assertThat(search().statusCode()).isEqualTo(500);
        } finally {
            db.sql("ALTER TABLE gone RENAME TO rating").update();
        }
    }

    private HttpResponse<String> search() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            return client.send(HttpRequest.newBuilder(URI.create("http://localhost:%d/api/search?q=pho".formatted(port))).build(),
                    HttpResponse.BodyHandlers.ofString());
        }
    }
}
