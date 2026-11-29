package transactions.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;
import transactions.TestcontainersConfiguration;

// Spec D17 and AC 63. The database-down side is in DatabaseUnavailableApiIT. The request id
// (D18, AC 64) is tested here to reuse this context; the health endpoint also proves the filter
// covers Actuator.
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class HealthApiIT {

  @DynamicPropertySource
  static void providerUrl(DynamicPropertyRegistry registry) {
    registry.add("transactions.provider.base-url", () -> "http://localhost:1");
  }

  private final HttpClient http = HttpClient.newHttpClient();
  private final int port;

  @Autowired
  HealthApiIT(@LocalServerPort int port) {
    this.port = port;
  }

  @Test
  void healthIsUpWithoutDetails() throws Exception {
    var response = get("/actuator/health");

    assertThat(response.statusCode()).isEqualTo(200);
    var body = new JsonMapper().readTree(response.body());
    assertThat(body.propertyNames()).containsExactly("status");
    assertThat(body.get("status").stringValue()).isEqualTo("UP");
  }

  @Test
  void otherActuatorEndpointsAreNotExposed() throws Exception {
    assertThat(get("/actuator/env").statusCode()).isEqualTo(404);
    assertThat(get("/actuator/metrics").statusCode()).isEqualTo(404);
    assertThat(get("/actuator/info").statusCode()).isEqualTo(404);
  }

  @Test
  void aValidRequestIdIsReturnedOnSuccessAndOnProblemResponses() throws Exception {
    var id = "a._-".repeat(16);

    var success = get("/actuator/health", id);
    var problem = get("/transactions?page=0", id);

    assertThat(success.statusCode()).isEqualTo(200);
    assertThat(success.headers().allValues("X-Request-Id")).containsExactly(id);
    assertThat(problem.statusCode()).isEqualTo(400);
    assertThat(problem.headers().allValues("X-Request-Id")).containsExactly(id);
  }

  @Test
  void aMissingRequestIdIsReplacedByAGeneratedUuid() throws Exception {
    var response = get("/actuator/health", null);

    assertThat(response.headers().allValues("X-Request-Id"))
        .singleElement()
        .satisfies(value -> assertThat(UUID.fromString(value)).hasToString(value));
  }

  @ParameterizedTest
  @MethodSource("unsafeRequestIds")
  void anUnsafeRequestIdIsNotEchoedAndIsReplacedByAGeneratedUuid(String unsafe) throws Exception {
    var response = get("/transactions?page=0", unsafe);

    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(response.headers().allValues("X-Request-Id"))
        .singleElement()
        .isNotEqualTo(unsafe)
        .satisfies(value -> assertThat(UUID.fromString(value)).hasToString(value));
  }

  static Stream<String> unsafeRequestIds() {
    return Stream.of("a".repeat(65), "has space", "caf\u00e9");
  }

  private HttpResponse<String> get(String path) throws Exception {
    return get(path, null);
  }

  private HttpResponse<String> get(String path, String requestId) throws Exception {
    var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET();
    if (requestId != null) {
      request.header("X-Request-Id", requestId);
    }
    return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }
}
