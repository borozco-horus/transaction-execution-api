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
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.http.Fault;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;
import transactions.application.command.ProviderOutcome;
import transactions.domain.AccountId;
import transactions.domain.Transaction;
import transactions.domain.TransactionOrder;
import transactions.domain.TransactionType;

class HttpTransactionProviderIT {

  private static final String EXECUTE_PATH = "/provider/v1/execute";
  private static final JsonMapper JSON = new JsonMapper();
  private static final Duration OPEN = Duration.ofSeconds(10);
  private static final Duration SHORT_OPEN = Duration.ofMillis(300);

  private final WireMockServer wireMock = new WireMockServer(options().dynamicPort());
  private final List<Runnable> logAppenders = new ArrayList<>();
  private HttpTransactionProvider provider;

  @BeforeEach
  void startProvider() {
    wireMock.start();
    provider =
        provider(
            new ProviderProperties(
                URI.create(wireMock.baseUrl()),
                Duration.ofSeconds(2),
                Duration.ofSeconds(5),
                50,
                new ProviderProperties.CircuitBreaker(20, 10, 50, Duration.ofSeconds(10), 3)));
  }

  @AfterEach
  void stopProvider() {
    logAppenders.forEach(Runnable::run);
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

    assertThat(provider.execute(pending())).isInstanceOf(ProviderOutcome.Unknown.class);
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

    assertThat(provider.execute(pending())).isInstanceOf(ProviderOutcome.Unknown.class);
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

    assertThat(provider.execute(pending())).isInstanceOf(ProviderOutcome.Unknown.class);
  }

  // Exponents at the edge of the int range are classified, never thrown.
  @ParameterizedTest
  @ValueSource(strings = {"1E+2147483647", "-1E+2147483647"})
  void approvedBalanceWithAnExtremeExponentIsUnknown(String balance) {
    stubResponse(200, approvedBody("\"provider-tx-1\"", balance, "\"2026-11-27T10:15:31Z\""));

    assertThat(provider.execute(pending())).isInstanceOf(ProviderOutcome.Unknown.class);
  }

