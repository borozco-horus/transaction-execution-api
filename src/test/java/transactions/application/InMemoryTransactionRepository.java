package transactions.application;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import transactions.application.command.KeyedTransaction;
import transactions.application.command.TransactionCommandRepository;
import transactions.application.query.TransactionFilter;
import transactions.application.query.TransactionQueryRepository;
import transactions.domain.Transaction;
import transactions.domain.TransactionStatus;

class InMemoryTransactionRepository
    implements TransactionCommandRepository, TransactionQueryRepository {

  private record StoredKey(UUID id, byte[] requestHash) {}

  private final List<Transaction> rows = new ArrayList<>();
  private final Map<String, StoredKey> keys = new HashMap<>();
  private boolean updatesMatchNoRow;
  private boolean anotherRequestWinsMarking;
  private RuntimeException readFailure;
  private RuntimeException updateFailure;
  private List<Transaction> foundRows = List.of();
  private TransactionFilter lastFilter;
  private long lastOffset;
  private int lastLimit;

  @Override
  public void insert(Transaction pending) {
    rows.add(pending);
  }

  @Override
  public boolean insertIfKeyAbsent(Transaction pending, String idempotencyKey, byte[] requestHash) {
    if (keys.containsKey(idempotencyKey)) {
      return false;
    }
    rows.add(pending);
    keys.put(idempotencyKey, new StoredKey(pending.id(), requestHash));
    return true;
  }

  @Override
  public Optional<KeyedTransaction> findByIdempotencyKey(String idempotencyKey) {
    var stored = keys.get(idempotencyKey);
    if (stored == null) {
      return Optional.empty();
    }
    return findById(stored.id()).map(row -> new KeyedTransaction(row, stored.requestHash()));
  }

  @Override
  public boolean updateIfPending(Transaction completed) {
    if (updateFailure != null) {
      throw updateFailure;
    }
    if (updatesMatchNoRow) {
      return false;
    }
    for (int i = 0; i < rows.size(); i++) {
      Transaction current = rows.get(i);
      if (current.id().equals(completed.id()) && current.status() == TransactionStatus.PENDING) {
        rows.set(i, completed);
        return true;
      }
    }
    return false;
  }

  @Override
  public boolean markPendingIfFailed(UUID id) {
    if (anotherRequestWinsMarking) {
      rows.replaceAll(row -> row.id().equals(id) ? row.pendingAgain() : row);
      return false;
    }
    for (int i = 0; i < rows.size(); i++) {
      Transaction current = rows.get(i);
      if (current.id().equals(id) && current.status() == TransactionStatus.FAILED) {
        rows.set(i, current.pendingAgain());
        return true;
      }
    }
    return false;
  }

  @Override
  public Optional<Transaction> findById(UUID id) {
    if (readFailure != null) {
      throw readFailure;
    }
    return rows.stream().filter(row -> row.id().equals(id)).findFirst();
  }

  @Override
  public List<Transaction> findPage(TransactionFilter filter, long offset, int limit) {
    lastFilter = filter;
    lastOffset = offset;
    lastLimit = limit;
    return foundRows;
  }

  void returnOnFind(List<Transaction> found) {
    foundRows = found;
  }

  TransactionFilter lastFilter() {
    return lastFilter;
  }

  long lastOffset() {
    return lastOffset;
  }

  int lastLimit() {
    return lastLimit;
  }

  void replace(Transaction row) {
    rows.replaceAll(current -> current.id().equals(row.id()) ? row : current);
  }

  void delete(UUID id) {
    rows.removeIf(row -> row.id().equals(id));
  }

  void makeUpdatesMatchNoRow() {
    updatesMatchNoRow = true;
  }

  void letAnotherRequestWinTheMarking() {
    anotherRequestWinsMarking = true;
  }

  void failUpdatesWith(RuntimeException failure) {
    updateFailure = failure;
  }

  void failReadsWith(RuntimeException failure) {
    readFailure = failure;
  }

  List<Transaction> rows() {
    return List.copyOf(rows);
  }
}
