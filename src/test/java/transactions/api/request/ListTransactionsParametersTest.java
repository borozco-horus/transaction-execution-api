package transactions.api.request;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import transactions.api.error.InvalidRequestException;
import transactions.application.query.TransactionFilter;
import transactions.domain.TransactionStatus;
import transactions.domain.TransactionType;

class ListTransactionsParametersTest {

  private static final String MONEY_BAG = "\uD83D\uDCB8";

  @ParameterizedTest
  @ValueSource(
      strings = {"executed", " EXECUTED", "EXECUTED ", "", "DONE", "EXECUTED\u0000", "ÉXECUTED"})
  void rejectsAStatusThatIsNotExactlyAnEnumName(String value) {
    assertInvalid("status", value);
  }

  @ParameterizedTest
  @ValueSource(strings = {"credit", " CREDIT", "CREDIT ", "", "TRANSFER", "DEBIT\u0000"})
  void rejectsATypeThatIsNotExactlyAnEnumName(String value) {
    assertInvalid("type", value);
  }

  @ParameterizedTest
  @EnumSource(TransactionStatus.class)
  void acceptsEveryStatusName(TransactionStatus status) {
    var parameters = ListTransactionsParameters.parse(parameters("status", status.name()));

    assertThat(parameters.filter().status()).isEqualTo(status);
  }

