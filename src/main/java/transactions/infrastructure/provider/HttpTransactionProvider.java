package transactions.infrastructure.provider;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.net.ConnectException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.UnresolvedAddressException;
import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import tools.jackson.core.JacksonException;
import tools.jackson.core.exc.JacksonIOException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import transactions.application.command.ProviderOutcome;
import transactions.application.command.TransactionProvider;
import transactions.domain.Transaction;

public class HttpTransactionProvider implements TransactionProvider {

  private static final String EXECUTE_PATH = "/provider/v1/execute";
  // Spec D19: the full backoff before each retry; the wait is random between half of it and it.
  private static final Duration[] BACKOFFS = {Duration.ofMillis(100), Duration.ofMillis(200)};

  // Floats are read as BigDecimal so a balance never passes through double.
  private static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

  private static final Logger log = LoggerFactory.getLogger(HttpTransactionProvider.class);

  // The outcome of a call that was sent, and whether the provider counts as failing for the
  // breaker.
  private record Answer(ProviderOutcome outcome, boolean failure) {}

  private final RestClient client;
  private final Semaphore calls;
  private final CircuitBreaker breaker;
  private final Duration connectTimeout;
  private final Duration responseTimeout;

  public HttpTransactionProvider(ProviderProperties properties) {
    this.calls = new Semaphore(properties.maxConcurrentCalls());
    this.connectTimeout = properties.connectTimeout();
    this.responseTimeout = properties.responseTimeout();
    var circuit = properties.circuitBreaker();
    // The default is no background transition: the state changes on the first call after the wait.
    this.breaker =
        CircuitBreaker.of(
            "provider",
            CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(circuit.slidingWindowSize())
                .minimumNumberOfCalls(circuit.minimumCalls())
                .failureRateThreshold(circuit.failureRateThreshold())
                .waitDurationInOpenState(circuit.openDuration())
                .permittedNumberOfCallsInHalfOpenState(circuit.halfOpenCalls())
                .build());
    breaker
        .getEventPublisher()
        .onStateTransition(event ->
            log.warn(
                "Provider circuit breaker changed from {} to {}",
                event.getStateTransition().getFromState(),
                event.getStateTransition().getToState()));
    var httpClient =
        HttpClient.newBuilder()
            .connectTimeout(properties.connectTimeout())
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    var requestFactory = new JdkClientHttpRequestFactory(httpClient);
    requestFactory.setReadTimeout(properties.responseTimeout());
    this.client =
        RestClient.builder()
            .baseUrl(properties.baseUrl().toString())
            .requestFactory(requestFactory)
            .build();
  }

  @Override
  public ProviderOutcome execute(Transaction pending) {
    var request =
        JSON.createObjectNode()
            .put("accountId", pending.accountId())
            .put("type", pending.type().name())
            .put("amount", pending.amount())
            .put("currency", pending.currency());
    // A call rejected here was provably not sent and is not recorded by the breaker (spec D14).
    if (!calls.tryAcquire()) {
      return new ProviderOutcome.NotReached();
    }
    try {
      return attempt(request);
    } finally {
      calls.release();
    }
  }

  // Spec D19: only a call proven not sent is retried. The concurrency slot is held for all the
  // attempts and waits; every attempt needs its own circuit permission, asked before its wait.
  private ProviderOutcome attempt(ObjectNode request) {
    var start = System.nanoTime();
    if (!breaker.tryAcquirePermission()) {
      return new ProviderOutcome.NotReached();
    }
    for (int retry = 0; ; retry++) {
      var outcome = sendAndRecord(request);
      if (!(outcome instanceof ProviderOutcome.NotReached) || retry == BACKOFFS.length) {
        return outcome;
      }
      var backoff = BACKOFFS[retry];
      var elapsed = Duration.ofNanos(System.nanoTime() - start);
      if (elapsed.plus(backoff).plus(connectTimeout).compareTo(responseTimeout.dividedBy(2)) > 0) {
        return outcome;
      }
      if (!breaker.tryAcquirePermission()) {
        return outcome;
      }
      try {
        pause(
            Duration.ofMillis(
                ThreadLocalRandom.current()
                    .nextLong(backoff.toMillis() / 2, backoff.toMillis() + 1)));
      } catch (InterruptedException e) {
        breaker.releasePermission();
        Thread.currentThread().interrupt();
        return outcome;
      }
    }
  }

  private ProviderOutcome sendAndRecord(ObjectNode request) {
    var start = System.nanoTime();
    try {
      var answer = send(request);
      var elapsed = System.nanoTime() - start;
      if (answer.failure()) {
        breaker.onError(elapsed, TimeUnit.NANOSECONDS, new ProviderFailure());
      } else {
        breaker.onSuccess(elapsed, TimeUnit.NANOSECONDS);
      }
      return answer.outcome();
    } catch (ResourceAccessException e) {
      breaker.onError(System.nanoTime() - start, TimeUnit.NANOSECONDS, e);
      return notSentOrUnknown(e);
    } catch (RuntimeException | Error e) {
      breaker.releasePermission();
      throw e;
    }
  }

  // Package-private so tests can observe the wait without sleeping.
  void pause(Duration wait) throws InterruptedException {
    Thread.sleep(wait);
  }

  private static final class ProviderFailure extends RuntimeException {
    ProviderFailure() {
      super("provider answered 5xx without a valid REJECTED body", null, false, false);
    }
  }

  // Spec D6: FAILED only for the causes proven not sent with this client: connection refused
  // (ClosedChannelException), an unresolvable host and a connect timeout. Anything else is UNKNOWN.
  // HttpConnectTimeoutException extends HttpTimeoutException, which is also the type of a timeout
  // after the connection exists, so it is matched by its own type.
  static ProviderOutcome notSentOrUnknown(ResourceAccessException e) {
    if (e.getCause() instanceof HttpConnectTimeoutException) {
      return new ProviderOutcome.NotReached();
    }
    if (e.getCause() instanceof ConnectException connect
        && (connect.getCause() instanceof ClosedChannelException
            || connect.getCause() instanceof UnresolvedAddressException)) {
      return new ProviderOutcome.NotReached();
    }
    return new ProviderOutcome.Unknown(e.getCause().getClass().getName());
  }

  private Answer send(ObjectNode request) {
    return client
        .post()
        .uri(EXECUTE_PATH)
        .contentType(MediaType.APPLICATION_JSON)
        .body(JSON.writeValueAsBytes(request))
        .exchange((req, response) -> {
          JsonNode body;
          try {
            body = JSON.readTree(response.getBody());
          } catch (JacksonIOException e) {
            // The request was sent, so this is never NotReached, whatever the stream raised. It
            // is a failure for the breaker whatever the status (spec D14).
            return new Answer(new ProviderOutcome.Unknown(e.getCause().getClass().getName()), true);
          } catch (JacksonException e) {
            return new Answer(
                ProviderResponseParser.unknownHttp(response.getStatusCode().value()),
                response.getStatusCode().is5xxServerError());
          }
          if (response.getStatusCode().isError()) {
            var outcome = ProviderResponseParser.rejected(body, response.getStatusCode().value());
            return new Answer(
                outcome,
                response.getStatusCode().is5xxServerError()
                    && !(outcome instanceof ProviderOutcome.Rejected));
          }
          if (response.getStatusCode().value() != 200) {
            return new Answer(
                ProviderResponseParser.unknownHttp(response.getStatusCode().value()), false);
          }
          return new Answer(ProviderResponseParser.approved(body), false);
        });
  }
}
