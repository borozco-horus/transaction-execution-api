package transactions.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

class TransactionCommandControllerTest {

  @Test
  void rejectsAKeyContainingDel() {
    assertThatThrownBy(() -> TransactionCommandController.idempotencyKey(headerWith("a\u007F")))
        .isInstanceOfSatisfying(
            InvalidRequestException.class,
            e -> {
              assertThat(e.code()).isEqualTo("INVALID_IDEMPOTENCY_KEY");
              assertThat(e.field()).isNull();
            });
  }

  @Test
  void acceptsAKeyContainingTilde() {
    assertThat(TransactionCommandController.idempotencyKey(headerWith("a~"))).isEqualTo("a~");
  }

  @Test
  void acceptsATildeOnlyKey() {
    assertThat(TransactionCommandController.idempotencyKey(headerWith("~"))).isEqualTo("~");
  }

  private static HttpHeaders headerWith(String value) {
    var headers = new HttpHeaders();
    headers.add("Idempotency-Key", value);
    return headers;
  }
}
