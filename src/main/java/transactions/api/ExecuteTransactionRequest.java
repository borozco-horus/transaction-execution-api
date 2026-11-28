package transactions.api;

import java.math.BigDecimal;
import transactions.domain.TransactionType;

public record ExecuteTransactionRequest(
    String accountId,
    TransactionType type,
    BigDecimal amount,
    String currency,
    String description) {

  // Column lengths of V1, counted in code points as PostgreSQL VARCHAR does.
  static final int MAX_ACCOUNT_ID_LENGTH = 64;
  static final int MAX_DESCRIPTION_LENGTH = 255;

  // Spec A3 and D3: required fields are checked here, before any business rule.
  void requireFields() {
    requireText(accountId, "accountId");
    requireMaxLength(accountId, MAX_ACCOUNT_ID_LENGTH, "accountId");
    if (type == null) {
      throw missing("type");
    }
    if (amount == null) {
      throw missing("amount");
    }
    requireText(currency, "currency");
    if (description != null) {
      requireMaxLength(description, MAX_DESCRIPTION_LENGTH, "description");
    }
  }

  private static void requireMaxLength(String value, int maxLength, String field) {
    if (value.codePointCount(0, value.length()) > maxLength) {
      throw new InvalidRequestException("FIELD_TOO_LONG", field);
    }
  }

  private static void requireText(String value, String field) {
    if (value == null || value.isBlank()) {
      throw missing(field);
    }
  }

  private static InvalidRequestException missing(String field) {
    return new InvalidRequestException("MISSING_FIELD", field);
  }
}
