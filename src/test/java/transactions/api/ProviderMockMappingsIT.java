package transactions.api;

import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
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

/** Runs the API against the committed compose stubs in {@code wiremock/mappings}. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "transactions.provider.response-timeout=1s")
class ProviderMockMappingsIT {

  private static final String EXECUTE_PATH = "/provider/v1/execute";
  private static final WireMockServer PROVIDER =
      new WireMockServer(options().dynamicPort().usingFilesUnderDirectory("wiremock"));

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

  @Autowired
  ProviderMockMappingsIT(@LocalServerPort int port, JdbcClient jdbc) {
    this.port = port;
    this.jdbc = jdbc;
  }

  @AfterEach
  void cleanUp() {
    PROVIDER.resetRequests();
    jdbc.sql("DELETE FROM transactions").update();
  }

  @Test
  void approvedAccountIsExecutedWithTheRenderedProviderValues() throws Exception {
    var response = postTransaction("acc-123456", "CREDIT", "1500.00");

    assertThat(response.statusCode()).isEqualTo(201);
    assertThat(response.body()).contains("\"balanceAfter\":5500.00");
    JsonNode body = json.readTree(response.body());
    assertThat(body.get("status").stringValue()).isEqualTo("EXECUTED");
    assertThat(body.get("providerTransactionId").stringValue()).matches("txn-[a-z0-9]{12}");
    assertThat(body.get("executedAt").isNull()).isFalse();
    PROVIDER.verify(1, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
  }

  @Test
  void rejectedAccountIsStoredAsRejectedWithTheProviderReason() throws Exception {
    var response = postTransaction("acc-rejected", "DEBIT", "250.00");

    assertThat(response.statusCode()).isEqualTo(201);
    JsonNode body = json.readTree(response.body());
    assertThat(body.get("status").stringValue()).isEqualTo("REJECTED");
    assertThat(body.get("rejectionCode").stringValue()).isEqualTo("INSUFFICIENT_FUNDS");
    assertThat(body.get("rejectionMessage").stringValue())
        .isEqualTo("The account does not have enough balance to complete the transaction");
    assertThat(body.get("balanceAfter").isNull()).isTrue();
    PROVIDER.verify(1, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
  }

  @Test
  void slowAccountTimesOutAndReturns202Unknown() throws Exception {
    var response = postTransaction("acc-slow", "CREDIT", "10.00");

    assertThat(response.statusCode()).isEqualTo(202);
    assertThat(json.readTree(response.body()).get("status").stringValue()).isEqualTo("UNKNOWN");
    PROVIDER.verify(1, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
  }

  @Test
  void failingAccountReturns202Unknown() throws Exception {
    var response = postTransaction("acc-error", "CREDIT", "10.00");

    assertThat(response.statusCode()).isEqualTo(202);
    assertThat(json.readTree(response.body()).get("status").stringValue()).isEqualTo("UNKNOWN");
    PROVIDER.verify(1, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
  }

  private HttpResponse<String> postTransaction(String accountId, String type, String amount)
      throws IOException, InterruptedException {
    var body =
        """
        {"accountId": "%s", "type": "%s", "amount": %s, "currency": "MXN"}
        """
            .formatted(accountId, type, amount);
    var request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/transactions"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
    return http.send(request, HttpResponse.BodyHandlers.ofString());
  }
}
