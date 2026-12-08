package transactions.api.response;

import java.util.List;
import transactions.application.query.TransactionPage;

public record TransactionPageResponse(
    List<TransactionResponse> items, int page, int limit, boolean hasNext) {

  public static TransactionPageResponse from(TransactionPage result, int page, int limit) {
    return new TransactionPageResponse(
        result.items().stream().map(TransactionResponse::from).toList(),
        page,
        limit,
        result.hasNext());
  }
}
