package transactions.api.error;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import transactions.domain.TransactionViolation;

// Expected values follow spec D3 and D13.
class ViolationProblemsTest {

  @ParameterizedTest
  @EnumSource(TransactionViolation.class)
  void everyViolationHasAProblemWithACodeAndADetail(TransactionViolation violation) {
    var problem = ViolationProblems.of(violation);

    assertThat(problem.getProperties()).containsKey("code");
    assertThat(problem.getDetail()).isNotBlank();
  }

  @ParameterizedTest
  @CsvSource({
    "AMOUNT_TOO_LOW, 422",
    "DEBIT_LIMIT_EXCEEDED, 422",
    "UNSUPPORTED_CURRENCY, 422",
    "INVALID_AMOUNT_SCALE, 400",
    "AMOUNT_OUT_OF_RANGE, 400"
  })
  void aMoneyViolationIsItsOwnCodeWithoutAField(TransactionViolation violation, int status) {
    var problem = ViolationProblems.of(violation);

    assertThat(problem.getStatus()).isEqualTo(status);
    assertThat(problem.getTitle()).isEqualTo("Invalid transaction");
    assertThat(problem.getProperties()).containsEntry("code", violation.name());
    assertThat(problem.getProperties()).doesNotContainKey("field");
  }

  @ParameterizedTest
  @CsvSource({
    "BLANK_ACCOUNT_ID, MISSING_FIELD",
    "ACCOUNT_ID_TOO_LONG, FIELD_TOO_LONG",
    "INVALID_ACCOUNT_ID, INVALID_FIELD_VALUE"
  })
  void anAccountIdViolationIsARequestErrorOnTheAccountIdField(
      TransactionViolation violation, String code) {
    var problem = ViolationProblems.of(violation);

    assertThat(problem.getStatus()).isEqualTo(400);
    assertThat(problem.getTitle()).isEqualTo("Invalid request");
    assertThat(problem.getProperties())
        .containsEntry("code", code)
        .containsEntry("field", "accountId");
    assertThat(ViolationProblems.codeFor(violation)).isEqualTo(code);
  }
}
