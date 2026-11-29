package transactions.api;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.WireMockServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;
import transactions.TestcontainersConfiguration;

// Spec D14, AC 56. Two server threads and a limit of one call: without the limit a second slow
// POST would take the other thread and the query would wait for the provider.
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ProviderConcurrencyLimitApiIT {

  private static final String EXECUTE_PATH = "/provider/v1/execute";
  private static final WireMockServer PROVIDER = new WireMockServer(options().dynamicPort());

  static {
    PROVIDER.start();
  }

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("transactions.provider.base-url", PROVIDER::baseUrl);
    registry.add("transactions.provider.max-concurrent-calls", () -> "1");
    registry.add("server.tomcat.threads.max", () -> "2");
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
  ProviderConcurrencyLimitApiIT(@LocalServerPort int port, JdbcClient jdbc) {
    this.port = port;
    this.jdbc = jdbc;
  }

  @AfterEach
  void reset() {
    PROVIDER.resetAll();
    jdbc.sql("DELETE FROM transactions").update();
  }

  @Test
  @Timeout(30)
  void slowProviderCallsDoNotBlockQueriesAndTheCallOverTheLimitIsRejected() throws Exception {
    PROVIDER.stubFor(
        post(EXECUTE_PATH)
            .willReturn(
                aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"transactionId": "provider-tx-1", "status": "APPROVED",
                         "balance": 2500.00, "executedAt": "2026-11-27T10:15:31Z"}
                        """)
                    .withFixedDelay(4_000)));
    var slow = sendAsync(postRequest());
    await()
        .atMost(Duration.ofSeconds(10))
        .until(() -> PROVIDER.findAll(postRequestedFor(urlEqualTo(EXECUTE_PATH))).size() == 1);

    var overLimit = sendAsync(postRequest()).get(3, TimeUnit.SECONDS);
    var query = sendAsync(getRequest()).get(3, TimeUnit.SECONDS);

    assertThat(overLimit.statusCode()).isEqualTo(503);
    assertThat(json.readTree(overLimit.body()).get("code").stringValue())
        .isEqualTo("PROVIDER_NOT_REACHED");
    assertThat(query.statusCode()).isEqualTo(200);
    assertThat(slow).isNotDone();
    assertThat(PROVIDER.findAll(postRequestedFor(urlEqualTo(EXECUTE_PATH)))).hasSize(1);
    assertThat(
            jdbc.sql("SELECT count(*) FROM transactions WHERE status = 'FAILED'")
                .query(Long.class)
                .single())
        .isEqualTo(1);
    assertThat(slow.get(10, TimeUnit.SECONDS).statusCode()).isEqualTo(201);
  }

  private CompletableFuture<HttpResponse<String>> sendAsync(HttpRequest request) {
    return http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
  }

  private HttpRequest getRequest() {
    return HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/transactions"))
        .GET()
        .build();
  }

  private HttpRequest postRequest() {
    return HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/transactions"))
        .header("Content-Type", "application/json")
        .POST(
            HttpRequest.BodyPublishers.ofString(
                """
                {"accountId": "account-1", "type": "CREDIT", "amount": 1500.00,
                 "currency": "MXN", "description": "Payroll"}
                """))
        .build();
  }
}
