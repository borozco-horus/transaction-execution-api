package transactions.api;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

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
          assertThat(event.getFormattedMessage())
              .isEqualTo(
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
            assertThat(event.getFormattedMessage())
                .startsWith("Unexpected error: errorType=java.lang.IllegalStateException,")
                .contains("rootCauseType=java.lang.")
                .endsWith("sqlState=-"));
  }
}
