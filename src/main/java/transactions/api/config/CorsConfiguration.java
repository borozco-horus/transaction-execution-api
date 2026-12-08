package transactions.api.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

// An empty origin list registers no mapping at all, so CORS stays off.
@Configuration(proxyBeanMethods = false)
class CorsConfiguration implements WebMvcConfigurer {

  private final String[] allowedOrigins;

  CorsConfiguration(@Value("${transactions.cors.allowed-origins}") String[] allowedOrigins) {
    this.allowedOrigins = allowedOrigins;
  }

  @Override
  public void addCorsMappings(CorsRegistry registry) {
    if (allowedOrigins.length == 0) {
      return;
    }
    for (var path : new String[] {"/transactions", "/transactions/{id}"}) {
      registry
          .addMapping(path)
          .allowedOrigins(allowedOrigins)
          .allowedMethods("GET", "POST")
          .allowedHeaders("Content-Type", "Idempotency-Key")
          .exposedHeaders("Location", "X-Request-Id")
          .allowCredentials(false);
    }
  }
}
