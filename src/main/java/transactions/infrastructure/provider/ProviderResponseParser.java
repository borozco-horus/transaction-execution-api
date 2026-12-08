package transactions.infrastructure.provider;

import java.io.InputStream;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import org.springframework.http.HttpStatusCode;
import tools.jackson.core.JacksonException;
import tools.jackson.core.exc.JacksonIOException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import transactions.application.command.ProviderOutcome;
import transactions.domain.MoneyAmount;
import transactions.domain.TransactionViolationException;

/** Turns a provider response body into an outcome; nothing from the body reaches a log. */
final class ProviderResponseParser {

  private static final int MAX_TRANSACTION_ID_LENGTH = 128;
  private static final int MAX_CODE_CODE_POINTS = 64;
  private static final int MAX_MESSAGE_CODE_POINTS = 512;

  // Floats are read as BigDecimal so a balance never passes through double.
  private static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

  private ProviderResponseParser() {}

  static ProviderAnswer parse(HttpStatusCode status, InputStream body) {
    JsonNode json;
    try {
      json = JSON.readTree(body);
    } catch (JacksonIOException e) {
      // The request was sent, so this is never NotReached, whatever the stream raised. It is a
      // failure for the breaker whatever the status (spec D14).
      return new ProviderAnswer(
          new ProviderOutcome.Unknown(e.getCause().getClass().getName()), true);
    } catch (JacksonException e) {
      return new ProviderAnswer(unknownHttp(status.value()), status.is5xxServerError());
    }
    return classify(status, json);
  }

  // Spec D14: of the responses that were read, only a 5xx without a valid REJECTED body is a
  // failure for the breaker.
  static ProviderAnswer classify(HttpStatusCode status, JsonNode body) {
    if (status.isError()) {
      var outcome = rejected(body, status.value());
      return new ProviderAnswer(
          outcome, status.is5xxServerError() && !(outcome instanceof ProviderOutcome.Rejected));
    }
    if (status.value() != 200) {
      return new ProviderAnswer(unknownHttp(status.value()), false);
    }
    return new ProviderAnswer(approved(body), false);
  }

  // Spec D6: anything short of a valid APPROVED is UNKNOWN.
  static ProviderOutcome approved(JsonNode body) {
    if (!"APPROVED".equals(body.path("status").stringValue(null))) {
      return unknownHttp(200);
    }
    var transactionId = validTransactionId(body.path("transactionId"));
    var balance = validBalance(body.path("balance"));
    var executedAt = validExecutedAt(body.path("executedAt"));
    if (transactionId.isEmpty() || balance.isEmpty() || executedAt.isEmpty()) {
      return unknownHttp(200);
    }
    return new ProviderOutcome.Approved(transactionId.get(), balance.get(), executedAt.get());
  }

  private static Optional<String> validTransactionId(JsonNode node) {
    return Optional.of(node)
        .filter(JsonNode::isString)
        .map(JsonNode::stringValue)
        .filter(id -> !id.isBlank())
        .filter(id -> id.codePointCount(0, id.length()) <= MAX_TRANSACTION_ID_LENGTH)
        .filter(id -> !id.contains("\u0000"));
  }

  // The balance is never rounded.
  private static Optional<BigDecimal> validBalance(JsonNode node) {
    if (!node.isNumber()) {
      return Optional.empty();
    }
    try {
      return Optional.of(new MoneyAmount(node.decimalValue()).value());
    } catch (TransactionViolationException e) {
      return Optional.empty();
    }
  }

  private static Optional<Instant> validExecutedAt(JsonNode node) {
    if (!node.isString()) {
      return Optional.empty();
    }
    try {
      return Optional.of(Instant.parse(node.stringValue()));
    } catch (DateTimeParseException e) {
      return Optional.empty();
    }
  }

  // Spec D6: NUL is removed first, then the code must be non-blank, then both are cut by code
  // points so a surrogate pair is never split.
  static ProviderOutcome rejected(JsonNode body, int status) {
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
  static ProviderOutcome unknownHttp(int status) {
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
