package transactions.infrastructure.provider;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.net.http.HttpClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import transactions.application.command.TransactionProvider;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ProviderProperties.class)
public class ProviderConfiguration {

  // The breaker belongs to the adapter, so its state changes are logged under the adapter's name.
  private static final Logger log = LoggerFactory.getLogger(HttpTransactionProvider.class);

  @Bean
  TransactionProvider transactionProvider(ProviderProperties properties) {
    return provider(properties, Thread::sleep);
  }

  static HttpTransactionProvider provider(ProviderProperties properties, Backoff backoff) {
    return new HttpTransactionProvider(
        properties, restClient(properties), circuitBreaker(properties.circuitBreaker()), backoff);
  }

  // Redirects are never followed (spec D6) and the JDK client does not retry on its own here.
  private static RestClient restClient(ProviderProperties properties) {
    var httpClient =
        HttpClient.newBuilder()
            .connectTimeout(properties.connectTimeout())
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    var requestFactory = new JdkClientHttpRequestFactory(httpClient);
    requestFactory.setReadTimeout(properties.responseTimeout());
    return RestClient.builder()
        .baseUrl(properties.baseUrl().toString())
        .requestFactory(requestFactory)
        .build();
  }

  // The default is no background transition: the state changes on the first call after the wait.
  private static CircuitBreaker circuitBreaker(ProviderProperties.CircuitBreaker properties) {
    var breaker =
        CircuitBreaker.of(
            "provider",
            CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(properties.slidingWindowSize())
                .minimumNumberOfCalls(properties.minimumCalls())
                .failureRateThreshold(properties.failureRateThreshold())
                .waitDurationInOpenState(properties.openDuration())
                .permittedNumberOfCallsInHalfOpenState(properties.halfOpenCalls())
                .build());
    breaker
        .getEventPublisher()
        .onStateTransition(event ->
            log.warn(
                "Provider circuit breaker changed from {} to {}",
                event.getStateTransition().getFromState(),
                event.getStateTransition().getToState()));
    return breaker;
  }
}
