package transactions.api;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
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
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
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

// Spec AC 13 and AC 40 over HTTP: a provider answer that is too slow or a redirect is UNKNOWN.
// The delay is far above the response timeout so a slow test machine cannot let the answer in.
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ProviderUnknownApiIT {

  private static final String EXECUTE_PATH = "/provider/v1/execute";
  private static final String REDIRECT_TARGET = "/redirect-target";
  private static final String APPROVED =
      """
      {"transactionId": "provider-tx-1", "status": "APPROVED", "balance": 2500.00,
       "executedAt": "2026-11-27T10:15:31Z"}
      """;
  private static final WireMockServer PROVIDER = new WireMockServer(options().dynamicPort());

  static {
    PROVIDER.start();
  }

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("transactions.provider.base-url", PROVIDER::baseUrl);
    registry.add("transactions.provider.response-timeout", () -> "500ms");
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
  ProviderUnknownApiIT(@LocalServerPort int port, JdbcClient jdbc) {
    this.port = port;
    this.jdbc = jdbc;
  }

  @AfterEach
  void reset() {
    PROVIDER.resetAll();
    jdbc.sql("DELETE FROM transactions").update();
  }

  @Test
  @Timeout(15)
  void providerSlowerThanTheResponseTimeoutReturns202Unknown() throws Exception {
    PROVIDER.stubFor(
        post(EXECUTE_PATH)
            .willReturn(
                aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody(APPROVED)
                    .withFixedDelay(3_000)));

    var response = postTransaction();

    assertUnknown(response);
    PROVIDER.verify(1, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
  }

  @ParameterizedTest
  @ValueSource(ints = {301, 302, 303, 307, 308})
  @Timeout(15)
  void providerRedirectReturns202UnknownAndIsNotFollowed(int httpStatus) throws Exception {
    PROVIDER.stubFor(
        any(urlEqualTo(REDIRECT_TARGET))
            .willReturn(
                aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody(APPROVED)));
    PROVIDER.stubFor(
        post(EXECUTE_PATH)
            .willReturn(
                aResponse()
                    .withStatus(httpStatus)
                    .withHeader("Location", PROVIDER.baseUrl() + REDIRECT_TARGET)
                    // A valid APPROVED body: only the status code may make this UNKNOWN.
                    .withHeader("Content-Type", "application/json")
                    .withBody(APPROVED)));

    var response = postTransaction();

    PROVIDER.verify(0, anyRequestedFor(urlEqualTo(REDIRECT_TARGET)));
    PROVIDER.verify(1, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
    assertUnknown(response);
  }

  private void assertUnknown(HttpResponse<String> response) {
    assertThat(response.statusCode()).isEqualTo(202);
    JsonNode body = json.readTree(response.body());
    assertThat(body.get("status").stringValue()).isEqualTo("UNKNOWN");
    assertThat(body.get("providerTransactionId").isNull()).isTrue();
    assertThat(body.get("balanceAfter").isNull()).isTrue();
    assertThat(body.get("executedAt").isNull()).isTrue();
    assertThat(
            jdbc.sql("SELECT status FROM transactions WHERE id = :id")
                .param("id", UUID.fromString(body.get("id").stringValue()))
                .query(String.class)
                .single())
        .isEqualTo("UNKNOWN");
  }

  private HttpResponse<String> postTransaction() throws Exception {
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
    return http.send(request, HttpResponse.BodyHandlers.ofString());
  }
}
