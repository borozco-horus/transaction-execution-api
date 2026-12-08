package transactions.api;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.github.tomakehurst.wiremock.WireMockServer;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import transactions.TestcontainersConfiguration;
import transactions.api.request.ExecuteTransactionRequest;
import transactions.application.command.TransactionCommandRepository;
import transactions.domain.AccountId;
import transactions.domain.TransactionStatus;
import transactions.domain.TransactionType;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ExecuteTransactionApiIT {

  private static final String EXECUTE_PATH = "/provider/v1/execute";
  private static final String EMOJI = "\uD83D\uDCB8";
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
  ExecuteTransactionApiIT(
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
    assertThat(body.get("createdAt").stringValue())
        .matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,6})?Z");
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
    "10.001, INVALID_AMOUNT_SCALE",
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

  @ParameterizedTest(name = "{0}")
  @MethodSource("malformedRequests")
  void malformedRequestReturns400ProblemAndStoresNothing(
      String name, String requestBody, String code, String field) throws Exception {
    var response = postTransaction(requestBody);

    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(response.headers().firstValue("Content-Type"))
        .hasValueSatisfying(value -> assertThat(value).startsWith("application/problem+json"));
    JsonNode body = json.readTree(response.body());
    assertThat(body.get("status").intValue()).isEqualTo(400);
    assertThat(body.get("code").stringValue()).isEqualTo(code);
    if (field == null) {
      assertThat(body.has("field")).isFalse();
    } else {
      assertThat(body.get("field").stringValue()).isEqualTo(field);
    }
    assertThat(body.has("transactionId")).isFalse();
    PROVIDER.verify(0, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
    assertThat(jdbc.sql("SELECT count(*) FROM transactions").query(Long.class).single()).isZero();
  }

  static Stream<Arguments> malformedRequests() {
    var valid =
        """
        "accountId": "account-1", "type": "CREDIT", "amount": 1500.00, "currency": "MXN"\
        """;
    return Stream.of(
        Arguments.of("empty body", "", "MALFORMED_REQUEST", null),
        Arguments.of("truncated JSON", "{\"accountId\": \"account-1\",", "MALFORMED_REQUEST", null),
        Arguments.of("not JSON", "not json", "MALFORMED_REQUEST", null),
        Arguments.of("JSON array", "[]", "MALFORMED_REQUEST", null),
        Arguments.of("JSON null", "null", "MALFORMED_REQUEST", null),
        Arguments.of("JSON string", "\"CREDIT\"", "MALFORMED_REQUEST", null),
        Arguments.of("unknown field", "{" + valid + ", \"extra\": 1}", "UNKNOWN_FIELD", "extra"),
        Arguments.of(
            "lowercase type",
            "{" + valid.replace("\"CREDIT\"", "\"credit\"") + "}",
            "INVALID_FIELD_VALUE",
            "type"),
        Arguments.of(
            "mixed-case type",
            "{" + valid.replace("\"CREDIT\"", "\"Credit\"") + "}",
            "INVALID_FIELD_VALUE",
            "type"),
        Arguments.of(
            "unsupported type",
            "{" + valid.replace("\"CREDIT\"", "\"TRANSFER\"") + "}",
            "INVALID_FIELD_VALUE",
            "type"),
        Arguments.of(
            "empty type",
            "{" + valid.replace("\"CREDIT\"", "\"\"") + "}",
            "INVALID_FIELD_VALUE",
            "type"),
        Arguments.of(
            "numeric type",
            "{" + valid.replace("\"CREDIT\"", "1") + "}",
            "INVALID_FIELD_VALUE",
            "type"),
        Arguments.of(
            "missing accountId",
            "{\"type\": \"CREDIT\", \"amount\": 1500.00, \"currency\": \"MXN\"}",
            "MISSING_FIELD",
            "accountId"),
        Arguments.of(
            "null accountId",
            "{" + valid.replace("\"account-1\"", "null") + "}",
            "MISSING_FIELD",
            "accountId"),
        Arguments.of(
            "empty accountId",
            "{" + valid.replace("\"account-1\"", "\"\"") + "}",
            "MISSING_FIELD",
            "accountId"),
        Arguments.of(
            "blank accountId",
            "{" + valid.replace("\"account-1\"", "\"   \"") + "}",
            "MISSING_FIELD",
            "accountId"),
        Arguments.of(
            "missing type",
            "{\"accountId\": \"account-1\", \"amount\": 1500.00, \"currency\": \"MXN\"}",
            "MISSING_FIELD",
            "type"),
        Arguments.of(
            "null type", "{" + valid.replace("\"CREDIT\"", "null") + "}", "MISSING_FIELD", "type"),
        Arguments.of(
            "missing amount",
            "{\"accountId\": \"account-1\", \"type\": \"CREDIT\", \"currency\": \"MXN\"}",
            "MISSING_FIELD",
            "amount"),
        Arguments.of(
            "null amount", "{" + valid.replace("1500.00", "null") + "}", "MISSING_FIELD", "amount"),
        Arguments.of(
            "missing currency",
            "{\"accountId\": \"account-1\", \"type\": \"CREDIT\", \"amount\": 1500.00}",
            "MISSING_FIELD",
            "currency"),
        Arguments.of(
            "empty currency",
            "{" + valid.replace("\"MXN\"", "\"\"") + "}",
            "MISSING_FIELD",
            "currency"),
        Arguments.of(
            "blank currency",
            "{" + valid.replace("\"MXN\"", "\"  \"") + "}",
            "MISSING_FIELD",
            "currency"),
        Arguments.of(
            "amount as string",
            "{" + valid.replace("1500.00", "\"1500.00\"") + "}",
            "INVALID_FIELD_VALUE",
            "amount"),
        Arguments.of(
            "amount as boolean",
            "{" + valid.replace("1500.00", "true") + "}",
            "INVALID_FIELD_VALUE",
            "amount"),
        Arguments.of(
            "numeric accountId",
            "{" + valid.replace("\"account-1\"", "123") + "}",
            "INVALID_FIELD_VALUE",
            "accountId"),
        Arguments.of(
            "boolean accountId",
            "{" + valid.replace("\"account-1\"", "true") + "}",
            "INVALID_FIELD_VALUE",
            "accountId"),
        Arguments.of(
            "numeric currency",
            "{" + valid.replace("\"MXN\"", "1") + "}",
            "INVALID_FIELD_VALUE",
            "currency"),
        Arguments.of(
            "numeric description",
            "{" + valid + ", \"description\": 5}",
            "INVALID_FIELD_VALUE",
            "description"),
        Arguments.of(
            "decimal description",
            "{" + valid + ", \"description\": 1.5}",
            "INVALID_FIELD_VALUE",
            "description"),
        Arguments.of(
            "exponent beyond int",
            "{" + valid.replace("1500.00", "1E+2147483648") + "}",
            "INVALID_FIELD_VALUE",
            "amount"),
        Arguments.of(
            "duplicate key", "{" + valid + ", \"amount\": 1.00}", "MALFORMED_REQUEST", null),
        Arguments.of(
            "long unknown field",
            "{" + valid + ", \"" + "x".repeat(100) + "\": 1}",
            "UNKNOWN_FIELD",
            "x".repeat(64)));
  }

  @ParameterizedTest(name = "{0} -> {1}")
  @CsvSource({"1e3, 1000.00", "1E3, 1000.00", "1500.0, 1500.00"})
  void amountWrittenWithAnExponentOrOneDecimalIsAcceptedAsANumber(String amount, String returned)
      throws Exception {
    stubProvider(
        200,
        """
        {"transactionId": "provider-tx-1", "status": "APPROVED",
         "balance": 2500.00, "executedAt": "2026-11-27T10:15:31Z"}
        """);

    var response = postTransaction(order("CREDIT", amount, "MXN"));

    assertThat(response.statusCode()).isEqualTo(201);
    assertThat(response.body()).contains("\"amount\":" + returned + ",");
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      value = {"text/plain", "application/xml", "NONE"},
      nullValues = "NONE")
  void nonJsonContentTypeReturns415ProblemAndStoresNothing(String contentType) throws Exception {
    var builder =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/transactions"))
            .POST(HttpRequest.BodyPublishers.ofString(order("CREDIT", "1500.00", "MXN")));
    if (contentType != null) {
      builder.header("Content-Type", contentType);
    }

    var response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());

    assertThat(response.statusCode()).isEqualTo(415);
    assertThat(response.headers().firstValue("Content-Type"))
        .hasValueSatisfying(value -> assertThat(value).startsWith("application/problem+json"));
    JsonNode body = json.readTree(response.body());
    assertThat(body.get("status").intValue()).isEqualTo(415);
    assertThat(body.get("code").stringValue()).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
    PROVIDER.verify(0, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
    assertThat(jdbc.sql("SELECT count(*) FROM transactions").query(Long.class).single()).isZero();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("tooLongFields")
  void fieldLongerThanItsColumnReturns400ProblemAndStoresNothing(
      String name, String field, String value) throws Exception {
    var request = validRequest().put(field, value);

    var response = postTransaction(json.writeValueAsString(request));

    assertThat(response.statusCode()).isEqualTo(400);
    JsonNode body = json.readTree(response.body());
    assertThat(body.get("code").stringValue()).isEqualTo("FIELD_TOO_LONG");
    assertThat(body.get("field").stringValue()).isEqualTo(field);
    assertThat(response.body()).doesNotContain(value);
    PROVIDER.verify(0, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
    assertThat(jdbc.sql("SELECT count(*) FROM transactions").query(Long.class).single()).isZero();
  }

  static Stream<Arguments> tooLongFields() {
    return Stream.of(
        Arguments.of("accountId of 65", "accountId", "a".repeat(65)),
        Arguments.of("accountId of 65 emoji", "accountId", EMOJI.repeat(65)),
        Arguments.of("description of 256", "description", "d".repeat(256)),
        Arguments.of("description of 256 emoji", "description", EMOJI.repeat(256)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("fieldsAtTheirColumnLimit")
  void fieldAtItsColumnLimitIsStoredAndReturnedUnchanged(String name, String field, String value)
      throws Exception {
    stubApproved();

    var response = postTransaction(json.writeValueAsString(validRequest().put(field, value)));

    assertThat(response.statusCode()).isEqualTo(201);
    JsonNode body = json.readTree(response.body());
    assertThat(body.get(field).stringValue()).isEqualTo(value);
    var stored = repository.findById(UUID.fromString(body.get("id").stringValue())).orElseThrow();
    assertThat(field.equals("accountId") ? stored.accountId() : stored.description())
        .isEqualTo(value);
  }

  static Stream<Arguments> fieldsAtTheirColumnLimit() {
    return Stream.of(
        Arguments.of("accountId of 64", "accountId", "a".repeat(64)),
        Arguments.of("accountId of 64 emoji", "accountId", EMOJI.repeat(64)),
        Arguments.of("description of 255", "description", "d".repeat(255)),
        Arguments.of("description of 255 emoji", "description", EMOJI.repeat(255)),
        Arguments.of("empty description", "description", ""));
  }

  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("nulCharacters")
  void nulCharacterInATextFieldReturns400ProblemAndStoresNothing(
      String field, String position, String value) throws Exception {
    var requestBody = json.writeValueAsString(validRequest().put(field, value));
    assertThat(requestBody).contains("\\u0000");

    var response = postTransaction(requestBody);

    assertThat(response.statusCode()).isEqualTo(400);
    JsonNode body = json.readTree(response.body());
    assertThat(body.get("code").stringValue()).isEqualTo("INVALID_FIELD_VALUE");
    assertThat(body.get("field").stringValue()).isEqualTo(field);
    assertThat(response.body()).doesNotContain("\\u0000");
    PROVIDER.verify(0, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
    assertThat(jdbc.sql("SELECT count(*) FROM transactions").query(Long.class).single()).isZero();
  }

  @ParameterizedTest(name = "[{0}]")
  @ValueSource(strings = {" CREDIT", "CREDIT ", "\tCREDIT", "\u0000CREDIT", "CREDIT\u0000"})
  void typeWithSurroundingWhitespaceOrNulIsNotTrimmed(String type) throws Exception {
    var response = postTransaction(json.writeValueAsString(validRequest().put("type", type)));

    assertThat(response.statusCode()).isEqualTo(400);
    JsonNode body = json.readTree(response.body());
    assertThat(body.get("code").stringValue()).isEqualTo("INVALID_FIELD_VALUE");
    assertThat(body.get("field").stringValue()).isEqualTo("type");
    assertThat(body.get("detail").stringValue()).isEqualTo("type must be CREDIT or DEBIT.");
    PROVIDER.verify(0, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
    assertThat(jdbc.sql("SELECT count(*) FROM transactions").query(Long.class).single()).isZero();
  }

  static Stream<Arguments> nulCharacters() {
    var nul = "\u0000";
    var values =
        Map.of(
            "accountId", "account-1",
            "currency", "MXN",
            "description", "Payroll",
            "type", "CREDIT");
    return values.entrySet().stream()
        .sorted(Map.Entry.comparingByKey())
        .flatMap(entry -> {
          var field = entry.getKey();
          var value = entry.getValue();
          var middle = value.length() / 2;
          return Stream.of(
              Arguments.of(field, "at the start", nul + value),
              Arguments.of(
                  field,
                  "in the middle",
                  value.substring(0, middle) + nul + value.substring(middle)),
              Arguments.of(field, "at the end", value + nul),
              Arguments.of(field, "alone", nul));
        });
  }

  // A database error that is not a connection failure (here a CHECK violation on the PENDING
  // insert) is not "unavailable": it is a 500, and PostgreSQL's message, which echoes the row,
  // must reach neither the response nor any log line.
  @Test
  void unexpectedErrorReturns500ProblemAndLogsOnlyTheExceptionType() throws Exception {
    var accountId = "acct-7Q2X-secret";
    var amount = "4321.09";
    var description = "desc-K9Z-secret";
    jdbc.sql(
            "ALTER TABLE transactions ADD CONSTRAINT test_reject_account"
                + " CHECK (account_id <> '"
                + accountId
                + "')")
        .update();
    var logs = new ListAppender<ILoggingEvent>();
    logs.start();
    var root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    root.addAppender(logs);
    try {
      var request =
          validRequest()
              .put("accountId", accountId)
              .put("amount", new BigDecimal(amount))
              .put("description", description);

      var response = postTransaction(json.writeValueAsString(request));

      assertThat(response.statusCode()).isEqualTo(500);
      assertThat(response.headers().firstValue("Content-Type"))
          .hasValueSatisfying(value -> assertThat(value).startsWith("application/problem+json"));
      JsonNode body = json.readTree(response.body());
      assertThat(body.get("status").intValue()).isEqualTo(500);
      assertThat(body.get("code").stringValue()).isEqualTo("INTERNAL_ERROR");
      assertThat(body.get("detail").stringValue()).isEqualTo("An unexpected error occurred.");
      assertThat(response.body())
          .doesNotContain(accountId, amount, description)
          .doesNotContain("Exception", "trace", "SQL", "constraint");
      PROVIDER.verify(0, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
      assertThat(jdbc.sql("SELECT count(*) FROM transactions").query(Long.class).single()).isZero();
      assertThat(logs.list)
          .allSatisfy(
              event -> assertThat(rendered(event)).doesNotContain(accountId, amount, description));
      assertThat(logs.list)
          .filteredOn(event -> event.getLevel() == Level.ERROR)
          .singleElement()
          .satisfies(event -> {
            var lines = event.getFormattedMessage().lines().toList();
            assertThat(lines.getFirst())
                .isEqualTo(
                    "Unexpected error:"
                        + " errorType=org.springframework.dao.DataIntegrityViolationException,"
                        + " rootCauseType=org.postgresql.util.PSQLException, sqlState=23514");
            assertThat(lines.subList(1, lines.size()))
                .isNotEmpty()
                .hasSizeLessThanOrEqualTo(50)
                .allSatisfy(line -> assertThat(line).matches("at [\\w.$<>]+\\.[\\w$<>]+:-?\\d+"));
          });
      assertThat(logs.list)
          .filteredOn(event -> event.getLevel() == Level.ERROR)
          .allSatisfy(event -> assertThat(event.getThrowableProxy()).isNull());
    } finally {
      root.detachAppender(logs);
      jdbc.sql("ALTER TABLE transactions DROP CONSTRAINT test_reject_account").update();
    }
  }

  // Spec D10 and AC 27: a failed final save leaves the row PENDING and the answer is 202 PENDING.
  // The trigger's message carries the accountId, so it must not reach the log.
  @Test
  void failedFinalSaveReturns202PendingAndLogsWithoutRowValues() throws Exception {
    var accountId = "acct-3M8R-secret";
    var amount = "2468.13";
    var description = "desc-P4W-secret";
    stubApproved();
    jdbc.sql(
            """
            CREATE FUNCTION test_block_final_update() RETURNS trigger LANGUAGE plpgsql AS $$
            BEGIN
              RAISE EXCEPTION 'final update blocked for %', NEW.account_id;
            END
            $$
            """)
        .update();
    jdbc.sql(
            "CREATE TRIGGER test_block_final_update BEFORE UPDATE ON transactions"
                + " FOR EACH ROW EXECUTE FUNCTION test_block_final_update()")
        .update();
    var logs = new ListAppender<ILoggingEvent>();
    logs.start();
    var root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    root.addAppender(logs);
    try {
      var request =
          validRequest()
              .put("accountId", accountId)
              .put("amount", new BigDecimal(amount))
              .put("description", description);

      var response = postTransaction(json.writeValueAsString(request));

      assertThat(response.statusCode()).isEqualTo(202);
      assertThat(response.headers().firstValue("Content-Type"))
          .hasValueSatisfying(value -> assertThat(value).startsWith("application/json"));
      JsonNode body = json.readTree(response.body());
      assertThat(body.get("status").stringValue()).isEqualTo("PENDING");
      var id = UUID.fromString(body.get("id").stringValue());
      assertThat(body.get("providerTransactionId").isNull()).isTrue();
      assertThat(body.get("balanceAfter").isNull()).isTrue();
      assertThat(body.get("executedAt").isNull()).isTrue();
      var stored = repository.findById(id).orElseThrow();
      assertThat(stored.status()).isEqualTo(TransactionStatus.PENDING);
      assertThat(stored.providerTransactionId()).isNull();
      PROVIDER.verify(1, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
      assertThat(logs.list)
          .allSatisfy(event ->
              assertThat(rendered(event))
                  .doesNotContain(accountId, amount, description)
                  .doesNotContain("final update blocked"));
      assertThat(logs.list)
          .filteredOn(event -> event.getLevel() == Level.ERROR)
          .singleElement()
          .satisfies(event -> {
            assertThat(event.getThrowableProxy()).isNull();
            assertThat(event.getFormattedMessage())
                .matches(
                    "Final save failed, transaction stays PENDING: id="
                        + id
                        + ", outcome=EXECUTED, providerTransactionId=provider-tx-1,"
                        + " errorType=[a-zA-Z0-9_.$]+");
          });
    } finally {
      root.detachAppender(logs);
      jdbc.sql("DROP TRIGGER IF EXISTS test_block_final_update ON transactions").update();
      jdbc.sql("DROP FUNCTION IF EXISTS test_block_final_update()").update();
    }
    assertThat(
            jdbc.sql("SELECT count(*) FROM pg_trigger WHERE tgname = 'test_block_final_update'")
                .query(Long.class)
                .single())
        .isZero();
    assertThat(
            jdbc.sql("SELECT count(*) FROM pg_proc WHERE proname = 'test_block_final_update'")
                .query(Long.class)
                .single())
        .isZero();
  }

  // The message plus the class and message of every exception in the cause chain.
  private static String rendered(ILoggingEvent event) {
    var text = new StringBuilder(event.getFormattedMessage());
    for (var proxy = event.getThrowableProxy(); proxy != null; proxy = proxy.getCause()) {
      text.append('\n').append(proxy.getClassName()).append(": ").append(proxy.getMessage());
    }
    return text.toString();
  }

  @Test
  void unknownPathIsStill404() throws Exception {
    var response =
        http.send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/does-not-exist"))
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());

    assertThat(response.statusCode()).isEqualTo(404);
  }

  @Test
  void unsupportedMethodIsStill405WithAllowHeader() throws Exception {
    var response =
        http.send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/transactions"))
                .PUT(HttpRequest.BodyPublishers.ofString("{}"))
                .header("Content-Type", "application/json")
                .build(),
            HttpResponse.BodyHandlers.ofString());

    assertThat(response.statusCode()).isEqualTo(405);
    assertThat(response.headers().firstValue("Allow"))
        .hasValueSatisfying(allow -> assertThat(allow).contains("POST"));
  }

  @Test
  void absentDescriptionIsStoredAndReturnedAsNull() throws Exception {
    stubApproved();
    var request = validRequest();
    request.remove("description");

    assertStoredAndReturnedDescriptionIsNull(postTransaction(json.writeValueAsString(request)));
  }

  @Test
  void nullDescriptionIsStoredAndReturnedAsNull() throws Exception {
    stubApproved();
    var request = validRequest().putNull("description");

    assertStoredAndReturnedDescriptionIsNull(postTransaction(json.writeValueAsString(request)));
  }

  @Test
  void requestLimitsMatchTheColumnsOfTheSchema() {
    var limits =
        jdbc.sql(
                """
                SELECT column_name, character_maximum_length
                FROM information_schema.columns
                WHERE table_name = 'transactions'
                  AND column_name IN ('account_id', 'description')
                """)
            .query((rs, n) -> Map.entry(rs.getString(1), rs.getInt(2)))
            .list();

    assertThat(limits)
        .containsExactlyInAnyOrder(
            Map.entry("account_id", AccountId.MAX_LENGTH),
            Map.entry("description", ExecuteTransactionRequest.MAX_DESCRIPTION_LENGTH));
  }

  private void assertStoredAndReturnedDescriptionIsNull(HttpResponse<String> response) {
    assertThat(response.statusCode()).isEqualTo(201);
    JsonNode body = json.readTree(response.body());
    assertThat(body.get("description").isNull()).isTrue();
    var stored = repository.findById(UUID.fromString(body.get("id").stringValue())).orElseThrow();
    assertThat(stored.description()).isNull();
  }

  private ObjectNode validRequest() {
    return json.createObjectNode()
        .put("accountId", "account-1")
        .put("type", "CREDIT")
        .put("amount", new BigDecimal("1500.00"))
        .put("currency", "MXN")
        .put("description", "Payroll");
  }

  private static void stubApproved() {
    stubProvider(
        200,
        """
        {"transactionId": "provider-tx-1", "status": "APPROVED",
         "balance": 2500.00, "executedAt": "2026-11-27T10:15:31Z"}
        """);
  }

  // Spec A5 and AC 36: from the HTTP request to the raw body the provider receives.
  @ParameterizedTest(name = "{0} -> {1}")
  @CsvSource({
    "10.000, 10.00",
    "1e3, 1000.00",
    "1500.0, 1500.00",
    "99999999999999999.99, 99999999999999999.99"
  })
  void providerReceivesTheAmountAsAPlainNumberWithScaleTwo(String amount, String sent)
      throws Exception {
    stubApproved();

    postTransaction(order("CREDIT", amount, "MXN"));

    var requests = PROVIDER.findAll(postRequestedFor(urlEqualTo(EXECUTE_PATH)));
    assertThat(requests).hasSize(1);
    assertThat(requests.getFirst().getBodyAsString())
        .contains("\"amount\":" + sent + ",")
        .doesNotContainIgnoringCase("e+");
  }

  // Spec A8 and AC 17: unknown provider fields, at the root or nested, are ignored.
  @Test
  void approvedProviderResponseWithExtraFieldsIsExecuted() throws Exception {
    stubProvider(
        200,
        """
        {"transactionId": "provider-tx-1", "status": "APPROVED", "balance": 2500.00,
         "executedAt": "2026-11-27T10:15:31Z", "fee": 1.5, "channel": "web",
         "meta": {"region": "mx", "tags": ["a", "b"], "nested": {"level": 2}}}
        """);

    var response = postTransaction(order("CREDIT", "1500.00", "MXN"));

    assertThat(response.statusCode()).isEqualTo(201);
    JsonNode body = json.readTree(response.body());
    assertThat(body.get("status").stringValue()).isEqualTo("EXECUTED");
    assertThat(body.get("providerTransactionId").stringValue()).isEqualTo("provider-tx-1");
    assertThat(response.body()).doesNotContain("fee", "meta", "channel");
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
