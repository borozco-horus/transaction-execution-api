package transactions.infrastructure.provider;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("transactions.provider")
public record ProviderProperties(
    URI baseUrl,
    @DefaultValue("2s") Duration connectTimeout,
    @DefaultValue("5s") Duration responseTimeout,
    @DefaultValue("50") int maxConcurrentCalls,
    @DefaultValue CircuitBreaker circuitBreaker) {

  // Value ranges are validated by resilience4j's CircuitBreakerConfig when the adapter is built.
  public record CircuitBreaker(
      @DefaultValue("20") int slidingWindowSize,
      @DefaultValue("10") int minimumCalls,
      @DefaultValue("50") int failureRateThreshold,
      @DefaultValue("10s") Duration openDuration,
      @DefaultValue("3") int halfOpenCalls) {}

  public ProviderProperties {
    if (baseUrl == null || baseUrl.toString().isBlank()) {
      throw new IllegalArgumentException("transactions.provider.base-url is required");
    }
    // A relative URL has no scheme, so this also requires an absolute URL.
    if (!"http".equalsIgnoreCase(baseUrl.getScheme())
        && !"https".equalsIgnoreCase(baseUrl.getScheme())) {
      throw new IllegalArgumentException(
          "transactions.provider.base-url must be an absolute http or https URL");
    }
    if (baseUrl.getHost() == null) {
      throw new IllegalArgumentException("transactions.provider.base-url must have a host");
    }
    requirePositive(connectTimeout, "transactions.provider.connect-timeout");
    requirePositive(responseTimeout, "transactions.provider.response-timeout");
    if (maxConcurrentCalls < 1) {
      throw new IllegalArgumentException("transactions.provider.max-concurrent-calls must be >= 1");
    }
  }

  private static void requirePositive(Duration timeout, String property) {
    if (timeout == null || !timeout.isPositive()) {
      throw new IllegalArgumentException(property + " must be positive");
    }
  }
}
