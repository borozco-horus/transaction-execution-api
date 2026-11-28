package transactions.api;

import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

// No Testcontainers here: the DataSource points to a local port with nothing listening.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DatabaseUnavailableApiIT {

  private static final int CLOSED_PORT = closedPort();
  private static final WireMockServer PROVIDER = new WireMockServer(options().dynamicPort());

  static {
    PROVIDER.start();
  }

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("transactions.provider.base-url", PROVIDER::baseUrl);
    registry.add(
        "spring.datasource.url", () -> "jdbc:postgresql://localhost:" + CLOSED_PORT + "/none");
    registry.add("spring.datasource.username", () -> "none");
    registry.add("spring.datasource.password", () -> "none");
    registry.add("spring.flyway.enabled", () -> "false");
    registry.add("spring.datasource.hikari.initialization-fail-timeout", () -> "-1");
    registry.add("spring.datasource.hikari.connection-timeout", () -> "250");
  }

  @AfterAll
  static void stopProvider() {
    PROVIDER.stop();
  }

  @LocalServerPort private int port;

  @Test
  void unavailableDatabaseReturns503ProblemWithoutIdAndDoesNotCallTheProvider() throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/transactions"))
            .header("Content-Type", "application/json")
            .timeout(Duration.ofSeconds(10))
            .POST(
                HttpRequest.BodyPublishers.ofString(
                    """
                    {"accountId": "account-1", "type": "CREDIT", "amount": 1500.00,
                     "currency": "MXN", "description": "Payroll"}
                    """))
            .build();

    var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());

    assertThat(response.statusCode()).isEqualTo(503);
    assertThat(response.headers().firstValue("Content-Type"))
        .hasValueSatisfying(value -> assertThat(value).startsWith("application/problem+json"));
    var body = new JsonMapper().readTree(response.body());
    assertThat(body.get("status").intValue()).isEqualTo(503);
    assertThat(body.get("code").stringValue()).isEqualTo("SERVICE_UNAVAILABLE");
    assertThat(body.has("transactionId")).isFalse();
    assertThat(response.body()).doesNotContain("localhost:" + CLOSED_PORT).doesNotContain("jdbc");
    PROVIDER.verify(0, anyRequestedFor(anyUrl()));
  }

  private static int closedPort() {
    try (var socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
