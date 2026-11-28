package transactions.infrastructure.provider;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;
import transactions.application.ProviderOutcome;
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
  @ValueSource(ints = {400, 404, 422, 429, 500, 503})
  void validRejectedResponseIsRejectedWithCodeAndMessage(int httpStatus) {
    stubRejection(httpStatus, "INSUFFICIENT_FUNDS", "Balance too low");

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
        "account-1",
        new TransactionOrder(TransactionType.CREDIT, new BigDecimal("1500.00"), "MXN"),
        "Payroll",
        Instant.parse("2026-11-27T10:15:30.123456Z"));
  }
}
