package transactions.api.request;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import transactions.api.error.InvalidRequestException;
import transactions.api.error.RequestError;
import transactions.application.command.ExecuteTransactionCommand;
import transactions.domain.AccountId;
import transactions.domain.TransactionType;

public record ExecuteTransactionRequest(
    String accountId, String type, BigDecimal amount, String currency, String description) {

  public static final int MAX_DESCRIPTION_LENGTH = 255;

  // Names must match exactly; Jackson's enum reader would trim the value first.
  private static final Set<String> TYPE_NAMES =
      Arrays.stream(TransactionType.values()).map(Enum::name).collect(Collectors.toSet());

  record Valid(
      AccountId accountId,
      TransactionType type,
      BigDecimal amount,
      String currency,
      String description) {

    ExecuteTransactionCommand toCommand(String idempotencyKey) {
      return new ExecuteTransactionCommand(
          accountId, type, amount, currency, description, idempotencyKey);
    }
  }

  Valid validated() {
    var validAccountId = new AccountId(required(accountId, "accountId"));
    var validType = transactionType(required(type, "type"));
    required(amount, "amount");
    requireText(currency, "currency");
    if (description != null) {
      requireNoNul(description, "description");
      requireMaxLength(description, MAX_DESCRIPTION_LENGTH, "description");
    }
    return new Valid(validAccountId, validType, amount, currency, description);
  }

  private static TransactionType transactionType(String name) {
    if (!TYPE_NAMES.contains(name)) {
      throw InvalidRequestException.of(RequestError.INVALID_FIELD_VALUE, "type");
    }
    return TransactionType.valueOf(name);
  }

  private static <T> T required(T value, String field) {
    if (value == null) {
      throw missing(field);
    }
    return value;
  }

  private static void requireMaxLength(String value, int maxLength, String field) {
    if (value.codePointCount(0, value.length()) > maxLength) {
      throw InvalidRequestException.of(RequestError.FIELD_TOO_LONG, field);
    }
  }

  private static void requireText(String value, String field) {
    requireNoNul(required(value, field), field);
    if (value.isBlank()) {
      throw missing(field);
    }
  }

  private static void requireNoNul(String value, String field) {
    if (value.indexOf('\u0000') >= 0) {
      throw InvalidRequestException.of(RequestError.INVALID_FIELD_VALUE, field);
    }
  }

  private static InvalidRequestException missing(String field) {
    return InvalidRequestException.of(RequestError.MISSING_FIELD, field);
  }
}
