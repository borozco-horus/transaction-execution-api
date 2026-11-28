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
