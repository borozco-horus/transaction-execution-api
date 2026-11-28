package transactions.api;

import java.util.Arrays;
import org.springframework.util.MultiValueMap;
import transactions.application.TransactionFilter;
import transactions.domain.TransactionStatus;
import transactions.domain.TransactionType;

class TransactionQueryParameters {

  private static final String INVALID_QUERY_PARAMETER = "INVALID_QUERY_PARAMETER";
  private static final int DEFAULT_PAGE = 1;
  private static final int DEFAULT_LIMIT = 20;

  private final TransactionFilter filter;
  private final int page;
  private final int limit;

  TransactionQueryParameters(MultiValueMap<String, String> parameters) {
    this.filter =
        new TransactionFilter(
            parameters.getFirst("accountId"),
            enumValue(parameters.getFirst("status"), TransactionStatus.class, "status"),
            enumValue(parameters.getFirst("type"), TransactionType.class, "type"));
    this.page = intOrDefault(parameters.getFirst("page"), DEFAULT_PAGE);
    this.limit = intOrDefault(parameters.getFirst("limit"), DEFAULT_LIMIT);
  }

  // Spec D7: names match exactly, with no case folding or trimming.
  private static <E extends Enum<E>> E enumValue(String value, Class<E> enumType, String field) {
    if (value == null) {
      return null;
    }
    return Arrays.stream(enumType.getEnumConstants())
        .filter(constant -> constant.name().equals(value))
        .findFirst()
        .orElseThrow(() -> new InvalidRequestException(INVALID_QUERY_PARAMETER, field));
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
