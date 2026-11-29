package transactions.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;
import transactions.TestcontainersConfiguration;

// Spec D17 and AC 63. The database-down side is in DatabaseUnavailableApiIT.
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

  private HttpResponse<String> get(String path) throws Exception {
    return http.send(
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build(),
        HttpResponse.BodyHandlers.ofString());
  }
}
