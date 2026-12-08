package transactions.infrastructure.provider;

import java.math.RoundingMode;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import tools.jackson.databind.JsonNode;
import transactions.application.command.ProviderOutcome;
import transactions.domain.TransactionOrder;

/** Turns a provider response body into an outcome; nothing from the body reaches a log. */
final class ProviderResponseParser {

  private static final int MAX_TRANSACTION_ID_LENGTH = 128;
  private static final int MAX_CODE_CODE_POINTS = 64;
  private static final int MAX_MESSAGE_CODE_POINTS = 512;

  private ProviderResponseParser() {}

  // Spec D6: anything short of a valid APPROVED is UNKNOWN. The balance is never rounded.
  static ProviderOutcome approved(JsonNode body) {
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
      return unknownHttp(200);
    }
    var amount = balance.decimalValue();
    if (amount.stripTrailingZeros().scale() > TransactionOrder.MONEY_SCALE
        || amount.abs().compareTo(TransactionOrder.NUMERIC_19_2_MAXIMUM) > 0) {
      return unknownHttp(200);
    }
    Instant instant;
    try {
      instant = Instant.parse(executedAt.stringValue());
    } catch (DateTimeParseException e) {
      return unknownHttp(200);
    }
    return new ProviderOutcome.Approved(
        transactionId.stringValue(),
        amount.setScale(TransactionOrder.MONEY_SCALE, RoundingMode.UNNECESSARY),
        instant);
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
