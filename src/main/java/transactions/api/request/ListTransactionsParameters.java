package transactions.api.request;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.util.MultiValueMap;
import transactions.api.error.InvalidRequestException;
import transactions.api.error.RequestError;
import transactions.application.query.ListTransactionsQuery;
import transactions.application.query.TransactionFilter;
import transactions.domain.AccountId;
import transactions.domain.TransactionStatus;
import transactions.domain.TransactionType;
import transactions.domain.TransactionViolationException;

public final class ListTransactionsParameters {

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
        throw InvalidRequestException.of(RequestError.UNKNOWN_QUERY_PARAMETER, name);
      }
    }
    var filter =
        new TransactionFilter(
            single(parameters, "accountId").map(ListTransactionsParameters::accountId).orElse(null),
            single(parameters, "status")
                .map(value -> enumValue(value, TransactionStatus.class, "status"))
                .orElse(null),
            single(parameters, "type")
                .map(value -> enumValue(value, TransactionType.class, "type"))
                .orElse(null));
    int page =
        single(parameters, "page")
            .map(value -> number(value, Integer.MAX_VALUE, "page"))
            .orElse(DEFAULT_PAGE);
    int limit =
        single(parameters, "limit")
            .map(value -> number(value, MAX_LIMIT, "limit"))
            .orElse(DEFAULT_LIMIT);
    if ((long) page * limit > MAX_REACHABLE_ROW) {
      throw InvalidRequestException.of(RequestError.INVALID_QUERY_PARAMETER, "page");
    }
    return new ListTransactionsQuery(filter, page, limit);
  }

  // Spec D7: a parameter given more than once is invalid, even with equal values.
  private static Optional<String> single(MultiValueMap<String, String> parameters, String name) {
    var values = parameters.getOrDefault(name, List.of());
    if (values.size() > 1) {
      throw InvalidRequestException.of(RequestError.INVALID_QUERY_PARAMETER, name);
    }
    return values.stream().findFirst();
  }

  // Spec D7: the filter follows the accountId rules of a request, whatever the violation.
  private static String accountId(String value) {
    try {
      return new AccountId(value).value();
    } catch (TransactionViolationException e) {
      throw InvalidRequestException.of(RequestError.INVALID_QUERY_PARAMETER, "accountId");
    }
  }

  // Spec D7: names match exactly, with no case folding or trimming.
  private static <E extends Enum<E>> E enumValue(String value, Class<E> enumType, String field) {
    return Arrays.stream(enumType.getEnumConstants())
        .filter(constant -> constant.name().equals(value))
        .findFirst()
        .orElseThrow(() -> InvalidRequestException.of(RequestError.INVALID_QUERY_PARAMETER, field));
  }

  // Spec D7: ASCII digits only, so no sign, space, exponent or non-ASCII digit; BigInteger avoids
  // overflow on long digit strings.
  private static int number(String value, int max, String field) {
    if (value.isEmpty() || !value.chars().allMatch(c -> c >= '0' && c <= '9')) {
      throw InvalidRequestException.of(RequestError.INVALID_QUERY_PARAMETER, field);
    }
    var number = new BigInteger(value);
    if (number.signum() == 0 || number.compareTo(BigInteger.valueOf(max)) > 0) {
      throw InvalidRequestException.of(RequestError.INVALID_QUERY_PARAMETER, field);
    }
    return number.intValueExact();
  }
}
