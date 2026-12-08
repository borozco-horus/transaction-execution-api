package transactions.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import transactions.TestcontainersConfiguration;
import transactions.application.command.TransactionProvider;

// Spec D6 over HTTP: a provider adapter that fails unexpectedly after the PENDING insert. The real
// HTTP client has no deterministic input that makes it throw, so only the provider port is
// replaced; the use case, the controller and the database are real.
@Import({TestcontainersConfiguration.class, ProviderFailureApiIT.FailingProvider.class})
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ProviderFailureApiIT {

  private static final String FAILURE_MESSAGE = "provider adapter failed for acct-9F2L-secret";

  @TestConfiguration(proxyBeanMethods = false)
  static class FailingProvider {

    @Bean
    @Primary
    TransactionProvider failingProvider() {
      return pending -> {
        throw new IllegalStateException(FAILURE_MESSAGE);
      };
    }
  }

  private final JsonMapper json = new JsonMapper();

  private final int port;
  private final JdbcClient jdbc;

  @Autowired
  ProviderFailureApiIT(@LocalServerPort int port, JdbcClient jdbc) {
    this.port = port;
    this.jdbc = jdbc;
  }

  @AfterEach
  void deleteRows() {
    jdbc.sql("DELETE FROM transactions").update();
  }

  @Test
  void unexpectedProviderFailureReturns202UnknownWithTheIdAndStoresUnknown() throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/transactions"))
            .header("Content-Type", "application/json")
            .POST(
                HttpRequest.BodyPublishers.ofString(
                    """
                    {"accountId": "acct-9F2L-secret", "type": "CREDIT", "amount": 1500.00,
                     "currency": "MXN", "description": "Payroll"}
                    """))
            .build();

    var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());

    assertThat(response.statusCode()).isEqualTo(202);
    JsonNode body = json.readTree(response.body());
    assertThat(body.get("status").stringValue()).isEqualTo("UNKNOWN");
    assertThat(body.get("providerTransactionId").isNull()).isTrue();
    assertThat(response.body()).doesNotContain("provider adapter failed");
    var id = UUID.fromString(body.get("id").stringValue());
    assertThat(
            jdbc.sql("SELECT status FROM transactions WHERE id = :id")
                .param("id", id)
                .query(String.class)
                .single())
        .isEqualTo("UNKNOWN");
  }
}
