package transactions.infrastructure.provider;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.net.ConnectException;
import java.net.http.HttpConnectTimeoutException;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.UnresolvedAddressException;
import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import transactions.application.command.ProviderOutcome;
import transactions.application.command.TransactionProvider;
import transactions.domain.Transaction;

public class HttpTransactionProvider implements TransactionProvider {

  private static final String EXECUTE_PATH = "/provider/v1/execute";
  private static final Duration[] BACKOFFS = {Duration.ofMillis(100), Duration.ofMillis(200)};

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final RestClient client;
  private final Semaphore calls;
  private final CircuitBreaker breaker;
  private final Duration connectTimeout;
  private final Duration responseTimeout;
  private final Backoff backoff;

  HttpTransactionProvider(
      ProviderProperties properties, RestClient client, CircuitBreaker breaker, Backoff backoff) {
    this.calls = new Semaphore(properties.maxConcurrentCalls());
    this.connectTimeout = properties.connectTimeout();
    this.responseTimeout = properties.responseTimeout();
    this.client = client;
    this.breaker = breaker;
    this.backoff = backoff;
  }

  @Override
  public ProviderOutcome execute(Transaction pending) {
    var request =
        JSON.createObjectNode()
            .put("accountId", pending.accountId())
            .put("type", pending.type().name())
            .put("amount", pending.amount())
            .put("currency", pending.currency());
    if (!calls.tryAcquire()) {
      return new ProviderOutcome.NotReached();
    }
    try {
      return attempt(request);
    } finally {
      calls.release();
    }
  }

  // Only a call proven not sent is retried; every attempt needs its own circuit permission.
  private ProviderOutcome attempt(ObjectNode request) {
    var start = System.nanoTime();
    if (!breaker.tryAcquirePermission()) {
      return new ProviderOutcome.NotReached();
    }
    var outcome = sendAndRecord(request);
    for (int retry = 0; mayRetry(outcome, retry, start) && waitBeforeRetry(retry); retry++) {
      outcome = sendAndRecord(request);
    }
    return outcome;
  }

  private boolean mayRetry(ProviderOutcome outcome, int retry, long start) {
    if (!(outcome instanceof ProviderOutcome.NotReached) || retry == BACKOFFS.length) {
      return false;
    }
    var elapsed = Duration.ofNanos(System.nanoTime() - start);
    return elapsed
            .plus(BACKOFFS[retry])
            .plus(connectTimeout)
            .compareTo(responseTimeout.dividedBy(2))
        <= 0;
  }

  private boolean waitBeforeRetry(int retry) {
    if (!breaker.tryAcquirePermission()) {
      return false;
    }
    var fullWait = BACKOFFS[retry].toMillis();
    try {
      backoff.pause(
          Duration.ofMillis(ThreadLocalRandom.current().nextLong(fullWait / 2, fullWait + 1)));
      return true;
    } catch (InterruptedException e) {
      breaker.releasePermission();
      Thread.currentThread().interrupt();
      return false;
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

  private static final class ProviderFailure extends RuntimeException {
    ProviderFailure() {
      super("provider answered 5xx without a valid REJECTED body", null, false, false);
    }
  }

  // HttpConnectTimeoutException is matched by its own type: its parent HttpTimeoutException is also
  // raised after the connection exists, when the request may have been sent.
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

  private ProviderAnswer send(ObjectNode request) {
    return client
        .post()
        .uri(EXECUTE_PATH)
        .contentType(MediaType.APPLICATION_JSON)
        .body(JSON.writeValueAsBytes(request))
        .exchange((req, response) ->
            ProviderResponseParser.parse(response.getStatusCode(), response.getBody()));
  }
}
