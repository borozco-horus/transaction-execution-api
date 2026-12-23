package transactions.application.query;

import java.util.Optional;
import transactions.domain.Transaction;

public class GetTransactionByIdHandler {

  private final TransactionQueryRepository repository;

  public GetTransactionByIdHandler(TransactionQueryRepository repository) {
    this.repository = repository;
  }

  public Optional<Transaction> handle(GetTransactionByIdQuery query) {
    return repository.findById(query.id());
  }
}
