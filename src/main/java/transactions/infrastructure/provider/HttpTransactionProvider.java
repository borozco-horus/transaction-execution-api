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
  // Spec D19: the full backoff before each retry; the wait is random between half of it and it.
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
    var outcome = sendAndRecord(request);
    for (int retry = 0; mayRetry(outcome, retry, start) && waitBeforeRetry(retry); retry++) {
      outcome = sendAndRecord(request);
    }
    return outcome;
  }

  // A retry must fit in half the response timeout, its full wait and a connect timeout included.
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

  // Returns false when the circuit refuses the next attempt or the wait is interrupted. The wait
  // is random between half the backoff and the whole of it.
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
