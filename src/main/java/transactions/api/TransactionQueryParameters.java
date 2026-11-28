package transactions.api;

import org.springframework.util.MultiValueMap;
import transactions.application.TransactionFilter;
import transactions.domain.TransactionStatus;
import transactions.domain.TransactionType;

class TransactionQueryParameters {

  private static final int DEFAULT_PAGE = 1;
  private static final int DEFAULT_LIMIT = 20;

  private final TransactionFilter filter;
  private final int page;
  private final int limit;

  TransactionQueryParameters(MultiValueMap<String, String> parameters) {
    var status = parameters.getFirst("status");
    var type = parameters.getFirst("type");
    this.filter =
        new TransactionFilter(
            parameters.getFirst("accountId"),
            status == null ? null : TransactionStatus.valueOf(status),
            type == null ? null : TransactionType.valueOf(type));
    this.page = intOrDefault(parameters.getFirst("page"), DEFAULT_PAGE);
    this.limit = intOrDefault(parameters.getFirst("limit"), DEFAULT_LIMIT);
  }

  private static int intOrDefault(String value, int fallback) {
    return value == null ? fallback : Integer.parseInt(value);
  }

  TransactionFilter filter() {
    return filter;
  }

  int page() {
    return page;
  }

  int limit() {
    return limit;
  }
}
