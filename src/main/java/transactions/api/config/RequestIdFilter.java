package transactions.api.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collections;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

// Spec D18. Highest precedence so that every log line and every response of the request, Actuator's
// included, carries the id.
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class RequestIdFilter extends OncePerRequestFilter {

  static final String HEADER = "X-Request-Id";
  static final String MDC_KEY = "requestId";
  private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    var requestId = requestIdOf(request);
    MDC.put(MDC_KEY, requestId);
    try {
      response.setHeader(HEADER, requestId);
      chain.doFilter(request, response);
    } finally {
      MDC.remove(MDC_KEY);
    }
  }

  // A rejected value is dropped without being logged: it comes from the client.
  private static String requestIdOf(HttpServletRequest request) {
    var values = Collections.list(request.getHeaders(HEADER));
    if (values.size() == 1 && SAFE_ID.matcher(values.getFirst()).matches()) {
      return values.getFirst();
    }
    return UUID.randomUUID().toString();
  }
}
