package transactions.api;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;

// Spec D18 and AC 65. The SQL case is in ExecuteTransactionApiIT and DatabaseUnavailableApiIT.
class ApiExceptionHandlerTest {

  private final Logger logger = (Logger) LoggerFactory.getLogger(ApiExceptionHandler.class);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

  @BeforeEach
  void captureLogs() {
    logs.start();
    logger.addAppender(logs);
  }

  @AfterEach
  void releaseLogs() {
    logger.detachAppender(logs);
  }

  @Test
  void unexpectedErrorWithoutSqlExceptionLogsTypesAndNoSqlStateOrMessage() {
    var error =
        new IllegalStateException(
            "outer-secret", new RuntimeException("middle-secret", new ArithmeticException("root")));

    new ApiExceptionHandler().unexpected(error);

    assertThat(logs.list)
        .singleElement()
        .satisfies(event -> {
          assertThat(event.getLevel()).isEqualTo(Level.ERROR);
          assertThat(event.getThrowableProxy()).isNull();
          assertThat(event.getFormattedMessage().lines().findFirst())
              .contains(
                  "Unexpected error: errorType=java.lang.IllegalStateException,"
                      + " rootCauseType=java.lang.ArithmeticException, sqlState=-");
        });
  }

  @Test
  void unexpectedErrorWithACauseCycleStillLogs() {
    var first = new IllegalStateException("first");
    var second = new IllegalArgumentException("second", first);
    first.initCause(second);

    new ApiExceptionHandler().unexpected(first);

    assertThat(logs.list)
        .singleElement()
        .satisfies(event ->
            assertThat(event.getFormattedMessage().lines().findFirst())
                .hasValueSatisfying(line ->
                    assertThat(line)
                        .startsWith("Unexpected error: errorType=java.lang.IllegalStateException,")
                        .contains("rootCauseType=java.lang.")
                        .endsWith("sqlState=-")));
  }

  // Spec D18, AC 72: the frames of the root cause, none of the messages.
  @Test
  void unexpectedErrorLogsTheRootCauseFramesAndNoMessageOfTheChain() {
    var root = new ArithmeticException("amount 4321.09 of distinct-account-77");
    var error = wrap("description distinct description", wrap("middle distinct-account-77", root));

    new ApiExceptionHandler().unexpected(error);

    var message = logs.list.getFirst().getFormattedMessage();
    assertThat(message)
        .containsPattern(
            "\\nat transactions\\.api\\.ApiExceptionHandlerTest\\."
                + "unexpectedErrorLogsTheRootCauseFramesAndNoMessageOfTheChain:\\d+")
        .doesNotContain("4321.09", "distinct-account-77", "distinct description", "middle")
        .doesNotContain("ApiExceptionHandlerTest.wrap");
    assertThat(logs.list.getFirst().getThrowableProxy()).isNull();
  }

  @Test
  void unexpectedErrorLogsAtMostFiftyFrames() {
    var root = new ArithmeticException("root");
    var frames = new StackTraceElement[60];
    for (var i = 0; i < frames.length; i++) {
      frames[i] = new StackTraceElement("pkg.Deep", "frame" + i, "Deep.java", i + 1);
    }
    root.setStackTrace(frames);

    new ApiExceptionHandler().unexpected(wrap("outer", root));

    var message = logs.list.getFirst().getFormattedMessage();
    assertThat(message.lines().filter(line -> line.startsWith("at "))).hasSize(50);
    assertThat(message).contains("at pkg.Deep.frame0:1", "at pkg.Deep.frame49:50");
    assertThat(message).doesNotContain("frame50");
  }

  @Test
  void databaseUnavailableLinesCarryNoFrames() {
    new ApiExceptionHandler()
        .databaseUnavailable(new DataAccessResourceFailureException("secret", new IOException()));

    assertThat(logs.list.getFirst().getFormattedMessage())
        .startsWith("Database unavailable: errorType=")
        .doesNotContain("\nat ");
  }

  private static RuntimeException wrap(String message, Throwable cause) {
    return new IllegalStateException(message, cause);
  }
}
