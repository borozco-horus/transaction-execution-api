package transactions.application.query;

import java.util.List;
import transactions.domain.Transaction;

public record TransactionPage(List<Transaction> items, boolean hasNext) {}
