package transactions.api;

import java.math.BigDecimal;
import transactions.domain.TransactionType;

public record ExecuteTransactionRequest(
    String accountId,
    TransactionType type,
    BigDecimal amount,
    String currency,
    String description) {

  // Spec A3 and D3: required fields are checked here, before any business rule.
  void requireFields() {
    requireText(accountId, "accountId");
    if (type == null) {
      throw missing("type");
    }
    if (amount == null) {
      throw missing("amount");
    }
    requireText(currency, "currency");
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
