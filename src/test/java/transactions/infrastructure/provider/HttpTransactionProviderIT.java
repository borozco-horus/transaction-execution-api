package transactions.infrastructure.provider;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.http.Fault;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.ServerSocket;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;
import transactions.application.ProviderOutcome;
import transactions.domain.AccountId;
import transactions.domain.Transaction;
import transactions.domain.TransactionOrder;
import transactions.domain.TransactionType;

class HttpTransactionProviderIT {

  private static final String EXECUTE_PATH = "/provider/v1/execute";
  private static final JsonMapper JSON = new JsonMapper();

  private final WireMockServer wireMock = new WireMockServer(options().dynamicPort());
  private HttpTransactionProvider provider;

  @BeforeEach
  void startProvider() {
    wireMock.start();
    provider =
        new HttpTransactionProvider(
            new ProviderProperties(
                URI.create(wireMock.baseUrl()), Duration.ofSeconds(2), Duration.ofSeconds(5)));
  }

  @AfterEach
  void stopProvider() {
    wireMock.stop();
  }

  @Test
  void validApprovedResponseIsApprovedWithTheProviderValues() {
    wireMock.stubFor(
        post(EXECUTE_PATH)
            .willReturn(
                aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"transactionId": "provider-tx-1", "status": "APPROVED",
                         "balance": 2500.00, "executedAt": "2026-11-27T10:15:31.654321Z"}
                        """)));

    var outcome = provider.execute(pending());

    assertThat(outcome)
        .isEqualTo(
            new ProviderOutcome.Approved(
                "provider-tx-1",
                new BigDecimal("2500.00"),
                Instant.parse("2026-11-27T10:15:31.654321Z")));
    wireMock.verify(
        1,
        postRequestedFor(urlEqualTo(EXECUTE_PATH))
            .withHeader("Content-Type", equalTo("application/json"))
            .withRequestBody(
                equalToJson(
                    """
                    {"accountId": "account-1", "type": "CREDIT",
                     "amount": 1500.00, "currency": "MXN"}
                    """)));
  }

  @ParameterizedTest
  @CsvSource({
    "2500.00, 2500.00",
    "1000, 1000.00",
    "1E+3, 1000.00",
    "99999999999999999.99, 99999999999999999.99",
    "9.999999999999999999E+16, 99999999999999999.99",
    "1.01, 1.01"
  })
  void amountIsSentAsAPlainJsonNumberWithScaleTwo(String amount, String expectedText) {
    stubResponse(200, approvedBody("\"provider-tx-1\"", "2500.00", "\"2026-11-27T10:15:31Z\""));
    var order = new TransactionOrder(TransactionType.CREDIT, new BigDecimal(amount), "MXN");

    provider.execute(
        Transaction.pending(
            UUID.randomUUID(),
            new AccountId("account-1"),
            order,
            null,
            Instant.parse("2026-11-27T10:15:30.123456Z")));

    var sent = wireMock.findAll(postRequestedFor(urlEqualTo(EXECUTE_PATH)));
    assertThat(sent).hasSize(1);
    assertThat(sent.getFirst().getBodyAsString()).contains("\"amount\":" + expectedText + ",");
  }

  @ParameterizedTest
  @ValueSource(ints = {400, 404, 422, 429, 500, 503})
  void validRejectedResponseIsRejectedWithCodeAndMessage(int httpStatus) {
    stubRejection(httpStatus, "INSUFFICIENT_FUNDS", "Balance too low");

    assertThat(provider.execute(pending()))
        .isEqualTo(new ProviderOutcome.Rejected("INSUFFICIENT_FUNDS", "Balance too low"));
  }

  // Spec A8 and AC 17.
  @Test
  void approvedResponseWithExtraRootAndNestedFieldsIsApproved() {
    stubResponse(
        200,
        """
        {"transactionId": "provider-tx-1", "status": "APPROVED", "balance": 2500.00,
         "executedAt": "2026-11-27T10:15:31Z", "fee": 1.5, "channel": "web",
         "meta": {"region": "mx", "tags": ["a", "b"], "nested": {"level": 2}}}
        """);

    assertThat(provider.execute(pending()))
        .isEqualTo(
            new ProviderOutcome.Approved(
                "provider-tx-1", new BigDecimal("2500.00"), Instant.parse("2026-11-27T10:15:31Z")));
  }

  @ParameterizedTest
  @ValueSource(ints = {422, 503})
  void rejectedResponseWithExtraRootAndNestedFieldsIsRejected(int httpStatus) {
    stubResponse(
        httpStatus,
        """
        {"status": "REJECTED", "code": "INSUFFICIENT_FUNDS", "message": "Balance too low",
         "retryAfter": 30, "details": {"reason": "limit", "codes": [1, 2], "inner": {"x": true}}}
        """);

    assertThat(provider.execute(pending()))
        .isEqualTo(new ProviderOutcome.Rejected("INSUFFICIENT_FUNDS", "Balance too low"));
  }

  @Test
  void rejectedResponseWithoutMessageHasNoMessage() {
    stubRejection(422, "INSUFFICIENT_FUNDS", null);

    assertThat(provider.execute(pending()))
        .isEqualTo(new ProviderOutcome.Rejected("INSUFFICIENT_FUNDS", null));
  }

  @Test
  void rejectedCodeAndMessageAreTruncatedByCodePoints() {
    stubRejection(422, "C".repeat(100), "m".repeat(1000));

    assertThat(provider.execute(pending()))
        .isEqualTo(new ProviderOutcome.Rejected("C".repeat(64), "m".repeat(512)));
  }

  @Test
  void supplementaryCharactersAreCutWithoutSplittingASurrogatePair() {
    var emoji = "\uD83D\uDCB8";
    stubRejection(422, emoji.repeat(100), emoji.repeat(1000));

    assertThat(provider.execute(pending()))
        .isEqualTo(new ProviderOutcome.Rejected(emoji.repeat(64), emoji.repeat(512)));
  }

  @Test
  void nulCharactersAreRemovedBeforeTruncation() {
    var nul = "\u0000";
    stubRejection(422, nul + "C".repeat(64) + nul + "X", nul.repeat(10) + "m".repeat(513));

    assertThat(provider.execute(pending()))
        .isEqualTo(new ProviderOutcome.Rejected("C".repeat(64), "m".repeat(512)));
  }

  @ParameterizedTest
  @ValueSource(strings = {"\u0000", "\u0000\u0000"})
  void rejectedCodeEmptyAfterRemovingNulIsUnknown(String code) {
    stubRejection(422, code, "Balance too low");

    assertThat(provider.execute(pending())).isEqualTo(new ProviderOutcome.Unknown());
  }

  @ParameterizedTest
  @CsvSource({
    "2500.5, 2500.50",
    "2500.000, 2500.00",
    "-0.01, -0.01",
    "99999999999999999.99, 99999999999999999.99",
    "-99999999999999999.99, -99999999999999999.99"
  })
  void approvedBalanceRepresentableInNumeric19Scale2IsKeptAtScaleTwo(
      String balance, String expected) {
    stubResponse(200, approvedBody("\"provider-tx-1\"", balance, "\"2026-11-27T10:15:31Z\""));

    var outcome = (ProviderOutcome.Approved) provider.execute(pending());

    assertThat(outcome.balance()).isEqualTo(new BigDecimal(expected)).hasScaleOf(2);
  }

  @Test
  void approvedTransactionIdOf128CharactersIsAccepted() {
    var transactionId = "t".repeat(128);
    stubResponse(
        200, approvedBody("\"" + transactionId + "\"", "2500.00", "\"2026-11-27T10:15:31Z\""));

    assertThat(provider.execute(pending()))
        .isInstanceOfSatisfying(
            ProviderOutcome.Approved.class,
            approved -> assertThat(approved.transactionId()).isEqualTo(transactionId));
  }

  @Test
  void approvedTransactionIdLengthCountsCodePointsLikeVarchar128() {
    var transactionId = "💸".repeat(128);
    stubResponse(
        200, approvedBody("\"" + transactionId + "\"", "2500.00", "\"2026-11-27T10:15:31Z\""));

    assertThat(provider.execute(pending()))
        .isInstanceOfSatisfying(
            ProviderOutcome.Approved.class,
            approved -> assertThat(approved.transactionId()).isEqualTo(transactionId));
  }

  @Test
  void approvedExecutedAtWithAnOffsetIsNormalizedToUtc() {
    stubResponse(
        200, approvedBody("\"provider-tx-1\"", "2500.00", "\"2026-11-27T11:15:31.654321+01:00\""));

    assertThat(provider.execute(pending()))
        .isInstanceOfSatisfying(
            ProviderOutcome.Approved.class,
            approved ->
                assertThat(approved.executedAt())
                    .isEqualTo(Instant.parse("2026-11-27T10:15:31.654321Z")));
  }

  @ParameterizedTest
  @ValueSource(ints = {201, 202, 204, 299})
  void approvedBodyWithAnotherSuccessStatusIsUnknown(int httpStatus) {
    stubResponse(
        httpStatus, approvedBody("\"provider-tx-1\"", "2500.00", "\"2026-11-27T10:15:31Z\""));

    assertThat(provider.execute(pending())).isEqualTo(new ProviderOutcome.Unknown());
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(
      strings = {
        """
        {"status": "REJECTED", "transactionId": "provider-tx-1", "balance": 2500.00,
         "executedAt": "2026-11-27T10:15:31Z"}\
        """,
        """
        {"status": "approved", "transactionId": "provider-tx-1", "balance": 2500.00,
         "executedAt": "2026-11-27T10:15:31Z"}\
        """,
        """
        {"transactionId": "provider-tx-1", "balance": 2500.00,
         "executedAt": "2026-11-27T10:15:31Z"}\
        """,
        """
        {"status": "APPROVED", "balance": 2500.00, "executedAt": "2026-11-27T10:15:31Z"}\
        """,
        """
        {"status": "APPROVED", "transactionId": null, "balance": 2500.00,
         "executedAt": "2026-11-27T10:15:31Z"}\
        """,
        """
        {"status": "APPROVED", "transactionId": "", "balance": 2500.00,
         "executedAt": "2026-11-27T10:15:31Z"}\
        """,
        """
        {"status": "APPROVED", "transactionId": "   ", "balance": 2500.00,
         "executedAt": "2026-11-27T10:15:31Z"}\
        """,
        """
        {"status": "APPROVED", "transactionId": 12345, "balance": 2500.00,
         "executedAt": "2026-11-27T10:15:31Z"}\
        """,
        """
        {"status": "APPROVED", "transactionId": "provider\\u0000tx", "balance": 2500.00,
         "executedAt": "2026-11-27T10:15:31Z"}\
        """,
        """
        {"status": "APPROVED", "transactionId": "provider-tx-1",
         "executedAt": "2026-11-27T10:15:31Z"}\
        """,
        """
        {"status": "APPROVED", "transactionId": "provider-tx-1", "balance": null,
         "executedAt": "2026-11-27T10:15:31Z"}\
        """,
        """
        {"status": "APPROVED", "transactionId": "provider-tx-1", "balance": "2500.00",
         "executedAt": "2026-11-27T10:15:31Z"}\
        """,
        """
        {"status": "APPROVED", "transactionId": "provider-tx-1", "balance": 2500.001,
         "executedAt": "2026-11-27T10:15:31Z"}\
        """,
        """
        {"status": "APPROVED", "transactionId": "provider-tx-1",
         "balance": 100000000000000000.00, "executedAt": "2026-11-27T10:15:31Z"}\
        """,
        """
        {"status": "APPROVED", "transactionId": "provider-tx-1",
         "balance": -1E+30, "executedAt": "2026-11-27T10:15:31Z"}\
        """,
        """
        {"status": "APPROVED", "transactionId": "provider-tx-1", "balance": 2500.00}\
        """,
        """
        {"status": "APPROVED", "transactionId": "provider-tx-1", "balance": 2500.00,
         "executedAt": null}\
        """,
        """
        {"status": "APPROVED", "transactionId": "provider-tx-1", "balance": 2500.00,
         "executedAt": "yesterday"}\
        """,
        """
        {"status": "APPROVED", "transactionId": "provider-tx-1", "balance": 2500.00,
         "executedAt": "2026-11-27"}\
        """,
        """
        {"status": "APPROVED", "transactionId": "provider-tx-1", "balance": 2500.00,
         "executedAt": 1795774531}\
        """
      })
  void approvedResponseBreakingAnInvariantIsUnknown(String body) {
    stubResponse(200, body);

    assertThat(provider.execute(pending())).isEqualTo(new ProviderOutcome.Unknown());
  }

  // Exponents at the edge of the int range are classified, never thrown.
  @ParameterizedTest
  @ValueSource(strings = {"1E+2147483647", "-1E+2147483647"})
  void approvedBalanceWithAnExtremeExponentIsUnknown(String balance) {
    stubResponse(200, approvedBody("\"provider-tx-1\"", balance, "\"2026-11-27T10:15:31Z\""));

    assertThat(provider.execute(pending())).isEqualTo(new ProviderOutcome.Unknown());
  }

  @Test
  void approvedTransactionIdOf129CharactersIsUnknown() {
    stubResponse(
        200, approvedBody("\"" + "t".repeat(129) + "\"", "2500.00", "\"2026-11-27T10:15:31Z\""));

    assertThat(provider.execute(pending())).isEqualTo(new ProviderOutcome.Unknown());
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(
      strings = {
        """
        {"status": "APPROVED", "code": "INSUFFICIENT_FUNDS", "message": "Balance too low"}\
        """,
        """
        {"status": "rejected", "code": "INSUFFICIENT_FUNDS", "message": "Balance too low"}\
        """,
        """
        {"code": "INSUFFICIENT_FUNDS", "message": "Balance too low"}\
        """,
        """
        {"status": "REJECTED", "message": "Balance too low"}\
        """,
        """
        {"status": "REJECTED", "code": null, "message": "Balance too low"}\
        """,
        """
        {"status": "REJECTED", "code": 42, "message": "Balance too low"}\
        """,
        """
        {"status": "REJECTED", "code": "", "message": "Balance too low"}\
        """,
        """
        {"status": "REJECTED", "code": "   ", "message": "Balance too low"}\
        """,
        """
        {"status": "REJECTED", "code": "INSUFFICIENT_FUNDS", "message": 42}\
        """,
        """
        {"status": "REJECTED", "code": "INSUFFICIENT_FUNDS", "message": {"text": "low"}}\
        """
      })
  void errorResponseWithoutAValidRejectedBodyIsUnknown(String body) {
    for (int httpStatus : new int[] {422, 429, 500}) {
      stubResponse(httpStatus, body);

      assertThat(provider.execute(pending()))
          .as("HTTP %d", httpStatus)
          .isEqualTo(new ProviderOutcome.Unknown());
    }
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(
      strings = {
        "",
        "not json",
        "{\"status\": \"REJECTED\", \"code\": ",
        "{\"status\": \"REJECTED\", \"code\": \"INSUFFICIENT_FUNDS\"} trailing",
        "null",
        "[]",
        "\"REJECTED\""
      })
  void errorResponseWithAnEmptyOrUnparseableBodyIsUnknown(String body) {
    for (int httpStatus : new int[] {400, 422, 429, 500, 503}) {
      stubResponse(httpStatus, body);

      assertThat(provider.execute(pending()))
          .as("HTTP %d", httpStatus)
          .isEqualTo(new ProviderOutcome.Unknown());
    }
  }

  @Test
  void errorResponseWithAnHtmlBodyIsUnknown() {
    wireMock.stubFor(
        post(EXECUTE_PATH)
            .willReturn(
                aResponse()
                    .withStatus(502)
                    .withHeader("Content-Type", "text/html")
                    .withBody("<html><body>Bad Gateway</body></html>")));

    assertThat(provider.execute(pending())).isEqualTo(new ProviderOutcome.Unknown());
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(
      strings = {
        "",
        "not json",
        "{\"status\": \"APPROVED\", \"transactionId\": ",
        "{\"status\": \"APPROVED\", \"transactionId\": \"provider-tx-1\","
            + " \"balance\": 2500.00, \"executedAt\": \"2026-11-27T10:15:31Z\"} trailing",
        "{\"status\": \"APPROVED\", \"transactionId\": \"provider-tx-1\","
            + " \"balance\": 2500.00, \"executedAt\": \"2026-11-27T10:15:31Z\"}"
            + " {\"status\": \"APPROVED\"}",
        "null",
        "[]"
      })
  void okResponseWithAnEmptyOrUnparseableBodyIsUnknown(String body) {
    stubResponse(200, body);

    assertThat(provider.execute(pending())).isEqualTo(new ProviderOutcome.Unknown());
  }

  @ParameterizedTest
  @ValueSource(ints = {301, 302, 303, 307, 308})
  void redirectIsUnknownAndNotFollowed(int httpStatus) {
    var target = "/redirect-target";
    wireMock.stubFor(
        any(urlEqualTo(target))
            .willReturn(
                aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        approvedBody("\"provider-tx-1\"", "2500.00", "\"2026-11-27T10:15:31Z\""))));
    wireMock.stubFor(
        post(EXECUTE_PATH)
            .willReturn(
                aResponse()
                    .withStatus(httpStatus)
                    .withHeader("Location", wireMock.baseUrl() + target)
                    // A valid APPROVED body: only the status code may make this UNKNOWN.
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        approvedBody("\"provider-tx-1\"", "2500.00", "\"2026-11-27T10:15:31Z\""))));

    var outcome = provider.execute(pending());

    wireMock.verify(0, anyRequestedFor(urlEqualTo(target)));
    assertThat(outcome).isEqualTo(new ProviderOutcome.Unknown());
    wireMock.verify(1, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
  }

  @ParameterizedTest
  @ValueSource(ints = {429, 500, 503})
  void errorResponseIsRequestedExactlyOnce(int httpStatus) {
    stubRejection(httpStatus, "TRY_LATER", "Provider busy");

    provider.execute(pending());

    wireMock.verify(1, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
  }

  @Test
  @Timeout(10)
  void responseSlowerThanTheResponseTimeoutIsUnknownAndRequestedOnce() {
    wireMock.stubFor(
        post(EXECUTE_PATH)
            .willReturn(
                aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        approvedBody("\"provider-tx-1\"", "2500.00", "\"2026-11-27T10:15:31Z\""))
                    .withFixedDelay(2_000)));

    var outcome = shortTimeoutProvider(URI.create(wireMock.baseUrl())).execute(pending());

    wireMock.verify(1, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
    assertThat(outcome).isEqualTo(new ProviderOutcome.Unknown());
  }

  @Test
  @Timeout(10)
  void bodySlowerThanTheResponseTimeoutIsUnknownAndRequestedOnce() {
    wireMock.stubFor(
        post(EXECUTE_PATH)
            .willReturn(
                aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        approvedBody("\"provider-tx-1\"", "2500.00", "\"2026-11-27T10:15:31Z\""))
                    .withChunkedDribbleDelay(10, 3_000)));

    var started = System.nanoTime();
    var outcome = shortTimeoutProvider(URI.create(wireMock.baseUrl())).execute(pending());
    var elapsed = Duration.ofNanos(System.nanoTime() - started);

    wireMock.verify(1, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
    assertThat(outcome).isEqualTo(new ProviderOutcome.Unknown());
    assertThat(elapsed).isLessThan(Duration.ofSeconds(2));
  }

  // The configured response timeout is the one applied: a 300 ms answer is too slow for a
  // provider configured with 100 ms and arrives in time for one configured with 1500 ms.
  @Test
  @Timeout(10)
  void configuredResponseTimeoutDecidesWhetherASlowAnswerIsAccepted() {
    wireMock.stubFor(
        post(EXECUTE_PATH)
            .willReturn(
                aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        approvedBody("\"provider-tx-1\"", "2500.00", "\"2026-11-27T10:15:31Z\""))
                    .withFixedDelay(300)));
    var baseUrl = URI.create(wireMock.baseUrl());
    var impatient =
        new HttpTransactionProvider(
            new ProviderProperties(baseUrl, Duration.ofSeconds(2), Duration.ofMillis(100)));
    var patient =
        new HttpTransactionProvider(
            new ProviderProperties(baseUrl, Duration.ofSeconds(2), Duration.ofMillis(1500)));

    assertThat(impatient.execute(pending())).isEqualTo(new ProviderOutcome.Unknown());
    assertThat(patient.execute(pending())).isInstanceOf(ProviderOutcome.Approved.class);
  }

  @ParameterizedTest
  @EnumSource(Fault.class)
  @Timeout(10)
  void connectionDroppedAfterTheRequestArrivedIsUnknownAndRequestedOnce(Fault fault) {
    wireMock.stubFor(post(EXECUTE_PATH).willReturn(aResponse().withFault(fault)));

    var outcome = provider.execute(pending());

    wireMock.verify(1, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
    assertThat(outcome).isEqualTo(new ProviderOutcome.Unknown());
  }

  @Test
  @Timeout(10)
  void refusedConnectionIsNotReached() throws IOException {
    int closedPort;
    try (var socket = new ServerSocket(0)) {
      closedPort = socket.getLocalPort();
    }

    var outcome =
        shortTimeoutProvider(URI.create("http://localhost:" + closedPort)).execute(pending());

    assertThat(outcome).isEqualTo(new ProviderOutcome.NotReached());
  }

  @Test
  @Timeout(10)
  void unresolvableHostIsNotReached() {
    // RFC 6761: .invalid never resolves.
    var outcome = shortTimeoutProvider(URI.create("http://provider.invalid")).execute(pending());

    assertThat(outcome).isEqualTo(new ProviderOutcome.NotReached());
  }

  private static HttpTransactionProvider shortTimeoutProvider(URI baseUrl) {
    return new HttpTransactionProvider(
        new ProviderProperties(baseUrl, Duration.ofMillis(500), Duration.ofMillis(500)));
  }

  @Test
  void rejectedResponseWithNullMessageHasNoMessage() {
    stubResponse(
        422,
        """
        {"status": "REJECTED", "code": "INSUFFICIENT_FUNDS", "message": null}\
        """);

    assertThat(provider.execute(pending()))
        .isEqualTo(new ProviderOutcome.Rejected("INSUFFICIENT_FUNDS", null));
  }

  private static String approvedBody(String transactionId, String balance, String executedAt) {
    return """
    {"status": "APPROVED", "transactionId": %s, "balance": %s, "executedAt": %s}\
    """
        .formatted(transactionId, balance, executedAt);
  }

  private void stubResponse(int httpStatus, String body) {
    wireMock.stubFor(
        post(EXECUTE_PATH)
            .willReturn(
                aResponse()
                    .withStatus(httpStatus)
                    .withHeader("Content-Type", "application/json")
                    .withBody(body)));
  }

  private void stubRejection(int httpStatus, String code, String message) {
    var body = JSON.createObjectNode().put("status", "REJECTED").put("code", code);
    if (message != null) {
      body.put("message", message);
    }
    wireMock.stubFor(
        post(EXECUTE_PATH)
            .willReturn(
                aResponse()
                    .withStatus(httpStatus)
                    .withHeader("Content-Type", "application/json")
                    .withBody(JSON.writeValueAsString(body))));
  }

  private static Transaction pending() {
    return Transaction.pending(
        UUID.randomUUID(),
        new AccountId("account-1"),
        new TransactionOrder(TransactionType.CREDIT, new BigDecimal("1500.00"), "MXN"),
        "Payroll",
        Instant.parse("2026-11-27T10:15:30.123456Z"));
  }
}
