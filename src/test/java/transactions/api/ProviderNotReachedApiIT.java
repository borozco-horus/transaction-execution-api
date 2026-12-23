package transactions.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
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
import transactions.application.command.TransactionCommandRepository;
import transactions.domain.TransactionStatus;

// The provider URL points to a local port with nothing listening, so no request can arrive.
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ProviderNotReachedApiIT {

  private static final int CLOSED_PORT = closedPort();

  @DynamicPropertySource
  static void providerUrl(DynamicPropertyRegistry registry) {
    registry.add("transactions.provider.base-url", () -> "http://localhost:" + CLOSED_PORT);
  }

  private final HttpClient http = HttpClient.newHttpClient();
  private final JsonMapper json = new JsonMapper();

  private final int port;
  private final JdbcClient jdbc;
  private final TransactionCommandRepository repository;

  @Autowired
  ProviderNotReachedApiIT(
      @LocalServerPort int port, JdbcClient jdbc, TransactionCommandRepository repository) {
    this.port = port;
    this.jdbc = jdbc;
    this.repository = repository;
  }

  @AfterEach
  void deleteRows() {
    jdbc.sql("DELETE FROM transactions").update();
  }

  @Test
  void unreachedProviderReturns503ProblemWithTheTransactionIdAndStoresFailed() throws Exception {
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

    var response = http.send(request, HttpResponse.BodyHandlers.ofString());

    assertThat(response.statusCode()).isEqualTo(503);
    assertThat(response.headers().firstValue("Content-Type"))
        .hasValueSatisfying(type -> assertThat(type).startsWith("application/problem+json"));
    var body = json.readTree(response.body());
    assertThat(body.get("status").intValue()).isEqualTo(503);
    assertThat(body.get("code").stringValue()).isEqualTo("PROVIDER_NOT_REACHED");
    assertThat(response.headers().firstValue("Location")).isEmpty();
    assertThat(response.headers().firstValue("Retry-After")).isEmpty();
    var id = UUID.fromString(body.get("transactionId").stringValue());
    assertThat(repository.findById(id))
        .hasValueSatisfying(
            stored -> assertThat(stored.status()).isEqualTo(TransactionStatus.FAILED));
    assertThat(jdbc.sql("SELECT count(*) FROM transactions").query(Long.class).single())
        .isEqualTo(1);
  }

  @Test
  void aRepeatWithTheSameKeyReturnsTheSame503WithoutANewRow() throws Exception {
    var first = postWithKey("key-1");
    var repeat = postWithKey("key-1");

    assertThat(first.statusCode()).isEqualTo(503);
    assertThat(repeat.statusCode()).isEqualTo(503);
    var repeatBody = json.readTree(repeat.body());
    assertThat(repeatBody.get("code").stringValue()).isEqualTo("PROVIDER_NOT_REACHED");
    assertThat(repeatBody.get("transactionId").stringValue())
        .isEqualTo(json.readTree(first.body()).get("transactionId").stringValue());
    assertThat(jdbc.sql("SELECT count(*) FROM transactions").query(Long.class).single())
        .isEqualTo(1);
  }

  private HttpResponse<String> postWithKey(String key) throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/transactions"))
            .header("Content-Type", "application/json")
            .header("Idempotency-Key", key)
            .POST(
                HttpRequest.BodyPublishers.ofString(
                    """
                    {"accountId": "account-1", "type": "CREDIT", "amount": 1500.00,
                     "currency": "MXN", "description": "Payroll"}
                    """))
            .build();
    return http.send(request, HttpResponse.BodyHandlers.ofString());
  }

  private static int closedPort() {
    try (var socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
