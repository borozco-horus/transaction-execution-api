package transactions.application.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import transactions.domain.AccountId;
import transactions.domain.Transaction;
import transactions.domain.TransactionOrder;
import transactions.domain.TransactionType;

class GetTransactionByIdHandlerTest {

  private final InMemoryTransactionQueryRepository repository =
      new InMemoryTransactionQueryRepository();
  private final GetTransactionByIdHandler handler = new GetTransactionByIdHandler(repository);

  @Test
  void returnsTheStoredTransactionWithThatId() {
    var wanted = transaction(new UUID(0L, 1));
    repository.store(transaction(new UUID(0L, 2)));
    repository.store(wanted);

    assertThat(handler.handle(new GetTransactionByIdQuery(wanted.id()))).contains(wanted);
  }

  @Test
  void returnsNothingForAnUnknownId() {
    repository.store(transaction(new UUID(0L, 1)));

    assertThat(handler.handle(new GetTransactionByIdQuery(new UUID(0L, 9)))).isEmpty();
  }

  private static Transaction transaction(UUID id) {
    return Transaction.pending(
        id,
        new AccountId("account-1"),
        new TransactionOrder(TransactionType.CREDIT, new BigDecimal("10.00"), "MXN"),
        null,
        Instant.parse("2026-11-27T10:00:00Z"));
  }
}
