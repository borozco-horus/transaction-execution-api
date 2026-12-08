package transactions.api.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.FilterChain;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

// Spec D18 and AC 64. Which values are accepted is tested over HTTP in HealthApiIT.
class RequestIdFilterTest {

  private final RequestIdFilter filter = new RequestIdFilter();
  private final MockHttpServletRequest request = new MockHttpServletRequest();
  private final MockHttpServletResponse response = new MockHttpServletResponse();

  @AfterEach
  void clearMdc() {
    MDC.clear();
  }

  @Test
  void theIdIsInTheMdcAndTheHeaderDuringTheChainAndTheMdcIsEmptyAfterwards() throws Exception {
    request.addHeader("X-Request-Id", "client-id");
    var seen = new AtomicReference<String>();
    var headerSeen = new AtomicReference<String>();
    FilterChain chain =
        (req, res) -> {
          seen.set(MDC.get("requestId"));
          headerSeen.set(response.getHeader("X-Request-Id"));
        };

    filter.doFilter(request, response, chain);

    assertThat(seen).hasValue("client-id");
    assertThat(headerSeen).hasValue("client-id");
    assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
  }

  @Test
  void theMdcIsEmptyAfterwardsWhenTheChainFails() {
    FilterChain chain =
        (req, res) -> {
          throw new IllegalStateException("boom");
        };

    assertThatThrownBy(() -> filter.doFilter(request, response, chain))
        .isInstanceOf(IllegalStateException.class);

    assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
  }

  @Test
  void aRepeatedHeaderIsReplacedByAGeneratedUuid() throws Exception {
    request.addHeader("X-Request-Id", "first");
    request.addHeader("X-Request-Id", "second");

    filter.doFilter(request, response, (req, res) -> {});

    var id = response.getHeader("X-Request-Id");
    assertThat(UUID.fromString(id)).hasToString(id);
  }
}
