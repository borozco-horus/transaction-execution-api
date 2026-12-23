package transactions.domain;

import java.util.Objects;

public record AccountId(String value) {

  // Counted in code points, as PostgreSQL VARCHAR does.
  public static final int MAX_LENGTH = 64;

  public AccountId {
    Objects.requireNonNull(value, "value");
    // PostgreSQL text cannot store NUL. The value is never trimmed.
    if (value.indexOf('\u0000') >= 0) {
      throw new TransactionViolationException(TransactionViolation.INVALID_ACCOUNT_ID);
    }
    if (value.isBlank()) {
      throw new TransactionViolationException(TransactionViolation.BLANK_ACCOUNT_ID);
    }
    if (value.codePointCount(0, value.length()) > MAX_LENGTH) {
      throw new TransactionViolationException(TransactionViolation.ACCOUNT_ID_TOO_LONG);
    }
  }
}
