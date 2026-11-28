package transactions.infrastructure.provider;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;

public record ProviderProperties(URI baseUrl, Duration connectTimeout, Duration responseTimeout) {

  public ProviderProperties {
    Objects.requireNonNull(baseUrl, "baseUrl");
    Objects.requireNonNull(connectTimeout, "connectTimeout");
    Objects.requireNonNull(responseTimeout, "responseTimeout");
  }
}
