package transactions.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import transactions.application.query.TransactionFilter;
import transactions.domain.AccountId;
import transactions.domain.Transaction;
import transactions.domain.TransactionOrder;
import transactions.domain.TransactionStatus;
import transactions.domain.TransactionType;

class QueryTransactionsTest {

  private final InMemoryTransactionRepository repository = new InMemoryTransactionRepository();
  private final QueryTransactions queryTransactions = new QueryTransactions(repository);

  @Test
  void firstPageAsksForOffsetZeroAndOneExtraRowWithTheFilterUnchanged() {
    var filter =
        new TransactionFilter("account-1", TransactionStatus.EXECUTED, TransactionType.DEBIT);

    queryTransactions.query(filter, 1, 20);

    assertThat(repository.lastFilter()).isSameAs(filter);
    assertThat(repository.lastOffset()).isZero();
    assertThat(repository.lastLimit()).isEqualTo(21);
  }

  @Test
  void laterPagesSkipWholePages() {
    queryTransactions.query(new TransactionFilter(null, null, null), 3, 20);

    assertThat(repository.lastOffset()).isEqualTo(40L);
    assertThat(repository.lastLimit()).isEqualTo(21);
  }

  @Test
  void theLargestPageWithTheLargestLimitDoesNotOverflow() {
    queryTransactions.query(new TransactionFilter(null, null, null), Integer.MAX_VALUE, 100);

    assertThat(repository.lastOffset()).isEqualTo(214_748_364_600L);
    assertThat(repository.lastLimit()).isEqualTo(101);
  }

  @Test
  void anExtraRowMeansThereIsANextPageAndIsNotReturned() {
    var rows = rows(4);
    repository.returnOnFind(rows);

    var page = queryTransactions.query(new TransactionFilter(null, null, null), 1, 3);

    assertThat(page.items()).containsExactlyElementsOf(rows.subList(0, 3));
    assertThat(page.hasNext()).isTrue();
  }

  @Test
  void exactlyLimitRowsMeansThereIsNoNextPage() {
    var rows = rows(3);
    repository.returnOnFind(rows);

    var page = queryTransactions.query(new TransactionFilter(null, null, null), 1, 3);

    assertThat(page.items()).containsExactlyElementsOf(rows);
    assertThat(page.hasNext()).isFalse();
  }

  @Test
  void noRowsMeansAnEmptyPageWithoutNext() {
    var page = queryTransactions.query(new TransactionFilter(null, null, null), 5, 3);

    assertThat(page.items()).isEmpty();
    assertThat(page.hasNext()).isFalse();
  }

  private static List<Transaction> rows(int count) {
    return IntStream.range(0, count)
        .mapToObj(i ->
            Transaction.pending(
                new UUID(0L, i),
                new AccountId("account-1"),
                new TransactionOrder(TransactionType.CREDIT, new BigDecimal("10.00"), "MXN"),
                null,
                Instant.parse("2026-11-27T10:00:00Z")))
        .toList();
  }
}
