package transactions.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import transactions.TestcontainersConfiguration;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CorsEnabledApiIT {

  private static final String ORIGIN = "http://localhost:8081";

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("transactions.provider.base-url", () -> "http://localhost:1");
    registry.add("transactions.cors.allowed-origins", () -> ORIGIN);
  }

  private final HttpClient http = HttpClient.newHttpClient();
  private final int port;

  @Autowired
  CorsEnabledApiIT(@LocalServerPort int port) {
    this.port = port;
  }

  @Test
  void preflightAllowsTheConfiguredOriginMethodAndHeadersWithoutCredentials() throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/transactions"))
            .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
            .header("Origin", ORIGIN)
            .header("Access-Control-Request-Method", "POST")
            .header("Access-Control-Request-Headers", "content-type,idempotency-key")
            .build();

    var response = http.send(request, HttpResponse.BodyHandlers.ofString());

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().allValues("Access-Control-Allow-Origin")).containsExactly(ORIGIN);
    assertThat(String.join(",", response.headers().allValues("Access-Control-Allow-Methods")))
        .contains("POST");
    assertThat(String.join(",", response.headers().allValues("Access-Control-Allow-Headers")))
        .containsIgnoringCase("Content-Type")
        .containsIgnoringCase("Idempotency-Key");
    assertThat(response.headers().firstValue("Access-Control-Allow-Credentials")).isEmpty();
  }

  @Test
  void preflightFromANonConfiguredOriginIsRejectedWithoutCorsHeaders() throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/transactions"))
            .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
            .header("Origin", "http://127.0.0.1:8081")
            .header("Access-Control-Request-Method", "POST")
            .build();

    var response = http.send(request, HttpResponse.BodyHandlers.ofString());

    assertThat(response.statusCode()).isEqualTo(403);
    assertThat(response.headers().firstValue("Access-Control-Allow-Origin")).isEmpty();
  }

  @Test
  void anActualRequestExposesLocationAndRequestId() throws Exception {
    var request =
        HttpRequest.newBuilder(
                URI.create("http://localhost:" + port + "/transactions/" + UUID.randomUUID()))
            .header("Origin", ORIGIN)
            .GET()
            .build();

    var response = http.send(request, HttpResponse.BodyHandlers.ofString());

    assertThat(response.statusCode()).isEqualTo(404);
    assertThat(response.headers().allValues("Access-Control-Allow-Origin")).containsExactly(ORIGIN);
    assertThat(String.join(",", response.headers().allValues("Access-Control-Expose-Headers")))
        .containsIgnoringCase("Location")
        .containsIgnoringCase("X-Request-Id");
  }
}
