package transactions.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import transactions.domain.TransactionStatus;
import transactions.domain.TransactionType;

class TransactionQueryParametersTest {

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
    var parameters = new TransactionQueryParameters(parameters("status", status.name()));

    assertThat(parameters.filter().status()).isEqualTo(status);
  }

  @ParameterizedTest
  @EnumSource(TransactionType.class)
  void acceptsEveryTypeName(TransactionType type) {
    var parameters = new TransactionQueryParameters(parameters("type", type.name()));

    assertThat(parameters.filter().type()).isEqualTo(type);
  }

  @Test
  void anAbsentStatusAndTypeMeanNoFilter() {
    var parameters = new TransactionQueryParameters(new LinkedMultiValueMap<>());

    assertThat(parameters.filter().status()).isNull();
    assertThat(parameters.filter().type()).isNull();
  }

  private static void assertInvalid(String name, String value) {
    assertThatThrownBy(() -> new TransactionQueryParameters(parameters(name, value)))
        .isInstanceOfSatisfying(
            InvalidRequestException.class,
            e -> {
              assertThat(e.code()).isEqualTo("INVALID_QUERY_PARAMETER");
              assertThat(e.field()).isEqualTo(name);
            });
  }

  private static MultiValueMap<String, String> parameters(String name, String value) {
    var parameters = new LinkedMultiValueMap<String, String>();
    parameters.add(name, value);
    return parameters;
  }
}
