package transactions.infrastructure.provider;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.math.RoundingMode;
import java.net.ConnectException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.UnresolvedAddressException;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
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
import transactions.application.ProviderOutcome;
import transactions.application.TransactionProvider;
import transactions.domain.Transaction;
import transactions.domain.TransactionOrder;

public class HttpTransactionProvider implements TransactionProvider {

  private static final String EXECUTE_PATH = "/provider/v1/execute";
  // Spec D19: the full backoff before each retry; the wait is random between half of it and it.
  private static final Duration[] BACKOFFS = {Duration.ofMillis(100), Duration.ofMillis(200)};
  private static final int MAX_TRANSACTION_ID_LENGTH = 128;
  private static final int MAX_CODE_CODE_POINTS = 64;
  private static final int MAX_MESSAGE_CODE_POINTS = 512;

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
            // The stream failed while the body was read: an I/O failure whatever the status, as
            // for a timeout (spec D14). Same type as a failure before the headers.
            throw new ResourceAccessException(
                "I/O error while reading the provider response", e.getCause());
          } catch (JacksonException e) {
            return new Answer(
                unknownHttp(response.getStatusCode().value()),
                response.getStatusCode().is5xxServerError());
          }
          if (response.getStatusCode().isError()) {
            var outcome = rejected(body, response.getStatusCode().value());
            return new Answer(
                outcome,
                response.getStatusCode().is5xxServerError()
                    && !(outcome instanceof ProviderOutcome.Rejected));
          }
          if (response.getStatusCode().value() != 200) {
            return new Answer(unknownHttp(response.getStatusCode().value()), false);
          }
          return new Answer(approved(body, 200), false);
        });
  }

  // Spec D6: anything short of a valid APPROVED is UNKNOWN. The balance is never rounded.
  private static ProviderOutcome approved(JsonNode body, int status) {
    var transactionId = body.path("transactionId");
    var balance = body.path("balance");
    var executedAt = body.path("executedAt");
    if (!"APPROVED".equals(body.path("status").stringValue(null))
        || !transactionId.isString()
        || transactionId.stringValue().isBlank()
        || transactionId.stringValue().codePointCount(0, transactionId.stringValue().length())
            > MAX_TRANSACTION_ID_LENGTH
        || transactionId.stringValue().contains("\u0000")
        || !balance.isNumber()
        || !executedAt.isString()) {
      return unknownHttp(status);
    }
    var amount = balance.decimalValue();
    if (amount.stripTrailingZeros().scale() > TransactionOrder.MONEY_SCALE
        || amount.abs().compareTo(TransactionOrder.NUMERIC_19_2_MAXIMUM) > 0) {
      return unknownHttp(status);
    }
    Instant instant;
    try {
      instant = Instant.parse(executedAt.stringValue());
    } catch (DateTimeParseException e) {
      return unknownHttp(status);
    }
    return new ProviderOutcome.Approved(
        transactionId.stringValue(),
        amount.setScale(TransactionOrder.MONEY_SCALE, RoundingMode.UNNECESSARY),
        instant);
  }

  // Spec D6: NUL is removed first, then the code must be non-blank, then both are cut by code
  // points so a surrogate pair is never split.
  private static ProviderOutcome rejected(JsonNode body, int status) {
    var code = body.path("code");
    var message = body.path("message");
    if (!"REJECTED".equals(body.path("status").stringValue(null))
        || !code.isString()
        || !(message.isMissingNode() || message.isNull() || message.isString())) {
      return unknownHttp(status);
    }
    var cleanCode = withoutNul(code.stringValue());
    if (cleanCode.isBlank()) {
      return unknownHttp(status);
    }
    var cleanMessage = message.isString() ? withoutNul(message.stringValue()) : null;
    return new ProviderOutcome.Rejected(
        truncate(cleanCode, MAX_CODE_CODE_POINTS),
        cleanMessage == null ? null : truncate(cleanMessage, MAX_MESSAGE_CODE_POINTS));
  }

  // The cause type names only the status: nothing from the body reaches the log (spec D10).
  private static ProviderOutcome unknownHttp(int status) {
    return new ProviderOutcome.Unknown("http-" + status);
  }

  private static String withoutNul(String value) {
    return value.replace("\u0000", "");
  }

  private static String truncate(String value, int maxCodePoints) {
    if (value.codePointCount(0, value.length()) <= maxCodePoints) {
      return value;
    }
    return value.substring(0, value.offsetByCodePoints(0, maxCodePoints));
  }
}
