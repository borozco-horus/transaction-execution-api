package transactions.api.error;

import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

/** Builds the body of every 400 answer from its code and, when there is one, its field. */
final class BadRequestProblems {

  private static final int MAX_FIELD_LENGTH = 64;

  // Spec D21: the fixed detail of a 400 by "code/field", or by "code" alone when the field is any
  // or absent. Sentences never include the received value, a parser message or a client name.
  private static final String GENERIC_DETAIL = "The request is not valid.";
  private static final String QUERY_STRING_DETAIL =
      "The query string must be valid percent-encoded UTF-8 and every parameter needs a name.";
  private static final Map<String, String> BAD_REQUEST_DETAILS =
      Map.ofEntries(
          Map.entry(
              "MALFORMED_REQUEST",
              "The request body must be one JSON object without duplicate keys."),
          Map.entry(
              "UNKNOWN_FIELD",
              "The field is not allowed. Allowed fields: accountId, type, amount, currency,"
                  + " description."),
          Map.entry("MISSING_FIELD/accountId", "accountId is required and must not be blank."),
          Map.entry("MISSING_FIELD/type", "type is required."),
          Map.entry("MISSING_FIELD/amount", "amount is required."),
          Map.entry("MISSING_FIELD/currency", "currency is required and must not be blank."),
          Map.entry(
              "INVALID_FIELD_VALUE/accountId",
              "accountId must be a string without the NUL character."),
          Map.entry("INVALID_FIELD_VALUE/type", "type must be CREDIT or DEBIT."),
          Map.entry("INVALID_FIELD_VALUE/amount", "amount must be a JSON number."),
          Map.entry(
              "INVALID_FIELD_VALUE/currency",
              "currency must be a string without the NUL character."),
          Map.entry(
              "INVALID_FIELD_VALUE/description",
              "description must be a string without the NUL character, or null."),
          Map.entry("FIELD_TOO_LONG/accountId", "accountId must have at most 64 characters."),
          Map.entry("FIELD_TOO_LONG/description", "description must have at most 255 characters."),
          Map.entry(
              "INVALID_IDEMPOTENCY_KEY",
              "Idempotency-Key must be sent once and have 1 to 64 printable ASCII characters"
                  + " without spaces."),
          Map.entry(
              "INVALID_TRANSACTION_ID",
              "The transaction id must be a UUID written as 8-4-4-4-12 hexadecimal digits."),
          Map.entry(
              "INVALID_QUERY_PARAMETER/accountId",
              "accountId must be given once, not blank, with at most 64 characters and without"
                  + " the NUL character."),
          Map.entry(
              "INVALID_QUERY_PARAMETER/status",
              "status must be given once and be one of PENDING, EXECUTED, REJECTED, UNKNOWN,"
                  + " FAILED."),
          Map.entry(
              "INVALID_QUERY_PARAMETER/type", "type must be given once and be CREDIT or DEBIT."),
          Map.entry(
              "INVALID_QUERY_PARAMETER/page",
              "page must be given once and be a whole number from 1 to 2147483647, and page"
                  + " times limit must not exceed 10000."),
          Map.entry(
              "INVALID_QUERY_PARAMETER/limit",
              "limit must be given once and be a whole number from 1 to 100."),
          Map.entry(
              "UNKNOWN_QUERY_PARAMETER",
              "The query parameter is not allowed. Allowed parameters: accountId, status, type,"
                  + " page, limit."));

  private BadRequestProblems() {}

  static ProblemDetail of(RequestError error, String field) {
    var detail =
        BAD_REQUEST_DETAILS.getOrDefault(
            error + "/" + field, BAD_REQUEST_DETAILS.getOrDefault(error.name(), GENERIC_DETAIL));
    return problem(error, field, detail);
  }

  // Spec D7 and AC 49: no single parameter is to blame, so there is no field.
  static ProblemDetail undecodableQueryString() {
    return problem(RequestError.MALFORMED_REQUEST, null, QUERY_STRING_DETAIL);
  }

  private static ProblemDetail problem(RequestError error, String field, String detail) {
    var problem =
        ProblemDetails.of(HttpStatus.BAD_REQUEST, "Invalid request", error.name(), detail);
    if (field != null) {
      problem.setProperty("field", truncate(field));
    }
    return problem;
  }

  // Spec D3: a field name comes from the client, so it is cut to 64 code points.
  private static String truncate(String field) {
    return field.codePointCount(0, field.length()) <= MAX_FIELD_LENGTH
        ? field
        : field.substring(0, field.offsetByCodePoints(0, MAX_FIELD_LENGTH));
  }
}
