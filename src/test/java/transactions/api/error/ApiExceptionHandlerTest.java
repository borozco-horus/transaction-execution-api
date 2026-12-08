package transactions.api.error;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import org.apache.tomcat.util.http.InvalidParameterException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
            "\\nat transactions\\.api\\.error\\.ApiExceptionHandlerTest\\."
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

  // The sentences are copied from the table of spec D21. A blank field means no field.
  @ParameterizedTest(name = "{0} {1}")
  @CsvSource(
      delimiter = '|',
      value = {
        "MALFORMED_REQUEST |  | The request body must be one JSON object without duplicate keys.",
        "UNKNOWN_FIELD | anything | The field is not allowed. Allowed fields: accountId, type, amount, currency, description.",
        "MISSING_FIELD | accountId | accountId is required and must not be blank.",
        "MISSING_FIELD | type | type is required.",
        "MISSING_FIELD | amount | amount is required.",
        "MISSING_FIELD | currency | currency is required and must not be blank.",
        "INVALID_FIELD_VALUE | accountId | accountId must be a string without the NUL character.",
        "INVALID_FIELD_VALUE | type | type must be CREDIT or DEBIT.",
        "INVALID_FIELD_VALUE | amount | amount must be a JSON number.",
        "INVALID_FIELD_VALUE | currency | currency must be a string without the NUL character.",
        "INVALID_FIELD_VALUE | description | description must be a string without the NUL character, or null.",
        "FIELD_TOO_LONG | accountId | accountId must have at most 64 characters.",
        "FIELD_TOO_LONG | description | description must have at most 255 characters.",
        "INVALID_IDEMPOTENCY_KEY |  | Idempotency-Key must be sent once and have 1 to 64 printable ASCII characters without spaces.",
        "INVALID_TRANSACTION_ID |  | The transaction id must be a UUID written as 8-4-4-4-12 hexadecimal digits.",
        "INVALID_QUERY_PARAMETER | accountId | accountId must be given once, not blank, with at most 64 characters and without the NUL character.",
        "INVALID_QUERY_PARAMETER | status | status must be given once and be one of PENDING, EXECUTED, REJECTED, UNKNOWN, FAILED.",
        "INVALID_QUERY_PARAMETER | type | type must be given once and be CREDIT or DEBIT.",
        "INVALID_QUERY_PARAMETER | page | page must be given once and be a whole number from 1 to 2147483647, and page times limit must not exceed 10000.",
        "INVALID_QUERY_PARAMETER | limit | limit must be given once and be a whole number from 1 to 100.",
        "UNKNOWN_QUERY_PARAMETER | anything | The query parameter is not allowed. Allowed parameters: accountId, status, type, page, limit."
      })
  void aBadRequestCarriesTheFixedDetailOfItsCodeAndField(
      RequestError error, String field, String expectedDetail) {
    var response =
        new ApiExceptionHandler().invalidRequest(InvalidRequestException.of(error, field));

    assertThat(response.getStatusCode().value()).isEqualTo(400);
    assertThat(response.getBody().getDetail()).isEqualTo(expectedDetail);
  }

  @Test
  void theQueryStringMalformedRequestHasItsOwnDetail() {
    var response =
        new ApiExceptionHandler().undecodableQueryString(new InvalidParameterException("%zz"));

    assertThat(response.getBody().getDetail())
        .isEqualTo(
            "The query string must be valid percent-encoded UTF-8 and every parameter needs a name.");
  }

  @Test
  void aCombinationOutsideTheTableKeepsTheGenericDetail() {
    var response =
        new ApiExceptionHandler()
            .invalidRequest(InvalidRequestException.of(RequestError.MISSING_FIELD, "description"));

    assertThat(response.getBody().getDetail()).isEqualTo("The request is not valid.");
  }
}
