package transactions.api;

import org.springframework.util.MultiValueMap;
import transactions.application.TransactionFilter;
import transactions.domain.TransactionStatus;
import transactions.domain.TransactionType;

class TransactionQueryParameters {

  private static final int DEFAULT_PAGE = 1;
  private static final int DEFAULT_LIMIT = 20;

  private final TransactionFilter filter;

  TransactionQueryParameters(MultiValueMap<String, String> parameters) {
    var status = parameters.getFirst("status");
    var type = parameters.getFirst("type");
    this.filter =
        new TransactionFilter(
            parameters.getFirst("accountId"),
            status == null ? null : TransactionStatus.valueOf(status),
            type == null ? null : TransactionType.valueOf(type));
  }

  TransactionFilter filter() {
    return filter;
  }

  int page() {
    return DEFAULT_PAGE;
  }

  int limit() {
    return DEFAULT_LIMIT;
  }
}
