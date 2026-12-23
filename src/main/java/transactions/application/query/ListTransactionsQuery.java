package transactions.application.query;

public record ListTransactionsQuery(TransactionFilter filter, int page, int limit) {}
