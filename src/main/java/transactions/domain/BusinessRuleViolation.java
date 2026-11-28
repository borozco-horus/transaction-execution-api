package transactions.domain;

public enum BusinessRuleViolation {
  AMOUNT_TOO_LOW,
  DEBIT_LIMIT_EXCEEDED,
  UNSUPPORTED_CURRENCY,
  INVALID_AMOUNT_SCALE
}
