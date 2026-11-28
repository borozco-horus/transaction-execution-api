package transactions.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import transactions.TestcontainersConfiguration;
import transactions.application.TransactionRepository;
import transactions.domain.Transaction;
import transactions.domain.TransactionOrder;
import transactions.domain.TransactionType;

// Spec D7 and AC 30 over HTTP.
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class QueryTransactionsApiIT {

  private final HttpClient http = HttpClient.newHttpClient();
  private final JsonMapper json = new JsonMapper();

  @LocalServerPort private int port;
  @Autowired private TransactionRepository repository;
  @Autowired private JdbcClient jdbc;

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
                "account-1",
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

  private Transaction insert(UUID id, Instant createdAt) {
    var row =
        Transaction.pending(
            id,
            "account-1",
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
