package transactions.infrastructure.provider;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatusCode;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import transactions.application.command.ProviderOutcome;

// Expected values follow spec D6.
class ProviderResponseParserTest {

  private static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
  private static final String EMOJI = "\uD83D\uDE00";

  @Test
  void aValidApprovedBodyIsApprovedWithTheBalanceAtScaleTwo() {
    var outcome =
        ProviderResponseParser.approved(
            json(
                """
                {"status": "APPROVED", "transactionId": "tx-1", "balance": 1500.5,
                 "executedAt": "2026-11-27T10:15:31.654321Z"}
                """));

    assertThat(outcome)
        .isEqualTo(
            new ProviderOutcome.Approved(
                "tx-1", new BigDecimal("1500.50"), Instant.parse("2026-11-27T10:15:31.654321Z")));
    assertThat(((ProviderOutcome.Approved) outcome).balance()).hasScaleOf(2);
  }

  @Test
  void aTransactionIdOfExactly128CodePointsIsAccepted() {
    var outcome = ProviderResponseParser.approved(approvedWithTransactionId(EMOJI.repeat(128)));

    assertThat(outcome).isInstanceOf(ProviderOutcome.Approved.class);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"status\": \"approved\", \"transactionId\": \"tx-1\", \"balance\": 1,"
            + " \"executedAt\": \"2026-11-27T10:15:31Z\"}",
        "{\"transactionId\": \"tx-1\", \"balance\": 1, \"executedAt\": \"2026-11-27T10:15:31Z\"}",
        "{\"status\": \"APPROVED\", \"balance\": 1, \"executedAt\": \"2026-11-27T10:15:31Z\"}",
        "{\"status\": \"APPROVED\", \"transactionId\": \" \", \"balance\": 1,"
            + " \"executedAt\": \"2026-11-27T10:15:31Z\"}",
        "{\"status\": \"APPROVED\", \"transactionId\": 7, \"balance\": 1,"
            + " \"executedAt\": \"2026-11-27T10:15:31Z\"}",
        "{\"status\": \"APPROVED\", \"transactionId\": \"tx\\u00001\", \"balance\": 1,"
            + " \"executedAt\": \"2026-11-27T10:15:31Z\"}",
        "{\"status\": \"APPROVED\", \"transactionId\": \"tx-1\", \"balance\": \"1.00\","
            + " \"executedAt\": \"2026-11-27T10:15:31Z\"}",
        "{\"status\": \"APPROVED\", \"transactionId\": \"tx-1\", \"balance\": 1.001,"
            + " \"executedAt\": \"2026-11-27T10:15:31Z\"}",
        "{\"status\": \"APPROVED\", \"transactionId\": \"tx-1\", \"balance\": 1E+20,"
            + " \"executedAt\": \"2026-11-27T10:15:31Z\"}",
        "{\"status\": \"APPROVED\", \"transactionId\": \"tx-1\", \"balance\": 1,"
            + " \"executedAt\": \"2026-11-27 10:15:31\"}",
        "{\"status\": \"APPROVED\", \"transactionId\": \"tx-1\", \"balance\": 1}"
      })
  void anInvalidApprovedBodyIsUnknownWithTheStatusAsCause(String body) {
    assertThat(ProviderResponseParser.approved(json(body)))
        .isEqualTo(new ProviderOutcome.Unknown("http-200"));
  }

  @Test
  void aTransactionIdOfMoreThan128CodePointsIsUnknown() {
    assertThat(ProviderResponseParser.approved(approvedWithTransactionId(EMOJI.repeat(129))))
        .isEqualTo(new ProviderOutcome.Unknown("http-200"));
  }

  @Test
  void aValidRejectedBodyKeepsTheCodeAndTheMessage() {
    var body = json("{\"status\": \"REJECTED\", \"code\": \"NO_FUNDS\", \"message\": \"Low\"}");

    assertThat(ProviderResponseParser.rejected(body, 422))
        .isEqualTo(new ProviderOutcome.Rejected("NO_FUNDS", "Low"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"status\": \"REJECTED\", \"code\": \"NO_FUNDS\"}",
        "{\"status\": \"REJECTED\", \"code\": \"NO_FUNDS\", \"message\": null}"
      })
  void anAbsentOrNullMessageIsNoMessage(String body) {
    assertThat(ProviderResponseParser.rejected(json(body), 422))
        .isEqualTo(new ProviderOutcome.Rejected("NO_FUNDS", null));
  }

  @Test
  void nulCharactersAreRemovedFromTheCodeAndTheMessage() {
    var body =
        json(
            "{\"status\": \"REJECTED\", \"code\": \"NO_\\u0000FUNDS\","
                + " \"message\": \"Lo\\u0000w\"}");

    assertThat(ProviderResponseParser.rejected(body, 422))
        .isEqualTo(new ProviderOutcome.Rejected("NO_FUNDS", "Low"));
  }

  @Test
  void theCodeAndTheMessageAreCutByCodePoints() {
    var body =
        json(
            "{\"status\": \"REJECTED\", \"code\": \""
                + EMOJI.repeat(65)
                + "\", \"message\": \""
                + EMOJI.repeat(513)
                + "\"}");

    assertThat(ProviderResponseParser.rejected(body, 503))
        .isEqualTo(new ProviderOutcome.Rejected(EMOJI.repeat(64), EMOJI.repeat(512)));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"status\": \"rejected\", \"code\": \"NO_FUNDS\"}",
        "{\"code\": \"NO_FUNDS\"}",
        "{\"status\": \"REJECTED\"}",
        "{\"status\": \"REJECTED\", \"code\": 7}",
        "{\"status\": \"REJECTED\", \"code\": \" \"}",
        "{\"status\": \"REJECTED\", \"code\": \"\\u0000\"}",
        "{\"status\": \"REJECTED\", \"code\": \"NO_FUNDS\", \"message\": 7}"
      })
  void anInvalidRejectedBodyIsUnknownWithTheStatusAsCause(String body) {
    assertThat(ProviderResponseParser.rejected(json(body), 429))
        .isEqualTo(new ProviderOutcome.Unknown("http-429"));
  }

  @Test
  void anUnknownHttpOutcomeNamesOnlyTheStatus() {
    assertThat(ProviderResponseParser.unknownHttp(503))
        .isEqualTo(new ProviderOutcome.Unknown("http-503"));
  }

  // Spec D14: a 5xx without a valid REJECTED body is the only response that fails the breaker.
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "500 | {\"status\": \"REJECTED\", \"code\": \"DOWN\"} | false",
        "500 | {\"status\": \"ERROR\"} | true",
        "503 | {} | true",
        "429 | {} | false",
        "422 | {\"status\": \"REJECTED\", \"code\": \"NO_FUNDS\"} | false",
        "201 | {\"status\": \"APPROVED\"} | false",
        "200 | {} | false"
      })
  void onlyA5xxWithoutAValidRejectionFailsTheBreaker(int status, String body, boolean failure) {
    var answer = ProviderResponseParser.classify(HttpStatusCode.valueOf(status), json(body));

    assertThat(answer.failure()).isEqualTo(failure);
  }

  @Test
  void aSuccessStatusOtherThan200IsUnknown() {
    var answer =
        ProviderResponseParser.classify(
            HttpStatusCode.valueOf(201), approvedWithTransactionId("tx-1"));

    assertThat(answer.outcome()).isEqualTo(new ProviderOutcome.Unknown("http-201"));
  }

  @Test
  void aBodyThatIsNotJsonIsUnknownAndFailsTheBreakerOnlyFor5xx() {
    assertThat(parse(502, "<html>"))
        .isEqualTo(new ProviderAnswer(new ProviderOutcome.Unknown("http-502"), true));
    assertThat(parse(200, "<html>"))
        .isEqualTo(new ProviderAnswer(new ProviderOutcome.Unknown("http-200"), false));
  }

  private static ProviderAnswer parse(int status, String body) {
    return ProviderResponseParser.parse(
        HttpStatusCode.valueOf(status),
        new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
  }

  private static JsonNode approvedWithTransactionId(String transactionId) {
    return json(
        "{\"status\": \"APPROVED\", \"transactionId\": \""
            + transactionId
            + "\", \"balance\": 1, \"executedAt\": \"2026-11-27T10:15:31Z\"}");
  }

  private static JsonNode json(String body) {
    return JSON.readTree(body);
  }
}
