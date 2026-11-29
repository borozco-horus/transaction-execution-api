package transactions.infrastructure.provider;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;

class ProviderPropertiesTest {

  private static final String BASE_URL =
      "transactions.provider.base-url=http://provider.local:8089";

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner().withUserConfiguration(ProviderConfiguration.class);

  @Test
  void timeoutsDefaultToTwoAndFiveSeconds() {
    runner
        .withPropertyValues(BASE_URL)
        .run(context ->
            assertThat(context.getBean(ProviderProperties.class))
                .isEqualTo(
                    new ProviderProperties(
                        URI.create("http://provider.local:8089"),
                        Duration.ofSeconds(2),
                        Duration.ofSeconds(5),
                        50,
                        new ProviderProperties.CircuitBreaker(
                            20, 10, 50, Duration.ofSeconds(10), 3))));
  }

  @Test
  void configuredValuesOverrideTheDefaults() {
    runner
        .withPropertyValues(
            BASE_URL,
            "transactions.provider.connect-timeout=250ms",
            "transactions.provider.response-timeout=1500ms")
        .run(context ->
            assertThat(context.getBean(ProviderProperties.class))
                .isEqualTo(
                    new ProviderProperties(
                        URI.create("http://provider.local:8089"),
                        Duration.ofMillis(250),
                        Duration.ofMillis(1500),
                        50,
                        new ProviderProperties.CircuitBreaker(
                            20, 10, 50, Duration.ofSeconds(10), 3))));
  }

  @Test
  void startupFailsWithoutBaseUrl() {
    runner.run(context -> assertStartupFailure(context.getStartupFailure(), "base-url"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "   "})
  void startupFailsWithAnEmptyBaseUrl(String baseUrl) {
    runner
        .withPropertyValues("transactions.provider.base-url=" + baseUrl)
        .run(context -> assertStartupFailure(context.getStartupFailure(), "base-url"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"/provider/v1", "provider.local/api", "ftp://provider.local"})
  void startupFailsWithABaseUrlThatIsNotAbsoluteHttp(String baseUrl) {
    runner
        .withPropertyValues("transactions.provider.base-url=" + baseUrl)
        .run(context -> assertStartupFailure(context.getStartupFailure(), "base-url"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"http:foo", "http:///x", "https:///provider"})
  void startupFailsWithABaseUrlWithoutHost(String baseUrl) {
    runner
        .withPropertyValues("transactions.provider.base-url=" + baseUrl)
        .run(context -> assertStartupFailure(context.getStartupFailure(), "base-url"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"http://provider.local", "https://provider.local:8443", "HTTPS://p.local"})
  void acceptsAnAbsoluteHttpOrHttpsBaseUrl(String baseUrl) {
    runner
        .withPropertyValues("transactions.provider.base-url=" + baseUrl)
        .run(context ->
            assertThat(context.getBean(ProviderProperties.class).baseUrl())
                .isEqualTo(URI.create(baseUrl)));
  }

  // Uses the main application.properties with PROVIDER_BASE_URL truly absent: the process
  // environment and system properties are removed, so the placeholder falls back to its default,
  // and a default URL there would let the application start without configuration.
  @Test
  void startupFailsWhenProviderBaseUrlIsNotSet() throws IOException {
    var main =
        PropertiesLoaderUtils.loadProperties(new ClassPathResource("application.properties"));

    runner
        .withInitializer(context -> {
          var sources = context.getEnvironment().getPropertySources();
          sources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
          sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        })
        .withPropertyValues(
            "transactions.provider.base-url=" + main.getProperty("transactions.provider.base-url"))
        .run(context -> assertStartupFailure(context.getStartupFailure(), "base-url"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"0s", "0ms", "-1s"})
  void startupFailsWithANonPositiveConnectTimeout(String timeout) {
    runner
        .withPropertyValues(BASE_URL, "transactions.provider.connect-timeout=" + timeout)
        .run(context -> assertStartupFailure(context.getStartupFailure(), "connect-timeout"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"0s", "0ms", "-1s"})
  void startupFailsWithANonPositiveResponseTimeout(String timeout) {
    runner
        .withPropertyValues(BASE_URL, "transactions.provider.response-timeout=" + timeout)
        .run(context -> assertStartupFailure(context.getStartupFailure(), "response-timeout"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"0", "-1"})
  void startupFailsWithAConcurrencyLimitBelowOne(String limit) {
    runner
        .withPropertyValues(BASE_URL, "transactions.provider.max-concurrent-calls=" + limit)
        .run(context -> assertStartupFailure(context.getStartupFailure(), "max-concurrent-calls"));
  }

  private static void assertStartupFailure(Throwable failure, String property) {
    assertThat(failure).isNotNull();
    assertThat(NestedExceptionUtils.getMostSpecificCause(failure))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("transactions.provider." + property);
  }
}
