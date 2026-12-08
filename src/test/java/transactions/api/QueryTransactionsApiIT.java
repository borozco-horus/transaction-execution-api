package transactions.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import transactions.TestcontainersConfiguration;
import transactions.application.command.TransactionCommandRepository;
import transactions.domain.AccountId;
import transactions.domain.Transaction;
import transactions.domain.TransactionOrder;
import transactions.domain.TransactionType;

// Spec D7, D16 and AC 30 to 33, 45 to 49 and 61 over HTTP.
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class QueryTransactionsApiIT {

  private final HttpClient http = HttpClient.newHttpClient();
  private final JsonMapper json = new JsonMapper();

  private final int port;
  private final TransactionCommandRepository repository;
  private final JdbcClient jdbc;

  @Autowired
  QueryTransactionsApiIT(
      @LocalServerPort int port, TransactionCommandRepository repository, JdbcClient jdbc) {
    this.port = port;
    this.repository = repository;
    this.jdbc = jdbc;
  }

  @AfterEach
  void deleteRows() {
    jdbc.sql("DELETE FROM transactions").update();
  }

  @Test
  void returnsTheFirstTwentyRowsNewestFirstWithIdAsTieBreak() throws Exception {
    var inserted = new ArrayList<Transaction>();
    // 25 rows over 5 distinct instants, so five rows share each createdAt.
    IntStream.range(0, 25)
        .forEach(i ->
            inserted.add(
                insert(
                    new UUID(0L, i + 1),
                    Instant.parse("2026-11-27T10:00:00Z").plusSeconds(i % 5))));
    var expectedIds =
        inserted.stream()
            .sorted(
                Comparator.comparing(Transaction::createdAt)
                    .thenComparing(Transaction::id)
                    .reversed())
            .limit(20)
            .map(row -> row.id().toString())
            .toList();

    var response = get("/transactions");

    assertThat(response.statusCode()).isEqualTo(200);
    JsonNode body = json.readTree(response.body());
    assertThat(ids(body.get("items"))).containsExactlyElementsOf(expectedIds);
    assertThat(body.get("page").intValue()).isEqualTo(1);
    assertThat(body.get("limit").intValue()).isEqualTo(20);
    assertThat(body.get("hasNext").booleanValue()).isTrue();
    assertThat(body.propertyNames()).containsExactlyInAnyOrder("items", "page", "limit", "hasNext");
  }

  @Test
  void itemsCarryEveryTransactionField() throws Exception {
    var executed =
        Transaction.pending(
                UUID.randomUUID(),
                new AccountId("account-1"),
                new TransactionOrder(TransactionType.DEBIT, new BigDecimal("250.50"), "MXN"),
                "Rent",
                Instant.parse("2026-11-27T10:15:30.123456Z"))
            .executed(
                "provider-tx-1", new BigDecimal("-0.01"), Instant.parse("2026-11-27T10:15:31Z"));
    repository.insert(executed);

    var response = get("/transactions");

    JsonNode item = json.readTree(response.body()).get("items").get(0);
    assertThat(item.get("id").stringValue()).isEqualTo(executed.id().toString());
    assertThat(item.get("accountId").stringValue()).isEqualTo("account-1");
    assertThat(item.get("type").stringValue()).isEqualTo("DEBIT");
    assertThat(item.get("amount").decimalValue()).isEqualByComparingTo(new BigDecimal("250.50"));
    assertThat(item.get("currency").stringValue()).isEqualTo("MXN");
    assertThat(item.get("description").stringValue()).isEqualTo("Rent");
    assertThat(item.get("status").stringValue()).isEqualTo("EXECUTED");
    assertThat(item.get("providerTransactionId").stringValue()).isEqualTo("provider-tx-1");
    assertThat(item.get("balanceAfter").decimalValue())
        .isEqualByComparingTo(new BigDecimal("-0.01"));
    assertThat(Instant.parse(item.get("createdAt").stringValue()))
        .isEqualTo(Instant.parse("2026-11-27T10:15:30.123456Z"));
    assertThat(Instant.parse(item.get("executedAt").stringValue()))
        .isEqualTo(Instant.parse("2026-11-27T10:15:31Z"));
    assertThat(item.get("rejectionCode").isNull()).isTrue();
    assertThat(item.get("rejectionMessage").isNull()).isTrue();
    assertThat(response.body()).contains("\"amount\":250.50", "\"balanceAfter\":-0.01");
  }

  @Test
  void anEmptyTableReturnsAnEmptyPage() throws Exception {
    var response = get("/transactions");

    assertThat(response.statusCode()).isEqualTo(200);
    JsonNode body = json.readTree(response.body());
    assertThat(body.get("items").isArray()).isTrue();
    assertThat(body.get("items")).isEmpty();
    assertThat(body.get("hasNext").booleanValue()).isFalse();
  }

  @Test
  void respondsWithJson() throws Exception {
    var response = get("/transactions");

    assertThat(response.headers().firstValue("Content-Type").orElseThrow())
        .startsWith("application/json");
  }

  @Test
  void filtersByAccountId() throws Exception {
    var rows = insertMixedRows();

    assertThat(idsOf("/transactions?accountId=account-A"))
        .containsExactly(id(rows, 5), id(rows, 2), id(rows, 1), id(rows, 0));
  }

  @Test
  void filtersByStatus() throws Exception {
    var rows = insertMixedRows();

    assertThat(idsOf("/transactions?status=PENDING"))
        .containsExactly(id(rows, 3), id(rows, 2), id(rows, 0));
  }

  @Test
  void filtersByType() throws Exception {
    var rows = insertMixedRows();

    assertThat(idsOf("/transactions?type=CREDIT"))
        .containsExactly(id(rows, 3), id(rows, 1), id(rows, 0));
  }

  @Test
  void combinedFiltersAllHaveToMatch() throws Exception {
    var rows = insertMixedRows();

    assertThat(idsOf("/transactions?accountId=account-A&status=PENDING&type=CREDIT"))
        .containsExactly(id(rows, 0));
  }

  @Test
  void decodesAndDoesNotTrimTheAccountId() throws Exception {
    var spaced = insertRow("acc 1/\u00fc", TransactionType.CREDIT, false, "2026-11-27T10:00:00Z");
    insertRow("acc 1/\u00fc ", TransactionType.CREDIT, false, "2026-11-27T11:00:00Z");
    insertRow("acc 1/u", TransactionType.CREDIT, false, "2026-11-27T12:00:00Z");

    assertThat(idsOf("/transactions?accountId=acc%201%2F%C3%BC"))
        .containsExactly(spaced.id().toString());
  }

  @Test
  void pagesThroughTheFilteredRows() throws Exception {
    var matching = new ArrayList<Transaction>();
    for (int i = 0; i < 21; i++) {
      matching.add(
          insertRow(
              "account-A",
              TransactionType.CREDIT,
              false,
              Instant.parse("2026-11-27T10:00:00Z").plusSeconds(i).toString()));
      insertRow(
          "account-B",
          TransactionType.CREDIT,
          false,
          Instant.parse("2026-11-27T10:00:00Z").plusSeconds(i).toString());
    }
    var newestFirst = matching.reversed().stream().map(row -> row.id().toString()).toList();
    var base = "/transactions?accountId=account-A&limit=20&page=";

    var first = json.readTree(get(base + "1").body());
    var second = json.readTree(get(base + "2").body());
    var third = get(base + "3");

    assertThat(ids(first.get("items"))).containsExactlyElementsOf(newestFirst.subList(0, 20));
    assertThat(first.get("hasNext").booleanValue()).isTrue();
    assertThat(first.get("page").intValue()).isEqualTo(1);
    assertThat(first.get("limit").intValue()).isEqualTo(20);
    assertThat(first.propertyNames())
        .containsExactlyInAnyOrder("items", "page", "limit", "hasNext");
    assertThat(ids(second.get("items"))).containsExactly(newestFirst.get(20));
    assertThat(second.get("hasNext").booleanValue()).isFalse();
    assertThat(second.get("page").intValue()).isEqualTo(2);
    assertThat(second.get("limit").intValue()).isEqualTo(20);
    assertThat(third.statusCode()).isEqualTo(200);
    var beyond = json.readTree(third.body());
    assertThat(beyond.get("items")).isEmpty();
    assertThat(beyond.get("hasNext").booleanValue()).isFalse();
    assertThat(beyond.get("page").intValue()).isEqualTo(3);
  }

  @Test
  void rejectsAPageBeyondTheTenThousandthRow() throws Exception {
    var response = get("/transactions?page=101&limit=100");

    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(response.headers().firstValue("Content-Type").orElseThrow())
        .startsWith("application/problem+json");
    JsonNode body = json.readTree(response.body());
    assertThat(body.get("code").stringValue()).isEqualTo("INVALID_QUERY_PARAMETER");
    assertThat(body.get("field").stringValue()).isEqualTo("page");
  }

  @Test
  void acceptsTheLimitBoundaries() throws Exception {
    var rows = new ArrayList<Transaction>();
    for (int i = 0; i < 21; i++) {
      rows.add(
          insertRow(
              "account-A",
              TransactionType.CREDIT,
              false,
              Instant.parse("2026-11-27T10:00:00Z").plusSeconds(i).toString()));
    }
    var newestFirst = rows.reversed().stream().map(row -> row.id().toString()).toList();

    var one = json.readTree(get("/transactions?limit=1").body());
    var hundred = json.readTree(get("/transactions?limit=100").body());

    assertThat(ids(one.get("items"))).containsExactly(newestFirst.get(0));
    assertThat(one.get("hasNext").booleanValue()).isTrue();
    assertThat(one.get("limit").intValue()).isEqualTo(1);
    assertThat(ids(hundred.get("items"))).containsExactlyElementsOf(newestFirst);
    assertThat(hundred.get("hasNext").booleanValue()).isFalse();
    assertThat(hundred.get("limit").intValue()).isEqualTo(100);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "status | executed | status must be given once and be one of PENDING, EXECUTED, REJECTED,"
            + " UNKNOWN, FAILED.",
        "type | credit | type must be given once and be CREDIT or DEBIT."
      })
  void rejectsAnInvalidEnumParameterWithoutEchoingIt(String name, String value, String detail)
      throws Exception {
    insertMixedRows();

    var response = get("/transactions?" + name + "=" + value);

    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(response.headers().firstValue("Content-Type").orElseThrow())
        .startsWith("application/problem+json");
    JsonNode body = json.readTree(response.body());
    assertThat(body.get("code").stringValue()).isEqualTo("INVALID_QUERY_PARAMETER");
    assertThat(body.get("field").stringValue()).isEqualTo(name);
    assertThat(body.get("detail").stringValue()).isEqualTo(detail);
    assertThat(response.body()).doesNotContain(value);
  }

  @ParameterizedTest
  @CsvSource({
    "page,0",
    "page,-1",
    "page,abc",
    "page,2147483648",
    "limit,0",
    "limit,101",
  })
  void rejectsAnInvalidPageOrLimitWithoutEchoingIt(String name, String value) throws Exception {
    var response = get("/transactions?" + name + "=" + value);

    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(response.headers().firstValue("Content-Type").orElseThrow())
        .startsWith("application/problem+json");
    JsonNode body = json.readTree(response.body());
    assertThat(body.get("code").stringValue()).isEqualTo("INVALID_QUERY_PARAMETER");
    assertThat(body.get("field").stringValue()).isEqualTo(name);
    // The fixed sentences of spec D21 contain numbers, so a short value such as "0" is a substring
    // of them; the exact sentence is what proves that nothing was echoed.
    assertThat(body.get("detail").stringValue())
        .isEqualTo(
            name.equals("page")
                ? "page must be given once and be a whole number from 1 to 2147483647, and page"
                    + " times limit must not exceed 10000."
                : "limit must be given once and be a whole number from 1 to 100.");
    assertThat(body.get("title").stringValue()).doesNotContain(value);
    assertThat(body.propertyNames())
        .containsExactlyInAnyOrder("detail", "status", "title", "code", "field");
  }

  @Test
  void aPageWithLeadingZerosIsThatPage() throws Exception {
    var response = get("/transactions?page=01");

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(json.readTree(response.body()).get("page").intValue()).isEqualTo(1);
  }

  @ParameterizedTest
  @CsvSource({"accountId,%20", "page,%2B1", "page,1e1", "limit,%201"})
  void rejectsAParameterValueThatBreaksTheValueRules(String name, String value) throws Exception {
    var response = get("/transactions?" + name + "=" + value);

    assertThat(response.statusCode()).isEqualTo(400);
    JsonNode body = json.readTree(response.body());
    assertThat(body.get("code").stringValue()).isEqualTo("INVALID_QUERY_PARAMETER");
    assertThat(body.get("field").stringValue()).isEqualTo(name);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"", "%00", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"})
  void rejectsAnInvalidAccountId(String value) throws Exception {
    var response = get("/transactions?accountId=" + value);

    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(response.headers().firstValue("Content-Type").orElseThrow())
        .startsWith("application/problem+json");
    JsonNode body = json.readTree(response.body());
    assertThat(body.get("code").stringValue()).isEqualTo("INVALID_QUERY_PARAMETER");
    assertThat(body.get("field").stringValue()).isEqualTo("accountId");
  }

  @Test
  void acceptsAnAccountIdOfSixtyFourCharacters() throws Exception {
    var accountId = "a".repeat(64);
    var row = insertRow(accountId, TransactionType.CREDIT, false, "2026-11-27T10:00:00Z");

    assertThat(idsOf("/transactions?accountId=" + accountId)).containsExactly(row.id().toString());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "status=EXECUTED&status=EXECUTED",
        "accountId=a&accountId=b",
        "page=1&page=2",
        "page=1&page="
      })
  void rejectsARepeatedParameter(String query) throws Exception {
    var response = get("/transactions?" + query);

    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(response.headers().firstValue("Content-Type").orElseThrow())
        .startsWith("application/problem+json");
    JsonNode body = json.readTree(response.body());
    assertThat(body.get("code").stringValue()).isEqualTo("INVALID_QUERY_PARAMETER");
    assertThat(body.get("field").stringValue()).isEqualTo(query.substring(0, query.indexOf('=')));
  }

  @ParameterizedTest
  @ValueSource(strings = {"accountid=x", "foo=", "foo"})
  void rejectsAnUnknownParameter(String query) throws Exception {
    var response = get("/transactions?" + query);

    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(response.headers().firstValue("Content-Type").orElseThrow())
        .startsWith("application/problem+json");
    JsonNode body = json.readTree(response.body());
    assertThat(body.get("code").stringValue()).isEqualTo("UNKNOWN_QUERY_PARAMETER");
    assertThat(body.get("field").stringValue()).isEqualTo(query.replaceFirst("=.*", ""));
  }

  @Test
  void truncatesAnUnknownParameterNameByCodePointsNotUtf16Units() throws Exception {
    var emoji = "\uD83D\uDCB8";
    var encoded = "%F0%9F%92%B8";
    var response = get("/transactions?" + encoded.repeat(70) + "=x");

    assertThat(response.statusCode()).isEqualTo(400);
    JsonNode body = json.readTree(response.body());
    assertThat(body.get("code").stringValue()).isEqualTo("UNKNOWN_QUERY_PARAMETER");
    assertThat(body.get("field").stringValue()).isEqualTo(emoji.repeat(64));
  }

  @Test
  void truncatesALongUnknownParameterNameToSixtyFourCodePoints() throws Exception {
    var response = get("/transactions?" + "a".repeat(100) + "=x");

    assertThat(response.statusCode()).isEqualTo(400);
    JsonNode body = json.readTree(response.body());
    assertThat(body.get("code").stringValue()).isEqualTo("UNKNOWN_QUERY_PARAMETER");
    assertThat(body.get("field").stringValue()).isEqualTo("a".repeat(64));
  }

  // Tomcat cannot decode these query strings; java.net.http would refuse to send them, so the
  // request line is written to a socket.
  @ParameterizedTest
  @ValueSource(strings = {"accountId=%ZZ", "accountId=%", "accountId=%C3", "=x"})
  void rejectsAQueryStringThatCannotBeDecoded(String query) throws Exception {
    var raw = rawGet("/transactions?" + query);

    assertThat(raw).startsWith("HTTP/1.1 400");
    assertThat(raw).containsIgnoringCase("Content-Type: application/problem+json");
    JsonNode body = json.readTree(raw.substring(raw.indexOf('{'), raw.lastIndexOf('}') + 1));
    assertThat(body.get("code").stringValue()).isEqualTo("MALFORMED_REQUEST");
    assertThat(body.get("detail").stringValue())
        .isEqualTo(
            "The query string must be valid percent-encoded UTF-8 and every parameter needs a name.");
    assertThat(body.has("field")).isFalse();
    assertThat(raw).doesNotContain("ZZ", "%C3");
    assertThat(get("/transactions").statusCode()).isEqualTo(200);
  }

  private String rawGet(String target) throws Exception {
    try (var socket = new Socket("localhost", port)) {
      socket
          .getOutputStream()
          .write(
              ("GET " + target + " HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n")
                  .getBytes(StandardCharsets.ISO_8859_1));
      return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  // Index 0 to 5 are created one hour apart, oldest first.
  private List<Transaction> insertMixedRows() {
    return List.of(
        insertRow("account-A", TransactionType.CREDIT, false, "2026-11-27T10:00:00Z"),
        insertRow("account-A", TransactionType.CREDIT, true, "2026-11-27T11:00:00Z"),
        insertRow("account-A", TransactionType.DEBIT, false, "2026-11-27T12:00:00Z"),
        insertRow("account-B", TransactionType.CREDIT, false, "2026-11-27T13:00:00Z"),
        insertRow("account-B", TransactionType.DEBIT, true, "2026-11-27T14:00:00Z"),
        insertRow("account-A", TransactionType.DEBIT, true, "2026-11-27T15:00:00Z"));
  }

  private Transaction insertRow(
      String accountId, TransactionType type, boolean unknown, String createdAt) {
    var pending =
        Transaction.pending(
            UUID.randomUUID(),
            new AccountId(accountId),
            new TransactionOrder(type, new BigDecimal("10.00"), "MXN"),
            null,
            Instant.parse(createdAt));
    var row = unknown ? pending.unknown() : pending;
    repository.insert(row);
    return row;
  }

  private static String id(List<Transaction> rows, int index) {
    return rows.get(index).id().toString();
  }

  private List<String> idsOf(String path) throws Exception {
    var response = get(path);
    assertThat(response.statusCode()).isEqualTo(200);
    return ids(json.readTree(response.body()).get("items"));
  }

  private Transaction insert(UUID id, Instant createdAt) {
    var row =
        Transaction.pending(
            id,
            new AccountId("account-1"),
            new TransactionOrder(TransactionType.CREDIT, new BigDecimal("10.00"), "MXN"),
            null,
            createdAt);
    repository.insert(row);
    return row;
  }

  private static List<String> ids(JsonNode items) {
    return StreamSupport.stream(items.spliterator(), false)
        .map(item -> item.get("id").stringValue())
        .toList();
  }

  private HttpResponse<String> get(String path) throws Exception {
    return http.send(
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build(),
        HttpResponse.BodyHandlers.ofString());
  }
}
