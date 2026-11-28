package transactions.api;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import java.io.IOException;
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
import org.junit.jupiter.params.provider.CsvSource;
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
import transactions.application.TransactionRepository;
import transactions.domain.TransactionStatus;
import transactions.domain.TransactionType;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ExecuteTransactionApiIT {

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

  @LocalServerPort private int port;
  @Autowired private JdbcClient jdbc;
  @Autowired private TransactionRepository repository;

  @AfterEach
  void reset() {
    PROVIDER.resetAll();
    jdbc.sql("DELETE FROM transactions").update();
  }

  @Test
  void approvedCreditReturns201WithTheExecutedTransactionAndStoresIt() throws Exception {
    PROVIDER.stubFor(
        post(EXECUTE_PATH)
            .willReturn(
                aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"transactionId": "provider-tx-1", "status": "APPROVED",
                         "balance": 2500.00, "executedAt": "2026-11-27T10:15:31.654321999Z"}
                        """)));

    var response =
        postTransaction(
            """
            {"accountId": "account-1", "type": "CREDIT", "amount": 1500.00,
             "currency": "MXN", "description": "Payroll"}
            """);

    assertThat(response.statusCode()).isEqualTo(201);
    assertThat(response.headers().firstValue("Content-Type"))
        .hasValueSatisfying(type -> assertThat(type).startsWith("application/json"));
    assertThat(response.body())
        .contains("\"amount\":1500.00")
        .contains("\"balanceAfter\":2500.00")
        .contains("\"executedAt\":\"2026-11-27T10:15:31.654321Z\"");
    JsonNode body = json.readTree(response.body());
    var id = UUID.fromString(body.get("id").stringValue());
    assertThat(body.get("accountId").stringValue()).isEqualTo("account-1");
    assertThat(body.get("type").stringValue()).isEqualTo("CREDIT");
    assertThat(body.get("currency").stringValue()).isEqualTo("MXN");
    assertThat(body.get("description").stringValue()).isEqualTo("Payroll");
    assertThat(body.get("status").stringValue()).isEqualTo("EXECUTED");
    assertThat(body.get("providerTransactionId").stringValue()).isEqualTo("provider-tx-1");
    assertThat(body.get("rejectionCode").isNull()).isTrue();
    assertThat(body.get("rejectionMessage").isNull()).isTrue();
    assertThat(body.get("createdAt").stringValue()).matches(".*T.*(\\.\\d{1,6})?Z");
    PROVIDER.verify(1, postRequestedFor(urlEqualTo(EXECUTE_PATH)));

    var stored = repository.findById(id).orElseThrow();
    assertThat(stored.status()).isEqualTo(TransactionStatus.EXECUTED);
    assertThat(stored.type()).isEqualTo(TransactionType.CREDIT);
    assertThat(stored.amount()).isEqualTo(new BigDecimal("1500.00"));
    assertThat(stored.balanceAfter()).isEqualTo(new BigDecimal("2500.00"));
    assertThat(stored.providerTransactionId()).isEqualTo("provider-tx-1");
    assertThat(stored.executedAt()).isEqualTo(Instant.parse("2026-11-27T10:15:31.654321Z"));
    assertThat(stored.createdAt()).isEqualTo(Instant.parse(body.get("createdAt").stringValue()));
  }

  @Test
  void rejectedDebitReturns201WithTheRejectionAndStoresIt() throws Exception {
    stubProvider(
        422,
        """
        {"status": "REJECTED", "code": "INSUFFICIENT_FUNDS", "message": "Balance too low"}
        """);

    var response = postTransaction(debit());

    assertThat(response.statusCode()).isEqualTo(201);
    JsonNode body = json.readTree(response.body());
    assertThat(body.get("status").stringValue()).isEqualTo("REJECTED");
    assertThat(body.get("rejectionCode").stringValue()).isEqualTo("INSUFFICIENT_FUNDS");
    assertThat(body.get("rejectionMessage").stringValue()).isEqualTo("Balance too low");
    assertThat(body.get("providerTransactionId").isNull()).isTrue();
    assertThat(body.get("balanceAfter").isNull()).isTrue();
    assertThat(body.get("executedAt").isNull()).isTrue();
    var stored = repository.findById(UUID.fromString(body.get("id").stringValue())).orElseThrow();
    assertThat(stored.status()).isEqualTo(TransactionStatus.REJECTED);
    assertThat(stored.rejectionCode()).isEqualTo("INSUFFICIENT_FUNDS");
    assertThat(stored.rejectionMessage()).isEqualTo("Balance too low");
  }

  @Test
  void unknownOutcomeReturns202AndStoresIt() throws Exception {
    stubProvider(500, "<html>Internal Server Error</html>");

    var response = postTransaction(debit());

    assertThat(response.statusCode()).isEqualTo(202);
    JsonNode body = json.readTree(response.body());
    assertThat(body.get("status").stringValue()).isEqualTo("UNKNOWN");
    assertThat(body.get("providerTransactionId").isNull()).isTrue();
    assertThat(body.get("balanceAfter").isNull()).isTrue();
    assertThat(body.get("executedAt").isNull()).isTrue();
    assertThat(body.get("rejectionCode").isNull()).isTrue();
    assertThat(body.get("rejectionMessage").isNull()).isTrue();
    var stored = repository.findById(UUID.fromString(body.get("id").stringValue())).orElseThrow();
    assertThat(stored.status()).isEqualTo(TransactionStatus.UNKNOWN);
    PROVIDER.verify(1, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
  }

  @ParameterizedTest(name = "{0} {1} {2} -> {3}")
  @CsvSource({
    "CREDIT, 1.00, MXN, AMOUNT_TOO_LOW",
    "DEBIT, 0.99, MXN, AMOUNT_TOO_LOW",
    "CREDIT, 0, MXN, AMOUNT_TOO_LOW",
    "DEBIT, -5.00, MXN, AMOUNT_TOO_LOW",
    "DEBIT, 10000.01, MXN, DEBIT_LIMIT_EXCEEDED",
    "CREDIT, 1500.00, mxn, UNSUPPORTED_CURRENCY",
    "DEBIT, 1500.00, USD, UNSUPPORTED_CURRENCY"
  })
  void businessRuleViolationReturns422ProblemAndStoresNothing(
      String type, String amount, String currency, String code) throws Exception {
    var response = postTransaction(order(type, amount, currency));

    assertThat(response.statusCode()).isEqualTo(422);
    assertThat(response.headers().firstValue("Content-Type"))
        .hasValueSatisfying(value -> assertThat(value).startsWith("application/problem+json"));
    JsonNode body = json.readTree(response.body());
    assertThat(body.get("status").intValue()).isEqualTo(422);
    assertThat(body.get("code").stringValue()).isEqualTo(code);
    assertThat(body.has("transactionId")).isFalse();
    PROVIDER.verify(0, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
    assertThat(jdbc.sql("SELECT count(*) FROM transactions").query(Long.class).single()).isZero();
  }

  @ParameterizedTest(name = "{0} {1}")
  @CsvSource({
    "CREDIT, 1.01",
    "DEBIT, 1.01",
    "DEBIT, 10000.00",
    "CREDIT, 10000.01",
    "CREDIT, 1000000.00"
  })
  void amountsInsideTheBusinessRulesAreExecuted(String type, String amount) throws Exception {
    stubProvider(
        200,
        """
        {"transactionId": "provider-tx-1", "status": "APPROVED",
         "balance": 2500.00, "executedAt": "2026-11-27T10:15:31Z"}
        """);

    var response = postTransaction(order(type, amount, "MXN"));

    assertThat(response.statusCode()).isEqualTo(201);
    assertThat(json.readTree(response.body()).get("status").stringValue()).isEqualTo("EXECUTED");
    PROVIDER.verify(1, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
  }

  @ParameterizedTest(name = "{0} -> {1}")
  @CsvSource({
    "1.001, INVALID_AMOUNT_SCALE",
    "100.123, INVALID_AMOUNT_SCALE",
    "1.0000000001, INVALID_AMOUNT_SCALE",
    "100000000000000000.00, AMOUNT_OUT_OF_RANGE",
    "-100000000000000000.00, AMOUNT_OUT_OF_RANGE",
    "100000000000000000.001, INVALID_AMOUNT_SCALE"
  })
  void amountScaleOrRangeViolationReturns400ProblemAndStoresNothing(String amount, String code)
      throws Exception {
    var response = postTransaction(order("CREDIT", amount, "MXN"));

    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(response.headers().firstValue("Content-Type"))
        .hasValueSatisfying(value -> assertThat(value).startsWith("application/problem+json"));
    JsonNode body = json.readTree(response.body());
    assertThat(body.get("status").intValue()).isEqualTo(400);
    assertThat(body.get("code").stringValue()).isEqualTo(code);
    assertThat(body.has("transactionId")).isFalse();
    PROVIDER.verify(0, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
    assertThat(jdbc.sql("SELECT count(*) FROM transactions").query(Long.class).single()).isZero();
  }

  @ParameterizedTest(name = "{0} -> {1}")
  @CsvSource({"99999999999999999.99, 99999999999999999.99", "10.000, 10.00", "10.00, 10.00"})
  void amountAtTheScaleAndRangeLimitsIsExecutedAndStoredWithScaleTwo(String amount, String stored)
      throws Exception {
    stubProvider(
        200,
        """
        {"transactionId": "provider-tx-1", "status": "APPROVED",
         "balance": 2500.00, "executedAt": "2026-11-27T10:15:31Z"}
        """);

    var response = postTransaction(order("CREDIT", amount, "MXN"));

    assertThat(response.statusCode()).isEqualTo(201);
    assertThat(response.body()).contains("\"amount\":" + stored + ",");
    var id = UUID.fromString(json.readTree(response.body()).get("id").stringValue());
    assertThat(repository.findById(id).orElseThrow().amount())
        .isEqualTo(new BigDecimal(stored))
        .hasScaleOf(2);
  }

  private static String order(String type, String amount, String currency) {
    return """
    {"accountId": "account-1", "type": "%s", "amount": %s, "currency": "%s"}
    """
        .formatted(type, amount, currency);
  }

  private static void stubProvider(int httpStatus, String body) {
    PROVIDER.stubFor(
        post(EXECUTE_PATH)
            .willReturn(
                aResponse()
                    .withStatus(httpStatus)
                    .withHeader("Content-Type", "application/json")
                    .withBody(body)));
  }

  private static String debit() {
    return """
    {"accountId": "account-1", "type": "DEBIT", "amount": 250.50,
     "currency": "MXN", "description": "Rent"}
    """;
  }

  private HttpResponse<String> postTransaction(String body)
      throws IOException, InterruptedException {
    var request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/transactions"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
    return http.send(request, HttpResponse.BodyHandlers.ofString());
  }
}
