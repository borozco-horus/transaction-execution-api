package transactions.api.request;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import transactions.api.error.InvalidRequestException;

class IdempotencyKeyHeaderTest {

  @Test
  void rejectsAKeyContainingDel() {
    assertThatThrownBy(() -> IdempotencyKeyHeader.parse(headerWith("a\u007F")))
        .isInstanceOfSatisfying(
            InvalidRequestException.class,
            e -> {
              assertThat(e.code()).isEqualTo("INVALID_IDEMPOTENCY_KEY");
              assertThat(e.field()).isNull();
            });
  }

  @Test
  void acceptsAKeyContainingTilde() {
    assertThat(IdempotencyKeyHeader.parse(headerWith("a~"))).isEqualTo("a~");
  }

  @Test
  void acceptsATildeOnlyKey() {
    assertThat(IdempotencyKeyHeader.parse(headerWith("~"))).isEqualTo("~");
  }

  private static HttpHeaders headerWith(String value) {
    var headers = new HttpHeaders();
    headers.add("Idempotency-Key", value);
    return headers;
  }
}
