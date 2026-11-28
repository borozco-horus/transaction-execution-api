package transactions.api;

import java.math.BigDecimal;
import transactions.domain.TransactionType;

public record ExecuteTransactionRequest(
    String accountId,
    TransactionType type,
    BigDecimal amount,
    String currency,
    String description) {}
