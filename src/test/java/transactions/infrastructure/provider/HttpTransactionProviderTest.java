package transactions.infrastructure.provider;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketException;
import java.net.http.HttpConnectTimeoutException;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.UnresolvedAddressException;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;
import transactions.application.command.ProviderOutcome;

class HttpTransactionProviderTest {

  @Test
  void connectExceptionCausedByAClosedChannelIsNotReached() {
    assertThat(classify(connectException(new ClosedChannelException())))
        .isEqualTo(new ProviderOutcome.NotReached());
  }

  @Test
  void connectExceptionCausedByAnUnresolvedAddressIsNotReached() {
    assertThat(classify(connectException(new UnresolvedAddressException())))
        .isEqualTo(new ProviderOutcome.NotReached());
  }

  @Test
  void connectExceptionWithAnotherCauseIsUnknown() {
    assertThat(classify(connectException(new SocketException("Network is unreachable"))))
        .isInstanceOf(ProviderOutcome.Unknown.class);
  }

  @Test
  void connectExceptionWithoutACauseIsUnknown() {
    assertThat(classify(new ConnectException("Connection refused")))
        .isInstanceOf(ProviderOutcome.Unknown.class);
  }

  @Test
  void connectTimeoutCausedByAConnectExceptionIsNotReached() {
    var timeout = new HttpConnectTimeoutException("HTTP connect timed out");
    timeout.initCause(new ConnectException("HTTP connect timed out"));

    assertThat(classify(timeout)).isEqualTo(new ProviderOutcome.NotReached());
  }

  private static ProviderOutcome classify(IOException cause) {
    return HttpTransactionProvider.notSentOrUnknown(
        new ResourceAccessException("I/O error on POST request", cause));
  }

  private static ConnectException connectException(Throwable cause) {
    var exception = new ConnectException();
    exception.initCause(cause);
    return exception;
  }
}
