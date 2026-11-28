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
import transactions.application.ProviderOutcome;
import transactions.domain.Transaction;
import transactions.domain.TransactionOrder;
import transactions.domain.TransactionType;

class HttpTransactionProviderIT {

  private static final String EXECUTE_PATH = "/provider/v1/execute";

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

  private static Transaction pending() {
    return Transaction.pending(
        UUID.randomUUID(),
        "account-1",
        new TransactionOrder(TransactionType.CREDIT, new BigDecimal("1500.00"), "MXN"),
        "Payroll",
        Instant.parse("2026-11-27T10:15:30.123456Z"));
  }
}
