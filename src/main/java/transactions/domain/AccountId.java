package transactions.domain;

import java.util.Objects;

public record AccountId(String value) {

  // Column length of V1, counted in code points as PostgreSQL VARCHAR does.
  public static final int MAX_LENGTH = 64;

  // Spec D3 and D13: PostgreSQL text cannot store U+0000, which is checked before blankness. The
  // value is kept as received, with no trimming.
  public AccountId {
    Objects.requireNonNull(value, "value");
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
