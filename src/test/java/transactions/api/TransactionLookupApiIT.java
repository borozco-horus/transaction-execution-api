package transactions.api;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import transactions.TestcontainersConfiguration;
import transactions.application.command.TransactionCommandRepository;
import transactions.domain.AccountId;
import transactions.domain.Transaction;
import transactions.domain.TransactionOrder;
import transactions.domain.TransactionType;

// Spec D12 and AC 50 to 53 over HTTP. The 503 side of AC 53 is in ProviderNotReachedApiIT.
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class TransactionLookupApiIT {

  private static final String EXECUTE_PATH = "/provider/v1/execute";
  private static final WireMockServer PROVIDER = new WireMockServer(options().dynamicPort());

  static {
    PROVIDER.start();
  }

  @DynamicPropertySource
  static void providerUrl(DynamicPropertyRegistry registry) {
    registry.add("transactions.provider.base-url", PROVIDER::baseUrl);
  }

  @AfterAll
  static void stopProvider() {
    PROVIDER.stop();
  }

  private final HttpClient http = HttpClient.newHttpClient();
  private final JsonMapper json = new JsonMapper();

  private final int port;
  private final JdbcClient jdbc;
  private final TransactionCommandRepository repository;

  @Autowired
  TransactionLookupApiIT(
      @LocalServerPort int port, JdbcClient jdbc, TransactionCommandRepository repository) {
    this.port = port;
    this.jdbc = jdbc;
    this.repository = repository;
  }

  @AfterEach
  void reset() {
    PROVIDER.resetAll();
    jdbc.sql("DELETE FROM transactions").update();
  }

  @Test
  void getReturnsTheBodyThePostReturnedAndIgnoresQueryParametersAndIdCase() throws Exception {
    stubProvider(200, APPROVED);
    var created = postTransaction("key-1");
    var id = json.readTree(created.body()).get("id").stringValue();

    var lower = get("/transactions/" + id);
    var upper = get("/transactions/" + id.toUpperCase() + "?unknown=1&page=0");

    assertThat(lower.statusCode()).isEqualTo(200);
    assertThat(lower.headers().firstValue("Content-Type"))
        .hasValueSatisfying(type -> assertThat(type).startsWith("application/json"));
    assertThat(json.readTree(lower.body())).isEqualTo(json.readTree(created.body()));
    assertThat(upper.statusCode()).isEqualTo(200);
    assertThat(upper.body()).isEqualTo(lower.body());
  }

  @Test
  void aFailedTransactionIs200WithStatusFailed() throws Exception {
    var failed =
        Transaction.pending(
                UUID.randomUUID(),
                new AccountId("account-1"),
                new TransactionOrder(TransactionType.CREDIT, new BigDecimal("10.00"), "MXN"),
                null,
                Instant.parse("2026-11-27T10:15:30Z"))
            .failed();
    repository.insert(failed);

    var response = get("/transactions/" + failed.id());

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(json.readTree(response.body()).get("status").stringValue()).isEqualTo("FAILED");
  }

  @Test
  void aWellFormedIdThatIsNotStoredIs404WithoutEchoingIt() {
    var id = UUID.randomUUID().toString();

    var response = get("/transactions/" + id);

    assertThat(response.statusCode()).isEqualTo(404);
    assertThat(response.headers().firstValue("Content-Type"))
        .hasValueSatisfying(type -> assertThat(type).startsWith("application/problem+json"));
    assertThat(json.readTree(response.body()).get("code").stringValue())
        .isEqualTo("TRANSACTION_NOT_FOUND");
    assertThat(response.body()).doesNotContain(id);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "abc",
        "3f2b8c1e-9d4a-4c7e-8b61-0a5d2e7f9c3",
        "3f2b8c1e-9d4a-4c7e-8b61-0a5d2e7f9c344",
        "3f2b8c1e-9d4a-4c7e-8b61-0a5d2e7f9c3g",
        "1-1-1-1-1"
      })
  void aMalformedIdIs400WithoutFieldOrValue(String id) throws Exception {
    var response = get("/transactions/" + id);

    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(response.headers().firstValue("Content-Type"))
        .hasValueSatisfying(type -> assertThat(type).startsWith("application/problem+json"));
    JsonNode body = json.readTree(response.body());
    assertThat(body.get("code").stringValue()).isEqualTo("INVALID_TRANSACTION_ID");
    assertThat(body.has("field")).isFalse();
    assertThat(response.body()).doesNotContain(id);
  }

  @Test
  void post201AndItsReplayCarryALocationThatLeadsToTheTransaction() throws Exception {
    stubProvider(200, APPROVED);

    var first = postTransaction("key-1");
    var replay = postTransaction("key-1");

    var id = json.readTree(first.body()).get("id").stringValue();
    assertThat(first.statusCode()).isEqualTo(201);
    assertThat(replay.statusCode()).isEqualTo(201);
    assertThat(first.headers().allValues("Location")).containsExactly("/transactions/" + id);
    assertThat(replay.headers().allValues("Location")).containsExactly("/transactions/" + id);
    assertThat(get(first.headers().firstValue("Location").orElseThrow()).statusCode())
        .isEqualTo(200);
  }

  @Test
  void post202CarriesALocationAndNoRetryAfter() throws Exception {
    stubProvider(500, "<html>Internal Server Error</html>");

    var response = postTransaction(null);

    var id = json.readTree(response.body()).get("id").stringValue();
    assertThat(response.statusCode()).isEqualTo(202);
    assertThat(response.headers().allValues("Location")).containsExactly("/transactions/" + id);
    assertThat(response.headers().firstValue("Retry-After")).isEmpty();
  }

  private static final String APPROVED =
      """
      {"transactionId": "provider-tx-1", "status": "APPROVED", "balance": 2500.00,
       "executedAt": "2026-11-27T10:15:31Z"}
      """;

  private void stubProvider(int status, String body) {
    PROVIDER.stubFor(
        post(EXECUTE_PATH)
            .willReturn(
                aResponse()
                    .withStatus(status)
                    .withHeader("Content-Type", "application/json")
                    .withBody(body)));
  }

  private HttpResponse<String> postTransaction(String idempotencyKey) throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/transactions"))
            .header("Content-Type", "application/json")
            .POST(
                HttpRequest.BodyPublishers.ofString(
                    """
                    {"accountId": "account-1", "type": "CREDIT", "amount": 1500.00,
                     "currency": "MXN", "description": "Payroll"}
                    """));
    if (idempotencyKey != null) {
      request.header("Idempotency-Key", idempotencyKey);
    }
    return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }

  private HttpResponse<String> get(String pathAndQuery) {
    try {
      return http.send(
          HttpRequest.newBuilder(URI.create("http://localhost:" + port + pathAndQuery)).build(),
          HttpResponse.BodyHandlers.ofString());
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
