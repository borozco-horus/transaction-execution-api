package transactions.api;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;
import transactions.TestcontainersConfiguration;

// Spec AC 12: the PENDING row is committed before the provider call and no database transaction
// stays open while the provider is slow to answer.
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class TransactionBoundaryApiIT {

  private static final String EXECUTE_PATH = "/provider/v1/execute";
  private static final String APPLICATION_NAME = "transactions-boundary-it";
  private static final WireMockServer PROVIDER = new WireMockServer(options().dynamicPort());

  static {
    PROVIDER.start();
  }

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("transactions.provider.base-url", PROVIDER::baseUrl);
    registry.add("transactions.provider.response-timeout", () -> "10s");
    registry.add(
        "spring.datasource.hikari.data-source-properties.ApplicationName", () -> APPLICATION_NAME);
  }

  @AfterAll
  static void stopProvider() {
    PROVIDER.stop();
  }

  private final JsonMapper json = new JsonMapper();

  private final int port;
  private final JdbcClient jdbc;
  private final PostgreSQLContainer postgres;

  @Autowired
  TransactionBoundaryApiIT(
      @LocalServerPort int port, JdbcClient jdbc, PostgreSQLContainer postgres) {
    this.port = port;
    this.jdbc = jdbc;
    this.postgres = postgres;
  }

  @AfterEach
  void reset() {
    PROVIDER.resetAll();
    jdbc.sql("DELETE FROM transactions").update();
  }

  @Test
  void noTransactionIsOpenWhileTheProviderIsSlowToAnswer() throws Exception {
    PROVIDER.stubFor(
        post(EXECUTE_PATH)
            .willReturn(
                aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"transactionId": "provider-tx-1", "status": "APPROVED",
                         "balance": 2500.00, "executedAt": "2026-11-27T10:15:31Z"}
                        """)
                    .withFixedDelay(2_000)));
    var request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/transactions"))
            .header("Content-Type", "application/json")
            .POST(
                HttpRequest.BodyPublishers.ofString(
                    """
                    {"accountId": "account-1", "type": "CREDIT", "amount": 1500.00,
                     "currency": "MXN", "description": "Payroll"}
                    """))
            .build();

    var pending =
        HttpClient.newHttpClient().sendAsync(request, HttpResponse.BodyHandlers.ofString());
    awaitProviderRequest(Duration.ofSeconds(5));

    try (var other =
            DriverManager.getConnection(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        var rows = other.createStatement().executeQuery("SELECT status FROM transactions");
        var appConnections =
            other
                .createStatement()
                .executeQuery(
                    "SELECT count(*) FILTER (WHERE state = 'idle in transaction'), count(*)"
                        + " FROM pg_stat_activity WHERE application_name = '"
                        + APPLICATION_NAME
                        + "'")) {
      assertThat(rows.next()).as("a committed row is visible to another connection").isTrue();
      assertThat(rows.getString(1)).isEqualTo("PENDING");
      assertThat(rows.next()).isFalse();
      assertThat(appConnections.next()).isTrue();
      assertThat(appConnections.getLong(2)).as("application connections found").isPositive();
      assertThat(appConnections.getLong(1)).as("idle in transaction").isZero();
    }
    assertThat(pending.isDone()).as("the provider has not answered yet").isFalse();

    var response = pending.get(15, TimeUnit.SECONDS);

    assertThat(response.statusCode()).isEqualTo(201);
    var id = UUID.fromString(json.readTree(response.body()).get("id").stringValue());
    assertThat(
            jdbc.sql("SELECT status FROM transactions WHERE id = :id")
                .param("id", id)
                .query(String.class)
                .single())
        .isEqualTo("EXECUTED");
  }

  private static void awaitProviderRequest(Duration timeout) throws InterruptedException {
    var deadline = Instant.now().plus(timeout);
    while (PROVIDER.findAll(postRequestedFor(urlEqualTo(EXECUTE_PATH))).isEmpty()) {
      if (Instant.now().isAfter(deadline)) {
        throw new AssertionError("the provider did not receive the request within " + timeout);
      }
      Thread.sleep(10);
    }
  }
}
