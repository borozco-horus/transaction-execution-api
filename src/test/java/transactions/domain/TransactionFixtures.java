package transactions.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Sample transactions for tests whose expectations do not depend on the amount or the account. */
public final class TransactionFixtures {

  private TransactionFixtures() {}

  /** A PENDING CREDIT of 10.00 MXN for account-1 without description. */
  public static Transaction pendingCredit(UUID id, Instant createdAt) {
    return Transaction.pending(
        id,
        new AccountId("account-1"),
        new TransactionOrder(TransactionType.CREDIT, new BigDecimal("10.00"), "MXN"),
        null,
        createdAt);
  }
}
