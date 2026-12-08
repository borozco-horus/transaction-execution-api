package transactions.api.request;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.Set;
import org.springframework.util.MultiValueMap;
import transactions.api.error.InvalidRequestException;
import transactions.application.query.ListTransactionsQuery;
import transactions.application.query.TransactionFilter;
import transactions.domain.AccountId;
import transactions.domain.TransactionStatus;
import transactions.domain.TransactionType;
import transactions.domain.TransactionViolationException;

public final class ListTransactionsParameters {

  private static final String INVALID_QUERY_PARAMETER = "INVALID_QUERY_PARAMETER";
  // Spec D7: names are case-sensitive.
  private static final Set<String> KNOWN_NAMES =
      Set.of("accountId", "status", "type", "page", "limit");
  private static final int DEFAULT_PAGE = 1;
  private static final int DEFAULT_LIMIT = 20;
  private static final int MAX_LIMIT = 100;
  // Spec D16: the deepest row an offset query can reach.
  private static final long MAX_REACHABLE_ROW = 10_000;

  private ListTransactionsParameters() {}

  public static ListTransactionsQuery parse(MultiValueMap<String, String> parameters) {
    for (var name : parameters.keySet()) {
      if (!KNOWN_NAMES.contains(name)) {
        throw new InvalidRequestException("UNKNOWN_QUERY_PARAMETER", name);
      }
    }
    var filter =
        new TransactionFilter(
            accountId(single(parameters, "accountId")),
            enumValue(single(parameters, "status"), TransactionStatus.class, "status"),
            enumValue(single(parameters, "type"), TransactionType.class, "type"));
    var page = number(single(parameters, "page"), DEFAULT_PAGE, Integer.MAX_VALUE, "page");
    var limit = number(single(parameters, "limit"), DEFAULT_LIMIT, MAX_LIMIT, "limit");
    if ((long) page * limit > MAX_REACHABLE_ROW) {
      throw new InvalidRequestException(INVALID_QUERY_PARAMETER, "page");
    }
    return new ListTransactionsQuery(filter, page, limit);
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

  // Spec D7: the filter follows the accountId rules of a request, whatever the violation.
  private static String accountId(String value) {
    if (value == null) {
      return null;
    }
    try {
      return new AccountId(value).value();
    } catch (TransactionViolationException e) {
      throw new InvalidRequestException(INVALID_QUERY_PARAMETER, "accountId");
    }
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
}