  @ParameterizedTest
  @EnumSource(TransactionType.class)
  void acceptsEveryTypeName(TransactionType type) {
    var parameters = ListTransactionsParameters.parse(parameters("type", type.name()));

    assertThat(parameters.filter().type()).isEqualTo(type);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "0",
        "-1",
        "abc",
        "2147483648",
        "99999999999999999999",
        "",
        "+1",
        " 1",
        "1 ",
        "1.0",
        "1e1",
        "\u0661",
        "0x1"
      })
  void rejectsAPageThatIsNotADigitStringFromOneToIntMax(String value) {
    assertInvalid("page", value);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "0",
        "101",
        "-1",
        "",
        "+1",
        " 1",
        "1 ",
        "1.0",
        "1e1",
        "\u0661",
        "99999999999999999999"
      })
  void rejectsALimitThatIsNotADigitStringFromOneToOneHundred(String value) {
    assertInvalid("limit", value);
  }

  @ParameterizedTest
  @CsvSource({"1,1", "01,1", "007,7"})
  void acceptsAPage(String value, int expected) {
    assertThat(ListTransactionsParameters.parse(parameters("page", value)).page())
        .isEqualTo(expected);
  }

  @ParameterizedTest
  @CsvSource({"1,1", "100,100", "0100,100"})
  void acceptsALimit(String value, int expected) {
    assertThat(ListTransactionsParameters.parse(parameters("limit", value)).limit())
        .isEqualTo(expected);
  }

  @ParameterizedTest
  @CsvSource({"101,100", "501,", "2147483647,100"})
  void rejectsAPageBeyondTheTenThousandthRow(String page, String limit) {
    assertInvalid("page", pageAndLimit(page, limit));
  }

  @ParameterizedTest
  @CsvSource({"100,100", "500,"})
  void acceptsAPageThatEndsAtTheTenThousandthRow(String page, String limit) {
    var parameters = ListTransactionsParameters.parse(pageAndLimit(page, limit));

    assertThat(parameters.page()).isEqualTo(Integer.parseInt(page));
  }

  @Test
  void anAbsentPageAndLimitUseTheDefaults() {
    var parameters = ListTransactionsParameters.parse(new LinkedMultiValueMap<>());

    assertThat(parameters.page()).isEqualTo(1);
    assertThat(parameters.limit()).isEqualTo(20);
  }

  @ParameterizedTest
  @MethodSource("invalidAccountIds")
  void rejectsAnInvalidAccountId(String value) {
    assertInvalid("accountId", value);
  }

  static Stream<String> invalidAccountIds() {
    return Stream.of("", " ", "\t", "a".repeat(65), MONEY_BAG.repeat(65), "acc\u0000", "\u0000");
  }

  @ParameterizedTest
  @MethodSource("validAccountIds")
  void passesAValidAccountIdThroughUnchanged(String value) {
    var parameters = ListTransactionsParameters.parse(parameters("accountId", value));

    assertThat(parameters.filter().accountId()).isEqualTo(value);
  }

  static Stream<String> validAccountIds() {
    return Stream.of("a".repeat(64), MONEY_BAG.repeat(64), " acc ");
  }

  @Test
  void anAbsentAccountIdMeansNoFilter() {
    var parameters = ListTransactionsParameters.parse(new LinkedMultiValueMap<>());

    assertThat(parameters.filter().accountId()).isNull();
  }

  @ParameterizedTest
  @CsvSource({
    "accountId,a,a",
    "accountId,a,b",
    "status,EXECUTED,EXECUTED",
    "status,EXECUTED,PENDING",
    "type,CREDIT,CREDIT",
    "type,CREDIT,DEBIT",
    "page,1,1",
    "page,1,2",
    "limit,1,1",
    "limit,1,2",
  })
  void rejectsAParameterGivenTwice(String name, String first, String second) {
    var parameters = new LinkedMultiValueMap<String, String>();
    parameters.add(name, first);
    parameters.add(name, second);

    assertInvalid(name, parameters);
  }

  @Test
  void rejectsAParameterRepeatedWithAnEmptySecondValue() {
    var parameters = new LinkedMultiValueMap<String, String>();
    parameters.add("page", "1");
    parameters.add("page", "");

    assertInvalid("page", parameters);
  }

  @ParameterizedTest
  @ValueSource(strings = {"accountid", "AccountId", "Status", "TYPE", "foo", "page ", "offset"})
  void rejectsAnUnknownParameterEvenWithValidOnes(String name) {
    var parameters = new LinkedMultiValueMap<String, String>();
    parameters.add("status", "EXECUTED");
    parameters.add(name, "x");
    parameters.add("limit", "5");

    assertThatThrownBy(() -> ListTransactionsParameters.parse(parameters))
        .isInstanceOfSatisfying(
            InvalidRequestException.class,
            e -> {
              assertThat(e.code()).isEqualTo("UNKNOWN_QUERY_PARAMETER");
              assertThat(e.field()).isEqualTo(name);
            });
  }

  @Test
  void acceptsAllFiveKnownParametersTogether() {
    var parameters = new LinkedMultiValueMap<String, String>();
    parameters.add("accountId", "account-1");
    parameters.add("status", "EXECUTED");
    parameters.add("type", "DEBIT");
    parameters.add("page", "2");
    parameters.add("limit", "5");

    var query = ListTransactionsParameters.parse(parameters);

    assertThat(query.filter())
        .isEqualTo(
            new TransactionFilter("account-1", TransactionStatus.EXECUTED, TransactionType.DEBIT));
    assertThat(query.page()).isEqualTo(2);
    assertThat(query.limit()).isEqualTo(5);
  }

  @Test
  void anAbsentStatusAndTypeMeanNoFilter() {
    var parameters = ListTransactionsParameters.parse(new LinkedMultiValueMap<>());

    assertThat(parameters.filter().status()).isNull();
    assertThat(parameters.filter().type()).isNull();
  }

  private static void assertInvalid(String name, String value) {
    assertInvalid(name, parameters(name, value));
  }

  private static void assertInvalid(String name, MultiValueMap<String, String> parameters) {
    assertThatThrownBy(() -> ListTransactionsParameters.parse(parameters))
        .isInstanceOfSatisfying(
            InvalidRequestException.class,
            e -> {
              assertThat(e.code()).isEqualTo("INVALID_QUERY_PARAMETER");
              assertThat(e.field()).isEqualTo(name);
            });
  }

  private static MultiValueMap<String, String> pageAndLimit(String page, String limit) {
    var parameters = parameters("page", page);
    if (limit != null) {
      parameters.add("limit", limit);
    }
    return parameters;
  }

  private static MultiValueMap<String, String> parameters(String name, String value) {
    var parameters = new LinkedMultiValueMap<String, String>();
    parameters.add(name, value);
    return parameters;
  }
}
