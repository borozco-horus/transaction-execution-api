package transactions.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.DriverManager;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;
import transactions.TestcontainersConfiguration;

// Spec D15 and AC 59.
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "DB_STATEMENT_TIMEOUT=1s")
class DatabaseTimeoutApiIT {

  private final int port;
  private final PostgreSQLContainer postgres;

  @Autowired
  DatabaseTimeoutApiIT(@LocalServerPort int port, PostgreSQLContainer postgres) {
    this.port = port;
    this.postgres = postgres;
  }

  @Test
  void aLockedTableMakesTheQueryFailWithin5SecondsInsteadOfWaiting() throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/transactions"))
            .timeout(Duration.ofSeconds(20))
            .GET()
            .build();

    HttpResponse<String> response;
    long elapsedMillis;
    try (var locker =
        DriverManager.getConnection(
            postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())) {
      locker.setAutoCommit(false);
      try (var statement = locker.createStatement()) {
        statement.execute("LOCK TABLE transactions IN ACCESS EXCLUSIVE MODE");
      }
      var start = System.nanoTime();
      try {
        response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        elapsedMillis = Duration.ofNanos(System.nanoTime() - start).toMillis();
      } finally {
        locker.rollback();
      }
    }

    assertThat(response.statusCode()).isEqualTo(500);
    assertThat(response.headers().firstValue("Content-Type").orElseThrow())
        .startsWith("application/problem+json");
    assertThat(new JsonMapper().readTree(response.body()).get("code").stringValue())
        .isEqualTo("INTERNAL_ERROR");
    assertThat(elapsedMillis).isLessThan(5_000);
  }
}
