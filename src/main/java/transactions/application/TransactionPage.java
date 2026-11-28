package transactions.application;

import java.util.List;
import transactions.domain.Transaction;

public record TransactionPage(List<Transaction> items, boolean hasNext) {}
