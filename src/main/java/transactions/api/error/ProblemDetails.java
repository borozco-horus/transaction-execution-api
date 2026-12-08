package transactions.api.error;

import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;

/** Every error body of this API has a title, a fixed detail and a machine-readable code. */
public final class ProblemDetails {

  private ProblemDetails() {}

  public static ProblemDetail of(HttpStatusCode status, String title, String code, String detail) {
    var problem = ProblemDetail.forStatusAndDetail(status, detail);
    problem.setTitle(title);
    problem.setProperty("code", code);
    return problem;
  }
}
