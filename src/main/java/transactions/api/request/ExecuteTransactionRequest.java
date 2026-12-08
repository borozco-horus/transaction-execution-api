package transactions.api.request;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import transactions.api.error.InvalidRequestException;
import transactions.application.command.ExecuteTransactionCommand;
import transactions.domain.AccountId;
import transactions.domain.TransactionType;

public record ExecuteTransactionRequest(
    String accountId, String type, BigDecimal amount, String currency, String description) {

  // Column length of V1, counted in code points as PostgreSQL VARCHAR does.
  public static final int MAX_DESCRIPTION_LENGTH = 255;

  // Spec D3: enum values match exactly; Jackson's enum reader would trim them first.
  private static final Set<String> TYPE_NAMES =
      Arrays.stream(TransactionType.values()).map(Enum::name).collect(Collectors.toSet());

  // Spec A3 and D3: required fields are checked here, before any business rule.
  public void validate() {
    if (accountId == null) {
      throw missing("accountId");
    }
    // The domain owns the accountId rules (spec D13); this throws on the first one broken.
    new AccountId(accountId);
    if (type == null) {
      throw missing("type");
    }
    if (!TYPE_NAMES.contains(type)) {
      throw new InvalidRequestException(InvalidRequestException.INVALID_FIELD_VALUE, "type");
    }
    if (amount == null) {
      throw missing("amount");
    }
    requireText(currency, "currency");
    if (description != null) {
      requireNoNul(description, "description");
      requireMaxLength(description, MAX_DESCRIPTION_LENGTH, "description");
    }
  }

  /** Call after {@link #validate()}, which guarantees every conversion below succeeds. */
  public ExecuteTransactionCommand toCommand(String idempotencyKey) {
    return new ExecuteTransactionCommand(
        new AccountId(accountId),
        TransactionType.valueOf(type),
        amount,
        currency,
        description,
        idempotencyKey);
  }

  private static void requireMaxLength(String value, int maxLength, String field) {
    if (value.codePointCount(0, value.length()) > maxLength) {
      throw new InvalidRequestException(InvalidRequestException.FIELD_TOO_LONG, field);
    }
  }

  private static void requireText(String value, String field) {
    if (value == null) {
      throw missing(field);
    }
    requireNoNul(value, field);
    if (value.isBlank()) {
      throw missing(field);
    }
  }

  // Spec D3 and AC 39: PostgreSQL text cannot store U+0000.
  private static void requireNoNul(String value, String field) {
    if (value.indexOf('\u0000') >= 0) {
      throw new InvalidRequestException(InvalidRequestException.INVALID_FIELD_VALUE, field);
    }
  }

  private static InvalidRequestException missing(String field) {
    return new InvalidRequestException(InvalidRequestException.MISSING_FIELD, field);
  }
}
