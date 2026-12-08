package transactions.application.command;

import java.math.BigDecimal;
import transactions.domain.AccountId;
import transactions.domain.TransactionType;

/** {@code description} and {@code idempotencyKey} are optional: null means absent. */
public record ExecuteTransactionCommand(
    AccountId accountId,
    TransactionType type,
    BigDecimal amount,
    String currency,
    String description,
    String idempotencyKey) {}