  @Test
  void approvedTransactionIdOf129CharactersIsUnknown() {
    stubResponse(
        200, approvedBody("\"" + "t".repeat(129) + "\"", "2500.00", "\"2026-11-27T10:15:31Z\""));

    assertThat(provider.execute(pending())).isInstanceOf(ProviderOutcome.Unknown.class);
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
          .isInstanceOf(ProviderOutcome.Unknown.class);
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
          .isInstanceOf(ProviderOutcome.Unknown.class);
    }
  }

  // Spec D10, AC 71: the cause type of an answer is http- and its status, nothing of the body.
  @Test
  void errorResponseWithoutAValidBodyCarriesTheStatusAsTheCause() {
    wireMock.stubFor(
        post(EXECUTE_PATH).willReturn(aResponse().withStatus(502).withBody("secret body text")));

    assertThat(provider.execute(pending())).isEqualTo(new ProviderOutcome.Unknown("http-502"));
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

    assertThat(provider.execute(pending())).isInstanceOf(ProviderOutcome.Unknown.class);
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

    assertThat(provider.execute(pending())).isInstanceOf(ProviderOutcome.Unknown.class);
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
    assertThat(outcome).isInstanceOf(ProviderOutcome.Unknown.class);
    wireMock.verify(1, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
  }

  @ParameterizedTest
  @ValueSource(ints = {429, 500, 503})
  void errorResponseIsRequestedExactlyOnce(int httpStatus) {
    stubRejection(httpStatus, "TRY_LATER", "Provider busy");

    provider.execute(pending());

    wireMock.verify(1, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
  }

  // Spec D10, AC 71: the cause type of an I/O failure is the class name of the exception.
  @Test
  @Timeout(10)
  void responseTimeoutCarriesTheTimeoutExceptionClassAsTheCause() {
    wireMock.stubFor(
        post(EXECUTE_PATH).willReturn(aResponse().withStatus(200).withFixedDelay(2_000)));

    var outcome = shortTimeoutProvider(URI.create(wireMock.baseUrl())).execute(pending());

    assertThat(outcome)
        .isEqualTo(new ProviderOutcome.Unknown("java.net.http.HttpTimeoutException"));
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
    assertThat(outcome).isInstanceOf(ProviderOutcome.Unknown.class);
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
    assertThat(outcome).isInstanceOf(ProviderOutcome.Unknown.class);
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
    var impatient = provider(providerProperties(baseUrl, Duration.ofMillis(100)));
    var patient = provider(providerProperties(baseUrl, Duration.ofMillis(1500)));

    assertThat(impatient.execute(pending())).isInstanceOf(ProviderOutcome.Unknown.class);
    assertThat(patient.execute(pending())).isInstanceOf(ProviderOutcome.Approved.class);
  }

  @ParameterizedTest
  @EnumSource(Fault.class)
  @Timeout(10)
  void connectionDroppedAfterTheRequestArrivedIsUnknownAndRequestedOnce(Fault fault) {
    wireMock.stubFor(post(EXECUTE_PATH).willReturn(aResponse().withFault(fault)));

    var outcome = provider.execute(pending());

    wireMock.verify(1, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
    assertThat(outcome).isInstanceOf(ProviderOutcome.Unknown.class);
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

  // A listening socket that never accepts, with a backlog of 1, stops answering SYNs once its
  // accept queue is full (Linux): the next connection attempt never completes.
  @Test
  @Timeout(10)
  void connectTimeoutIsNotReached() throws IOException {
    var address = InetAddress.getLoopbackAddress();
    var fillers = new ArrayList<Socket>();
    try (var server = new ServerSocket(0, 1, address)) {
      var unreachable = new InetSocketAddress(address, server.getLocalPort());
      boolean full = false;
      while (!full && fillers.size() < 10) {
        var filler = new Socket();
        fillers.add(filler);
        try {
          filler.connect(unreachable, 500);
        } catch (SocketTimeoutException e) {
          full = true;
        }
      }
      assertThat(full).as("accept queue is full").isTrue();
      var provider =
          provider(
              new ProviderProperties(
                  URI.create("http://" + address.getHostAddress() + ":" + server.getLocalPort()),
                  Duration.ofMillis(300),
                  Duration.ofSeconds(5),
                  50,
                  new ProviderProperties.CircuitBreaker(20, 10, 50, OPEN, 3)));

      var outcome = provider.execute(pending());

      assertThat(outcome).isEqualTo(new ProviderOutcome.NotReached());
    } finally {
      for (var filler : fillers) {
        filler.close();
      }
    }
  }

  @FunctionalInterface
  private interface Pause {
    void during(int waitNumber) throws InterruptedException;
  }

  private static final class RecordingProvider {
    private final List<Duration> waits = new ArrayList<>();
    private final HttpTransactionProvider provider;

    RecordingProvider(ProviderProperties properties, Pause pause) {
      this.provider =
          ProviderConfiguration.provider(
              properties,
              wait -> {
                waits.add(wait);
                pause.during(waits.size());
              });
    }

    ProviderOutcome execute(Transaction pending) {
      return provider.execute(pending);
    }
  }

  private static HttpTransactionProvider provider(ProviderProperties properties) {
    return ProviderConfiguration.provider(properties, Thread::sleep);
  }

  private static int freePort() throws IOException {
    try (var socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    }
  }

  private static RecordingProvider refusedProvider(
      int port, Duration connectTimeout, ProviderProperties.CircuitBreaker breaker, Pause pause) {
    return new RecordingProvider(
        new ProviderProperties(
            URI.create("http://localhost:" + port),
            connectTimeout,
            Duration.ofMillis(5000),
            50,
            breaker),
        pause);
  }

  private static final ProviderProperties.CircuitBreaker ROOMY_BREAKER =
      new ProviderProperties.CircuitBreaker(20, 10, 50, OPEN, 3);

  // Spec D19, AC 67.
  @Test
  @Timeout(20)
  void refusedTwiceThenApprovedIsApprovedAfterTwoJitteredWaitsAndOneRequest() throws IOException {
    int port = freePort();
    var revived = new WireMockServer(options().port(port));
    try {
      var retrying =
          refusedProvider(
              port,
              Duration.ofMillis(300),
              ROOMY_BREAKER,
              waitNumber -> {
                if (waitNumber == 2) {
                  revived.start();
                  revived.stubFor(
                      post(EXECUTE_PATH)
                          .willReturn(
                              aResponse()
                                  .withStatus(200)
                                  .withHeader("Content-Type", "application/json")
                                  .withBody(
                                      """
                                      {"transactionId": "provider-tx-1", "status": "APPROVED",
                                       "balance": 2500.00, "executedAt": "2026-11-27T10:15:31Z"}
                                      """)));
                }
              });

      var outcome = retrying.execute(pending());

      assertThat(outcome).isInstanceOf(ProviderOutcome.Approved.class);
      assertThat(retrying.waits).hasSize(2);
      assertThat(retrying.waits.get(0)).isBetween(Duration.ofMillis(50), Duration.ofMillis(100));
      assertThat(retrying.waits.get(1)).isBetween(Duration.ofMillis(100), Duration.ofMillis(200));
      revived.verify(1, anyRequestedFor(urlEqualTo(EXECUTE_PATH)));
      assertThat(revived.getAllServeEvents()).hasSize(1);
    } finally {
      revived.stop();
    }
  }

  @Test
  @Timeout(20)
  void alwaysRefusedIsNotReachedAfterThreeAttemptsWithWaitsInsideTheJitterRange()
      throws IOException {
    var retrying =
        refusedProvider(
            freePort(),
            Duration.ofMillis(300),
            new ProviderProperties.CircuitBreaker(1000, 1000, 100, OPEN, 3),
            waitNumber -> {});

    var outcome = retrying.execute(pending());

    assertThat(outcome).isEqualTo(new ProviderOutcome.NotReached());
    assertThat(retrying.waits).hasSize(2);
    // Repeated so that a missing lower or upper bound of the random wait cannot pass by chance.
    for (int call = 0; call < 30; call++) {
      retrying.execute(pending());
    }
    for (int i = 0; i < retrying.waits.size(); i += 2) {
      assertThat(retrying.waits.get(i)).isBetween(Duration.ofMillis(50), Duration.ofMillis(100));
      assertThat(retrying.waits.get(i + 1))
          .isBetween(Duration.ofMillis(100), Duration.ofMillis(200));
    }
  }

  @Test
  @Timeout(20)
  void noRetryStartsWhenTheTimeBoundDoesNotAllowIt() throws IOException {
    var retrying =
        new RecordingProvider(
            new ProviderProperties(
                URI.create("http://localhost:" + freePort()),
                Duration.ofMillis(500),
                Duration.ofMillis(500),
                50,
                ROOMY_BREAKER),
            waitNumber -> {});

    var outcome = retrying.execute(pending());

    assertThat(outcome).isEqualTo(new ProviderOutcome.NotReached());
    assertThat(retrying.waits).isEmpty();
  }

  @Test
  @Timeout(20)
  void circuitOpeningAfterAFailedAttemptEndsTheCallWithoutAnotherWait() throws IOException {
    var retrying =
        refusedProvider(
            freePort(),
            Duration.ofMillis(300),
            new ProviderProperties.CircuitBreaker(2, 2, 100, OPEN, 3),
            waitNumber -> {});

    var outcome = retrying.execute(pending());

    assertThat(outcome).isEqualTo(new ProviderOutcome.NotReached());
    assertThat(retrying.waits).hasSize(1);
  }

  @Test
  @Timeout(20)
  void interruptedWaitIsNotReachedAndKeepsTheInterruptFlag() throws IOException {
    var retrying =
        refusedProvider(
            freePort(),
            Duration.ofMillis(300),
            ROOMY_BREAKER,
            waitNumber -> {
              throw new InterruptedException();
            });

    var outcome = retrying.execute(pending());

    // Thread.interrupted() also clears the flag for the tests that follow.
    assertThat(Thread.interrupted()).isTrue();
    assertThat(outcome).isEqualTo(new ProviderOutcome.NotReached());
    assertThat(retrying.waits).hasSize(1);
  }

  private static HttpTransactionProvider shortTimeoutProvider(URI baseUrl) {
    return provider(
        new ProviderProperties(
            baseUrl,
            Duration.ofMillis(500),
            Duration.ofMillis(500),
            50,
            new ProviderProperties.CircuitBreaker(20, 10, 50, Duration.ofSeconds(10), 3)));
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

  // Spec D14, AC 55.
  @Test
  @Timeout(20)
  void callOverTheConcurrencyLimitIsNotReachedWithoutBeingSent() throws Exception {
    var limited = providerWith(1, new ProviderProperties.CircuitBreaker(20, 10, 50, OPEN, 3));
    stubApproved(1_500);

    var inFlight = CompletableFuture.supplyAsync(() -> limited.execute(pending()));
    await().atMost(Duration.ofSeconds(5)).until(() -> executeRequests() == 1);

    assertThat(limited.execute(pending())).isEqualTo(new ProviderOutcome.NotReached());
    assertThat(inFlight).isNotDone();
    assertThat(executeRequests()).isEqualTo(1);

    assertThat(inFlight.get()).isInstanceOf(ProviderOutcome.Approved.class);
    assertThat(limited.execute(pending())).isInstanceOf(ProviderOutcome.Approved.class);
    assertThat(executeRequests()).isEqualTo(2);
  }

  // Spec D14, AC 57.
  @Test
  @Timeout(20)
  void failedCallsOpenTheCircuitAndSuccessAfterTheWaitClosesIt() {
    var logs = captureLogs();
    var breaker = providerWith(50, new ProviderProperties.CircuitBreaker(2, 2, 100, SHORT_OPEN, 1));
    wireMock.stubFor(
        post(EXECUTE_PATH).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
    assertThat(breaker.execute(pending())).isInstanceOf(ProviderOutcome.Unknown.class);
    wireMock.resetMappings();
    stubResponse(503, "overloaded");
    assertThat(breaker.execute(pending())).isInstanceOf(ProviderOutcome.Unknown.class);
    assertThat(executeRequests()).isEqualTo(2);

    assertThat(breaker.execute(pending())).isEqualTo(new ProviderOutcome.NotReached());
    assertThat(executeRequests()).isEqualTo(2);

    wireMock.resetMappings();
    stubApproved(0);
    await()
        .atMost(Duration.ofSeconds(5))
        .until(() -> breaker.execute(pending()) instanceof ProviderOutcome.Approved);
    var sentAfterProbe = executeRequests();
    assertThat(breaker.execute(pending())).isInstanceOf(ProviderOutcome.Approved.class);
    assertThat(executeRequests()).isEqualTo(sentAfterProbe + 1);
    assertThat(logs.list)
        .extracting(ILoggingEvent::getFormattedMessage)
        .containsExactly(
            "Provider circuit breaker changed from CLOSED to OPEN",
            "Provider circuit breaker changed from OPEN to HALF_OPEN",
            "Provider circuit breaker changed from HALF_OPEN to CLOSED");
  }

  // Spec D14, AC 58: the provider answered, so these are not failures.
  @Test
  void answersFromAWorkingProviderNeverOpenTheCircuit() {
    var breaker = providerWith(50, new ProviderProperties.CircuitBreaker(2, 2, 50, OPEN, 1));
    var rejected422 = JSON.createObjectNode().put("status", "REJECTED").put("code", "X");
    var answers =
        List.of(
            new Answer(422, JSON.writeValueAsString(rejected422)),
            new Answer(503, JSON.writeValueAsString(rejected422)),
            new Answer(400, ""),
            new Answer(429, "slow down"));

    for (var answer : answers) {
      wireMock.resetMappings();
      stubResponse(answer.status(), answer.body());
      for (int i = 0; i < 4; i++) {
        breaker.execute(pending());
      }
    }

    wireMock.resetMappings();
    stubApproved(0);
    assertThat(breaker.execute(pending())).isInstanceOf(ProviderOutcome.Approved.class);
    assertThat(executeRequests()).isEqualTo(17);
  }

  // Spec D14: a body cut short by the closed connection is an I/O failure of the call, so it counts
  // for the breaker although the 200 status line arrived. The outcome stays UNKNOWN (D6). WireMock
  // cannot send fewer bytes than its Content-Length, so a plain socket plays the provider.
  @Test
  @Timeout(20)
  void bodyCutShortAfterAStatus200OpensTheCircuit() throws IOException {
    var received = new AtomicInteger();
    try (var server = new ServerSocket(0)) {
      var acceptor =
          Thread.ofVirtual()
              .start(() -> {
                while (!server.isClosed()) {
                  try (var socket = server.accept()) {
                    socket.getInputStream().read(new byte[4096]);
                    received.incrementAndGet();
                    socket
                        .getOutputStream()
                        .write(
                            ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n"
                                    + "Content-Length: 200\r\n\r\n{\"status\":\"APPR")
                                .getBytes(StandardCharsets.UTF_8));
                  } catch (IOException e) {
                    return;
                  }
                }
              });
      var breaker =
          provider(
              new ProviderProperties(
                  URI.create("http://localhost:" + server.getLocalPort()),
                  Duration.ofSeconds(2),
                  Duration.ofSeconds(2),
                  50,
                  new ProviderProperties.CircuitBreaker(2, 2, 100, OPEN, 1)));

      assertThat(breaker.execute(pending())).isInstanceOf(ProviderOutcome.Unknown.class);
      assertThat(breaker.execute(pending())).isInstanceOf(ProviderOutcome.Unknown.class);
      assertThat(received.get()).isEqualTo(2);

      assertThat(breaker.execute(pending())).isEqualTo(new ProviderOutcome.NotReached());
      assertThat(received.get()).isEqualTo(2);
      server.close();
      acceptor.interrupt();
    }
  }

  private static ProviderProperties providerProperties(URI baseUrl, Duration responseTimeout) {
    return new ProviderProperties(
        baseUrl,
        Duration.ofSeconds(2),
        responseTimeout,
        50,
        new ProviderProperties.CircuitBreaker(20, 10, 50, OPEN, 3));
  }

  private record Answer(int status, String body) {}

  private HttpTransactionProvider providerWith(
      int maxConcurrentCalls, ProviderProperties.CircuitBreaker circuitBreaker) {
    return provider(
        new ProviderProperties(
            URI.create(wireMock.baseUrl()),
            Duration.ofSeconds(2),
            Duration.ofSeconds(5),
            maxConcurrentCalls,
            circuitBreaker));
  }

  private void stubApproved(int delayMillis) {
    wireMock.stubFor(
        post(EXECUTE_PATH)
            .willReturn(
                aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        approvedBody("\"provider-tx-1\"", "2500.00", "\"2026-11-27T10:15:31Z\""))
                    .withFixedDelay(delayMillis)));
  }

  private int executeRequests() {
    return wireMock.findAll(postRequestedFor(urlEqualTo(EXECUTE_PATH))).size();
  }

  private ListAppender<ILoggingEvent> captureLogs() {
    var logs = new ListAppender<ILoggingEvent>();
    logs.start();
    var logger = (Logger) LoggerFactory.getLogger(HttpTransactionProvider.class);
    logger.addAppender(logs);
    logAppenders.add(() -> logger.detachAppender(logs));
    return logs;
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
