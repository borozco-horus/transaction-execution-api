package transactions.infrastructure.provider;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

// Spec A4 and A6: the provider URL is required; the timeouts default to 2 s and 5 s.
@ConfigurationProperties("transactions.provider")
public record ProviderProperties(
    URI baseUrl,
    @DefaultValue("2s") Duration connectTimeout,
    @DefaultValue("5s") Duration responseTimeout) {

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
  }

  private static void requirePositive(Duration timeout, String property) {
    if (timeout == null || !timeout.isPositive()) {
      throw new IllegalArgumentException(property + " must be positive");
    }
  }
}
