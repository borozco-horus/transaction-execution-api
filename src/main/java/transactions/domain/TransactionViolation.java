package transactions.domain;

public enum TransactionViolation {
  AMOUNT_TOO_LOW,
  DEBIT_LIMIT_EXCEEDED,
  UNSUPPORTED_CURRENCY,
  INVALID_AMOUNT_SCALE,
  AMOUNT_OUT_OF_RANGE
}
