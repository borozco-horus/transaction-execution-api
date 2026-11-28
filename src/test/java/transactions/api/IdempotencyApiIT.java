package transactions.api;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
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
import tools.jackson.databind.json.JsonMapper;
import transactions.TestcontainersConfiguration;

// Spec AC 20, 21 and 24 over HTTP: a repeat with the same key and content is a replay.
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class IdempotencyApiIT {

  private static final String EXECUTE_PATH = "/provider/v1/execute";
  private static final String KEY = "key-1";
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

  @AfterEach
  void reset() {
    PROVIDER.resetAll();
    jdbc.sql("DELETE FROM transactions").update();
  }

  @Test
  void aRepeatOfAnExecutedTransactionReturnsTheSameResponseWithoutCallingTheProvider()
      throws Exception {
    stubProvider(
        200,
        """
        {"transactionId": "provider-tx-1", "status": "APPROVED",
         "balance": 2500.00, "executedAt": "2026-11-27T10:15:31.654321Z"}
        """);

    var first = postTransaction(KEY, credit("1500.00", "\"Payroll\""));
    var repeat = postTransaction(KEY, credit("1500.00", "\"Payroll\""));

    assertThat(first.statusCode()).isEqualTo(201);
    assertThat(repeat.statusCode()).isEqualTo(201);
    assertThat(json.readTree(repeat.body())).isEqualTo(json.readTree(first.body()));
    assertThat(json.readTree(first.body()).get("status").stringValue()).isEqualTo("EXECUTED");
    assertOneProviderCallAndOneRow();
  }

  @Test
  void aRepeatOfARejectedTransactionReturnsTheSameResponse() throws Exception {
    stubProvider(
        422,
        """
        {"status": "REJECTED", "code": "INSUFFICIENT_FUNDS", "message": "Balance too low"}
        """);

    var first = postTransaction(KEY, credit("1500.00", "\"Payroll\""));
    var repeat = postTransaction(KEY, credit("1500.00", "\"Payroll\""));

    assertThat(first.statusCode()).isEqualTo(201);
    assertThat(repeat.statusCode()).isEqualTo(201);
    assertThat(json.readTree(repeat.body())).isEqualTo(json.readTree(first.body()));
    assertThat(json.readTree(first.body()).get("status").stringValue()).isEqualTo("REJECTED");
    assertOneProviderCallAndOneRow();
  }

  @Test
  void aRepeatOfAnUnknownTransactionReturnsTheSameResponse() throws Exception {
    stubProvider(500, "");

    var first = postTransaction(KEY, credit("1500.00", "\"Payroll\""));
    var repeat = postTransaction(KEY, credit("1500.00", "\"Payroll\""));

    assertThat(first.statusCode()).isEqualTo(202);
    assertThat(repeat.statusCode()).isEqualTo(202);
    assertThat(json.readTree(repeat.body())).isEqualTo(json.readTree(first.body()));
    assertThat(json.readTree(first.body()).get("status").stringValue()).isEqualTo("UNKNOWN");
    assertOneProviderCallAndOneRow();
  }

  @Test
  void numericallyEqualAmountsAreTheSameContent() throws Exception {
    stubApproved();

    var first = postTransaction(KEY, credit("1500", "\"Payroll\""));
    var repeat = postTransaction(KEY, credit("1500.00", "\"Payroll\""));

    assertThat(idOf(repeat)).isEqualTo(idOf(first));
    assertOneProviderCallAndOneRow();
  }

  @Test
  void anAbsentDescriptionAndANullOneAreTheSameContent() throws Exception {
    stubApproved();

    var first = postTransaction(KEY, creditWithoutDescription());
    var repeat = postTransaction(KEY, credit("1500.00", "null"));

    assertThat(idOf(repeat)).isEqualTo(idOf(first));
    assertOneProviderCallAndOneRow();
  }

  @Test
  void withoutAKeyTwoIdenticalRequestsAreTwoTransactions() throws Exception {
    stubApproved();

    var first = postTransaction(null, credit("1500.00", "\"Payroll\""));
    var second = postTransaction(null, credit("1500.00", "\"Payroll\""));

    assertThat(idOf(second)).isNotEqualTo(idOf(first));
    PROVIDER.verify(2, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
    assertThat(rowCount()).isEqualTo(2);
  }

  private void assertOneProviderCallAndOneRow() {
    PROVIDER.verify(1, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
    assertThat(rowCount()).isEqualTo(1);
  }

  private long rowCount() {
    return jdbc.sql("SELECT count(*) FROM transactions").query(Long.class).single();
  }

  private String idOf(HttpResponse<String> response) {
    return json.readTree(response.body()).get("id").stringValue();
  }

  private static void stubApproved() {
    stubProvider(
        200,
        """
        {"transactionId": "provider-tx-1", "status": "APPROVED",
         "balance": 2500.00, "executedAt": "2026-11-27T10:15:31.654321Z"}
        """);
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

  private static String credit(String amount, String description) {
    return """
    {"accountId": "account-1", "type": "CREDIT", "amount": %s,
     "currency": "MXN", "description": %s}
    """
        .formatted(amount, description);
  }

  private static String creditWithoutDescription() {
    return """
    {"accountId": "account-1", "type": "CREDIT", "amount": 1500.00, "currency": "MXN"}
    """;
  }

  private HttpResponse<String> postTransaction(String key, String body)
      throws IOException, InterruptedException {
    var request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/transactions"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body));
    if (key != null) {
      request.header("Idempotency-Key", key);
    }
    return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }
}
