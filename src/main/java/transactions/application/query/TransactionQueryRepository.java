package transactions.application.query;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import transactions.domain.Transaction;

public interface TransactionQueryRepository {

  Optional<Transaction> findById(UUID id);

  /** Returns at most {@code limit} rows ordered by createdAt descending, then id descending. */
  List<Transaction> findPage(TransactionFilter filter, long offset, int limit);
}
