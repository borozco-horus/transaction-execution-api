package transactions.api;

import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

// No Testcontainers here: the DataSource points to a local port with nothing listening.
@ExtendWith(OutputCaptureExtension.class)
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

  private final int port;

  @Autowired
  DatabaseUnavailableApiIT(@LocalServerPort int port) {
    this.port = port;
  }

  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

  @BeforeEach
  void captureLogs() {
    logs.start();
    rootLogger().addAppender(logs);
  }

  @AfterEach
  void releaseLogs() {
    rootLogger().detachAppender(logs);
  }

  private static Logger rootLogger() {
    return (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
  }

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
    assertThat(logs.list)
        .filteredOn(event -> event.getLevel() == Level.ERROR)
        .singleElement()
        .satisfies(event -> {
          assertThat(event.getThrowableProxy()).isNull();
          assertThat(event.getFormattedMessage())
              .matches(
                  "Database unavailable: errorType=[a-zA-Z0-9_.$]+,"
                      + " rootCauseType=[a-zA-Z0-9_.$]+, sqlState=08001")
              .doesNotContain("jdbc:", "localhost:" + CLOSED_PORT);
        });
  }

  // Spec D18 and AC 64: the id is on the logging event, and the configured pattern prints it.
  @Test
  void aLogLineWrittenDuringTheRequestCarriesTheRequestId(CapturedOutput output) throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/transactions"))
            .header("Content-Type", "application/json")
            .header("X-Request-Id", "req-503.a")
            .timeout(Duration.ofSeconds(10))
            .POST(
                HttpRequest.BodyPublishers.ofString(
                    """
                    {"accountId": "account-1", "type": "CREDIT", "amount": 1500.00,
                     "currency": "MXN"}
                    """))
            .build();

    var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());

    assertThat(response.statusCode()).isEqualTo(503);
    assertThat(response.headers().allValues("X-Request-Id")).containsExactly("req-503.a");
    assertThat(logs.list)
        .filteredOn(event -> event.getLevel() == Level.ERROR)
        .singleElement()
        .satisfies(
            event -> assertThat(event.getMDCPropertyMap()).containsEntry("requestId", "req-503.a"));
    assertThat(output.getOut()).containsPattern("\\[req-503\\.a\\] .*Database unavailable");
  }

  @Test
  void healthReturns503WithoutDetailsWhenTheDatabaseIsDown() throws Exception {
    var response =
        HttpClient.newHttpClient()
            .send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/health"))
                    .timeout(Duration.ofSeconds(10))
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString());

    assertThat(response.statusCode()).isEqualTo(503);
    var body = new JsonMapper().readTree(response.body());
    assertThat(body.propertyNames()).containsExactly("status");
    assertThat(body.get("status").stringValue()).isEqualTo("DOWN");
  }

  private static int closedPort() {
    try (var socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
