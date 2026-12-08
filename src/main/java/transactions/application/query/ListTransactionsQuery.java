package transactions.application.query;

/** {@code page} starts at 1; the caller has already checked both bounds (spec D7, D16). */
public record ListTransactionsQuery(TransactionFilter filter, int page, int limit) {}
