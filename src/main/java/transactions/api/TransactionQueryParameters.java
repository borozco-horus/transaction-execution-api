package transactions.api;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.Set;
import org.springframework.util.MultiValueMap;
import transactions.application.TransactionFilter;
import transactions.domain.TransactionStatus;
import transactions.domain.TransactionType;

class TransactionQueryParameters {

  private static final String INVALID_QUERY_PARAMETER = "INVALID_QUERY_PARAMETER";
  // Spec D7: names are case-sensitive.
  private static final Set<String> KNOWN_NAMES =
      Set.of("accountId", "status", "type", "page", "limit");
  private static final int DEFAULT_PAGE = 1;
  private static final int DEFAULT_LIMIT = 20;
  private static final int MAX_LIMIT = 100;

  private final TransactionFilter filter;
  private final int page;
  private final int limit;

  TransactionQueryParameters(MultiValueMap<String, String> parameters) {
    for (var name : parameters.keySet()) {
      if (!KNOWN_NAMES.contains(name)) {
        throw new InvalidRequestException("UNKNOWN_QUERY_PARAMETER", name);
      }
    }
    this.filter =
        new TransactionFilter(
            accountId(single(parameters, "accountId")),
            enumValue(single(parameters, "status"), TransactionStatus.class, "status"),
            enumValue(single(parameters, "type"), TransactionType.class, "type"));
    this.page = number(single(parameters, "page"), DEFAULT_PAGE, Integer.MAX_VALUE, "page");
    this.limit = number(single(parameters, "limit"), DEFAULT_LIMIT, MAX_LIMIT, "limit");
  }

  // Spec D7: a parameter given more than once is invalid, even with equal values.
  private static String single(MultiValueMap<String, String> parameters, String name) {
    var values = parameters.get(name);
    if (values == null) {
      return null;
    }
    if (values.size() > 1) {
      throw new InvalidRequestException(INVALID_QUERY_PARAMETER, name);
    }
    return values.getFirst();
  }

  // Spec D7: same limits as the accountId of a request, counted in code points; PostgreSQL text
  // cannot store U+0000. The value is used as received, with no trimming.
  private static String accountId(String value) {
    if (value == null) {
      return null;
    }
    if (value.isBlank()
        || value.codePointCount(0, value.length()) > ExecuteTransactionRequest.MAX_ACCOUNT_ID_LENGTH
        || value.indexOf('\u0000') >= 0) {
      throw new InvalidRequestException(INVALID_QUERY_PARAMETER, "accountId");
    }
    return value;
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

  // Spec D7: ASCII digits only, so no sign, space, exponent or non-ASCII digit; BigInteger avoids
  // overflow on long digit strings.
  private static int number(String value, int fallback, int max, String field) {
    if (value == null) {
      return fallback;
    }
    if (value.isEmpty() || !value.chars().allMatch(c -> c >= '0' && c <= '9')) {
      throw new InvalidRequestException(INVALID_QUERY_PARAMETER, field);
    }
    var number = new BigInteger(value);
    if (number.signum() == 0 || number.compareTo(BigInteger.valueOf(max)) > 0) {
      throw new InvalidRequestException(INVALID_QUERY_PARAMETER, field);
    }
    return number.intValueExact();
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
