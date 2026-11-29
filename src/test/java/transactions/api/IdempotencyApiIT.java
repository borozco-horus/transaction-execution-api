package transactions.api;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;
import transactions.TestcontainersConfiguration;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class IdempotencyApiIT {

  private static final String EXECUTE_PATH = "/provider/v1/execute";
  private static final String KEY = "key-1";
  private static final WireMockServer PROVIDER = new WireMockServer(options().dynamicPort());

  static {
    PROVIDER.start();
  }

  @DynamicPropertySource
  static void providerUrl(DynamicPropertyRegistry registry) {
    registry.add("transactions.provider.base-url", PROVIDER::baseUrl);
  }

  @AfterAll
  static void stopProvider() {
    PROVIDER.stop();
  }

  private final HttpClient http = HttpClient.newHttpClient();
  private final JsonMapper json = new JsonMapper();

  private final int port;
  private final JdbcClient jdbc;

  @Autowired
  IdempotencyApiIT(@LocalServerPort int port, JdbcClient jdbc) {
    this.port = port;
    this.jdbc = jdbc;
  }

  @AfterEach
  void reset() {
    PROVIDER.resetAll();
    jdbc.sql("DELETE FROM transactions").update();
  }

  @Test
  void aRepeatOfAnExecutedTransactionReturnsTheSameResponseWithoutCallingTheProvider()
      throws Exception {
    stubProvider(
        200,
        """
        {"transactionId": "provider-tx-1", "status": "APPROVED",
         "balance": 2500.00, "executedAt": "2026-11-27T10:15:31.654321Z"}
        """);

    var first = postTransaction(KEY, credit("1500.00", "\"Payroll\""));
    var repeat = postTransaction(KEY, credit("1500.00", "\"Payroll\""));

    assertThat(first.statusCode()).isEqualTo(201);
    assertThat(repeat.statusCode()).isEqualTo(201);
    assertThat(json.readTree(repeat.body())).isEqualTo(json.readTree(first.body()));
    assertThat(json.readTree(first.body()).get("status").stringValue()).isEqualTo("EXECUTED");
    assertOneProviderCallAndOneRow();
  }

  @Test
  void aRepeatOfARejectedTransactionReturnsTheSameResponse() throws Exception {
    stubProvider(
        422,
        """
        {"status": "REJECTED", "code": "INSUFFICIENT_FUNDS", "message": "Balance too low"}
        """);

    var first = postTransaction(KEY, credit("1500.00", "\"Payroll\""));
    var repeat = postTransaction(KEY, credit("1500.00", "\"Payroll\""));

    assertThat(first.statusCode()).isEqualTo(201);
    assertThat(repeat.statusCode()).isEqualTo(201);
    assertThat(json.readTree(repeat.body())).isEqualTo(json.readTree(first.body()));
    assertThat(json.readTree(first.body()).get("status").stringValue()).isEqualTo("REJECTED");
    assertOneProviderCallAndOneRow();
  }

  @Test
  void aRepeatOfAnUnknownTransactionReturnsTheSameResponse() throws Exception {
    stubProvider(500, "");

    var first = postTransaction(KEY, credit("1500.00", "\"Payroll\""));
    var repeat = postTransaction(KEY, credit("1500.00", "\"Payroll\""));

    assertThat(first.statusCode()).isEqualTo(202);
    assertThat(repeat.statusCode()).isEqualTo(202);
    assertThat(json.readTree(repeat.body())).isEqualTo(json.readTree(first.body()));
    assertThat(json.readTree(first.body()).get("status").stringValue()).isEqualTo("UNKNOWN");
    assertOneProviderCallAndOneRow();
  }

  @Test
  void numericallyEqualAmountsAreTheSameContent() throws Exception {
    stubApproved();

    var first = postTransaction(KEY, credit("1500", "\"Payroll\""));
    var repeat = postTransaction(KEY, credit("1500.00", "\"Payroll\""));

    assertThat(idOf(repeat)).isEqualTo(idOf(first));
    assertOneProviderCallAndOneRow();
  }

  @Test
  void amountsThatDifferOnlyInTrailingZerosAreTheSameContent() throws Exception {
    stubApproved();

    var first = postTransaction(KEY, credit("1500.0", "\"Payroll\""));
    var repeat = postTransaction(KEY, credit("1500.00", "\"Payroll\""));

    assertThat(first.statusCode()).isEqualTo(201);
    assertThat(repeat.statusCode()).isEqualTo(201);
    assertThat(idOf(repeat)).isEqualTo(idOf(first));
    assertThat(json.readTree(repeat.body())).isEqualTo(json.readTree(first.body()));
    assertOneProviderCallAndOneRow();
  }

  @Test
  void anAbsentDescriptionAndANullOneAreTheSameContent() throws Exception {
    stubApproved();

    var first = postTransaction(KEY, creditWithoutDescription());
    var repeat = postTransaction(KEY, credit("1500.00", "null"));

    assertThat(idOf(repeat)).isEqualTo(idOf(first));
    assertOneProviderCallAndOneRow();
  }

  @Test
  void withoutAKeyTwoIdenticalRequestsAreTwoTransactions() throws Exception {
    stubApproved();

    var first = postTransaction(null, credit("1500.00", "\"Payroll\""));
    var second = postTransaction(null, credit("1500.00", "\"Payroll\""));

    assertThat(idOf(second)).isNotEqualTo(idOf(first));
    PROVIDER.verify(2, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
    assertThat(rowCount()).isEqualTo(2);
  }

  @Test
  void theSameKeyWithDifferentContentReturns409WithoutRevealingTheStoredTransaction()
      throws Exception {
    stubApproved();
    var first = postTransaction("secret-key-1", credit("1500.00", "\"Payroll\""));
    var originalId = idOf(first);

    var response = postTransaction("secret-key-1", credit("1500.01", "\"Payroll\""));

    assertThat(response.statusCode()).isEqualTo(409);
    assertThat(response.headers().firstValue("Content-Type"))
        .hasValueSatisfying(type -> assertThat(type).startsWith("application/problem+json"));
    var body = json.readTree(response.body());
    assertThat(body.get("status").intValue()).isEqualTo(409);
    assertThat(body.get("code").stringValue()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
    assertThat(body.has("transactionId")).isFalse();
    assertThat(body.has("id")).isFalse();
    assertThat(response.body())
        .doesNotContain(originalId, "secret-key-1", "account-1", "Payroll", "provider-tx-1");
    assertOneProviderCallAndOneRow();
    var stored =
        jdbc.sql("SELECT status, amount FROM transactions")
            .query((rs, n) -> rs.getString("status") + " " + rs.getBigDecimal("amount"))
            .single();
    assertThat(stored).isEqualTo("EXECUTED 1500.00");
  }

  @Test
  void anEmptyDescriptionThenAnExplicitNullWithTheSameKeyReturns409() throws Exception {
    stubApproved();
    var first = postTransaction(KEY, credit("1500.00", "\"\""));

    var response = postTransaction(KEY, credit("1500.00", "null"));

    assertThat(first.statusCode()).isEqualTo(201);
    assertThat(response.statusCode()).isEqualTo(409);
    assertThat(json.readTree(response.body()).get("code").stringValue())
        .isEqualTo("IDEMPOTENCY_KEY_REUSED");
    assertOneProviderCallAndOneRow();
  }

  @ParameterizedTest(name = "blank key #{index}")
  @ValueSource(strings = {"", " ", "   ", "\t"})
  void aBlankKeyIsRejected(String key) throws Exception {
    assertInvalidKey(send(credit("1500.00", "\"Payroll\""), key));
  }

  @ParameterizedTest(name = "key with whitespace #{index}")
  @ValueSource(strings = {"a b", "a\tb"})
  void aKeyWithAnInnerSpaceOrTabIsRejected(String key) throws Exception {
    var response = send(credit("1500.00", "\"Payroll\""), key);

    assertInvalidKey(response);
    assertThat(response.body()).doesNotContain(key);
  }

  // java.net.http replaces non-ASCII header characters with '?', so these bytes go over a socket.
  @ParameterizedTest(name = "{0} bytes of {1}")
  @CsvSource({"ISO-8859-1, key-é", "UTF-8, key-é", "UTF-8, é"})
  void aKeyWithNonAsciiBytesIsRejected(String charset, String key) throws Exception {
    var body = credit("1500.00", "\"Payroll\"");
    var head =
        ("POST /transactions HTTP/1.1\r\nHost: localhost\r\nContent-Type: application/json\r\n"
                + "Connection: close\r\nContent-Length: %d\r\nIdempotency-Key: ")
            .formatted(body.getBytes(StandardCharsets.UTF_8).length);
    String response;
    try (var socket = new Socket()) {
      socket.connect(new InetSocketAddress("localhost", port), 5000);
      socket.setSoTimeout(5000);
      var out = socket.getOutputStream();
      out.write(head.getBytes(StandardCharsets.US_ASCII));
      out.write(key.getBytes(Charset.forName(charset)));
      out.write("\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
      out.write(body.getBytes(StandardCharsets.UTF_8));
      out.flush();
      response = new String(socket.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
    }

    assertThat(response).startsWith("HTTP/1.1 400");
    var problem =
        json.readTree(response.substring(response.indexOf('{'), response.lastIndexOf('}') + 1));
    assertThat(problem.get("code").stringValue()).isEqualTo("INVALID_IDEMPOTENCY_KEY");
    assertThat(problem.has("field")).isFalse();
    assertThat(rowCount()).isZero();
    PROVIDER.verify(0, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
  }

  @ParameterizedTest(name = "accepted key #{index}")
  @ValueSource(strings = {"!~", "~", "!"})
  void keysMadeOfTheBoundaryCharactersAreAccepted(String key) throws Exception {
    stubApproved();

    var response = send(credit("1500.00", "\"Payroll\""), key);

    assertThat(response.statusCode()).isEqualTo(201);
    assertThat(jdbc.sql("SELECT idempotency_key FROM transactions").query(String.class).single())
        .isEqualTo(key);
  }

  @Test
  void aKeyOf64DifferentPrintableCharactersIsStoredExactly() throws Exception {
    stubApproved();
    var key =
        IntStream.range(0x21, 0x21 + 64)
            .mapToObj(c -> String.valueOf((char) c))
            .collect(Collectors.joining());

    var response = send(credit("1500.00", "\"Payroll\""), key);

    assertThat(response.statusCode()).isEqualTo(201);
    assertThat(jdbc.sql("SELECT idempotency_key FROM transactions").query(String.class).single())
        .isEqualTo(key);
  }

  @Test
  void aKeyOf65CharactersIsRejected() throws Exception {
    var key = "k".repeat(65);

    var response = send(credit("1500.00", "\"Payroll\""), key);

    assertInvalidKey(response);
    assertThat(response.body()).doesNotContain(key);
  }

  @Test
  void aKeyOf64CharactersIsAcceptedAndStored() throws Exception {
    stubApproved();
    var key = "k".repeat(64);

    var response = send(credit("1500.00", "\"Payroll\""), key);

    assertThat(response.statusCode()).isEqualTo(201);
    assertThat(jdbc.sql("SELECT idempotency_key FROM transactions").query(String.class).single())
        .isEqualTo(key);
  }

  @Test
  void twoKeyFieldsAreRejected() throws Exception {
    var response = send(credit("1500.00", "\"Payroll\""), "key-1", "key-2");

    assertInvalidKey(response);
  }

  @Test
  void aKeyWithCommasIsASingleKey() throws Exception {
    stubApproved();

    var first = send(credit("1500.00", "\"Payroll\""), "a,b");
    var repeat = send(credit("1500.00", "\"Payroll\""), "a,b");

    assertThat(first.statusCode()).isEqualTo(201);
    assertThat(idOf(repeat)).isEqualTo(idOf(first));
    assertOneProviderCallAndOneRow();
    assertThat(jdbc.sql("SELECT idempotency_key FROM transactions").query(String.class).single())
        .isEqualTo("a,b");
  }

  @Test
  void aBodyErrorIsReportedBeforeAnInvalidKey() throws Exception {
    var response =
        send(
            """
            {"type": "CREDIT", "amount": 1500.00, "currency": "MXN"}
            """,
            "");

    assertThat(response.statusCode()).isEqualTo(400);
    var body = json.readTree(response.body());
    assertThat(body.get("code").stringValue()).isEqualTo("MISSING_FIELD");
    assertThat(body.get("field").stringValue()).isEqualTo("accountId");
  }

  @Test
  void anInvalidKeyIsReportedBeforeABusinessRuleViolation() throws Exception {
    assertInvalidKey(send(credit("1.00", "\"Payroll\""), ""));
  }

  @Test
  void aRequestRejectedForItsBodyLeavesTheKeyFree() throws Exception {
    stubApproved();

    var unprocessable = send(credit("1.00", "\"Payroll\""), KEY);
    var unknownField =
        send(
            """
            {"accountId": "account-1", "type": "CREDIT", "amount": 1500.00,
             "currency": "MXN", "extra": 1}
            """,
            KEY);

    assertThat(unprocessable.statusCode()).isEqualTo(422);
    assertThat(unknownField.statusCode()).isEqualTo(400);
    assertThat(rowCount()).isZero();
    PROVIDER.verify(0, postRequestedFor(urlEqualTo(EXECUTE_PATH)));

    var valid = send(credit("1500.00", "\"Payroll\""), KEY);

    assertThat(valid.statusCode()).isEqualTo(201);
    assertOneProviderCallAndOneRow();
  }

  // Spec AC 23. The provider delay keeps the winner inside its call while the others arrive, so
  // they read either the PENDING row or, once the winner is done, the final one.
  @Test
  void tenSimultaneousRequestsWithTheSameKeyCreateOneTransaction() throws Exception {
    PROVIDER.stubFor(
        post(EXECUTE_PATH)
            .willReturn(
                aResponse()
                    .withStatus(200)
                    .withFixedDelay(400)
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"transactionId": "provider-tx-1", "status": "APPROVED",
                         "balance": 2500.00, "executedAt": "2026-11-27T10:15:31.654321Z"}
                        """)));
    var clients = 10;
    var barrier = new CyclicBarrier(clients);
    var executor = Executors.newFixedThreadPool(clients);
    List<HttpResponse<String>> responses;
    try (var http1 = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
      List<Callable<HttpResponse<String>>> calls = new ArrayList<>();
      for (var i = 0; i < clients; i++) {
        calls.add(() -> {
          var request =
              HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/transactions"))
                  .header("Content-Type", "application/json")
                  .header("Idempotency-Key", KEY)
                  .POST(HttpRequest.BodyPublishers.ofString(credit("1500.00", "\"Payroll\"")))
                  .build();
          barrier.await(10, TimeUnit.SECONDS);
          return http1.send(request, HttpResponse.BodyHandlers.ofString());
        });
      }
      responses = new ArrayList<>();
      for (var future : executor.invokeAll(calls, 30, TimeUnit.SECONDS)) {
        responses.add(future.get());
      }
    } finally {
      executor.shutdownNow();
    }

    assertThat(responses).hasSize(clients);
    assertThat(responses).extracting(HttpResponse::statusCode).containsOnly(201, 202);
    assertThat(responses).extracting(HttpResponse::statusCode).contains(201);
    for (var response : responses) {
      var expected = response.statusCode() == 201 ? "EXECUTED" : "PENDING";
      assertThat(json.readTree(response.body()).get("status").stringValue()).isEqualTo(expected);
    }
    assertThat(responses.stream().map(this::idOf).distinct()).hasSize(1);
    assertOneProviderCallAndOneRow();
    assertThat(jdbc.sql("SELECT idempotency_key FROM transactions").query(String.class).single())
        .isEqualTo(KEY);
  }

  // Spec AC 70. The row and its hash come from a real request; only the FAILED status is forced
  // with SQL, because this class has no unreachable provider.
  @Test
  void tenSimultaneousRepeatsOfAFailedTransactionReattemptItOnce() throws Exception {
    stubProvider(500, "{}");
    var original = postTransaction(KEY, credit("1500.00", "\"Payroll\""));
    assertThat(original.statusCode()).isEqualTo(202);
    assertThat(jdbc.sql("UPDATE transactions SET status = 'FAILED'").update()).isEqualTo(1);
    PROVIDER.resetAll();
    stubProvider(
        200,
        """
        {"transactionId": "provider-tx-1", "status": "APPROVED",
         "balance": 2500.00, "executedAt": "2026-11-27T10:15:31.654321Z"}
        """);
    var clients = 10;
    var barrier = new CyclicBarrier(clients);
    var executor = Executors.newFixedThreadPool(clients);
    List<HttpResponse<String>> responses;
    try (var http1 = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
      List<Callable<HttpResponse<String>>> calls = new ArrayList<>();
      for (var i = 0; i < clients; i++) {
        calls.add(() -> {
          var request =
              HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/transactions"))
                  .header("Content-Type", "application/json")
                  .header("Idempotency-Key", KEY)
                  .POST(HttpRequest.BodyPublishers.ofString(credit("1500.00", "\"Payroll\"")))
                  .build();
          barrier.await(10, TimeUnit.SECONDS);
          return http1.send(request, HttpResponse.BodyHandlers.ofString());
        });
      }
      responses = new ArrayList<>();
      for (var future : executor.invokeAll(calls, 30, TimeUnit.SECONDS)) {
        responses.add(future.get());
      }
    } finally {
      executor.shutdownNow();
    }

    assertThat(responses).hasSize(clients);
    assertThat(responses).extracting(HttpResponse::statusCode).containsOnly(201, 202);
    assertThat(responses).extracting(HttpResponse::statusCode).contains(201);
    assertThat(responses.stream().map(this::idOf).distinct()).containsExactly(idOf(original));
    assertOneProviderCallAndOneRow();
    assertThat(jdbc.sql("SELECT status FROM transactions").query(String.class).single())
        .isEqualTo("EXECUTED");
  }

  // Spec AC 24: the provider answer is held for 3 s (below the 5 s response timeout) while the
  // repeat is sent, as soon as the provider has received the first request.
  @Test
  void aRepeatWhileTheOriginalIsInTheProviderCallReturns202PendingOverHttp() throws Exception {
    PROVIDER.stubFor(
        post(EXECUTE_PATH)
            .willReturn(
                aResponse()
                    .withStatus(200)
                    .withFixedDelay(3000)
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"transactionId": "provider-tx-1", "status": "APPROVED",
                         "balance": 2500.00, "executedAt": "2026-11-27T10:15:31.654321Z"}
                        """)));
    var firstRequest =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/transactions"))
            .header("Content-Type", "application/json")
            .header("Idempotency-Key", KEY)
            .POST(HttpRequest.BodyPublishers.ofString(credit("1500.00", "\"Payroll\"")))
            .build();

    var first = http.sendAsync(firstRequest, HttpResponse.BodyHandlers.ofString());
    awaitProviderRequest();
    var repeat = postTransaction(KEY, credit("1500.00", "\"Payroll\""));

    assertThat(first).isNotDone();
    assertThat(repeat.statusCode()).isEqualTo(202);
    var repeatBody = json.readTree(repeat.body());
    assertThat(repeatBody.get("status").stringValue()).isEqualTo("PENDING");
    assertThat(repeatBody.get("providerTransactionId").isNull()).isTrue();
    assertThat(repeatBody.get("balanceAfter").isNull()).isTrue();
    assertThat(repeatBody.get("executedAt").isNull()).isTrue();

    var original = first.get(10, TimeUnit.SECONDS);
    assertThat(original.statusCode()).isEqualTo(201);
    var originalBody = json.readTree(original.body());
    assertThat(originalBody.get("status").stringValue()).isEqualTo("EXECUTED");
    assertThat(originalBody.get("id").stringValue()).isEqualTo(repeatBody.get("id").stringValue());
    assertOneProviderCallAndOneRow();
    assertThat(jdbc.sql("SELECT status FROM transactions").query(String.class).single())
        .isEqualTo("EXECUTED");
  }

  private void awaitProviderRequest() throws InterruptedException {
    var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
    while (PROVIDER.findAll(postRequestedFor(urlEqualTo(EXECUTE_PATH))).isEmpty()) {
      if (System.nanoTime() > deadline) {
        throw new AssertionError("the provider did not receive the first request");
      }
      Thread.sleep(10);
    }
  }

  // Spec D3 and D8: the request is fully validated before the key is looked up, so a stored key
  // never turns an invalid request into a 409.
  @Test
  void anInvalidRequestWithAStoredKeyIsReportedForItsOwnError() throws Exception {
    stubApproved();
    assertThat(postTransaction(KEY, credit("1500.00", "\"Payroll\"")).statusCode()).isEqualTo(201);

    var tooLow = postTransaction(KEY, credit("1.00", "\"Payroll\""));
    var badScale = postTransaction(KEY, credit("10.001", "\"Payroll\""));
    var unknownField =
        postTransaction(
            KEY,
            """
            {"accountId": "account-1", "type": "CREDIT", "amount": 1500.00,
             "currency": "MXN", "description": "Payroll", "extra": 1}
            """);

    assertThat(tooLow.statusCode()).isEqualTo(422);
    assertThat(json.readTree(tooLow.body()).get("code").stringValue()).isEqualTo("AMOUNT_TOO_LOW");
    assertThat(badScale.statusCode()).isEqualTo(400);
    assertThat(json.readTree(badScale.body()).get("code").stringValue())
        .isEqualTo("INVALID_AMOUNT_SCALE");
    assertThat(unknownField.statusCode()).isEqualTo(400);
    assertThat(json.readTree(unknownField.body()).get("code").stringValue())
        .isEqualTo("UNKNOWN_FIELD");
    assertOneProviderCallAndOneRow();
    var stored =
        jdbc.sql("SELECT status, amount FROM transactions")
            .query((rs, n) -> rs.getString("status") + " " + rs.getBigDecimal("amount"))
            .single();
    assertThat(stored).isEqualTo("EXECUTED 1500.00");
  }

  // Spec D8: keys are compared exactly, so keys that differ only in case are different keys.
  @Test
  void keysThatDifferOnlyInCaseAreDifferentKeys() throws Exception {
    stubApproved();

    var lower = postTransaction("key-1", credit("1500.00", "\"Payroll\""));
    var upper = postTransaction("Key-1", credit("1500.00", "\"Payroll\""));

    assertThat(idOf(upper)).isNotEqualTo(idOf(lower));
    PROVIDER.verify(2, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
    var keys = jdbc.sql("SELECT idempotency_key FROM transactions").query(String.class).list();
    assertThat(keys).containsExactlyInAnyOrder("key-1", "Key-1");
  }

  private void assertInvalidKey(HttpResponse<String> response) {
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(response.headers().firstValue("Content-Type"))
        .hasValueSatisfying(type -> assertThat(type).startsWith("application/problem+json"));
    var body = json.readTree(response.body());
    assertThat(body.get("code").stringValue()).isEqualTo("INVALID_IDEMPOTENCY_KEY");
    assertThat(body.has("field")).isFalse();
    assertThat(rowCount()).isZero();
    PROVIDER.verify(0, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
  }

  private HttpResponse<String> send(String body, String... keys)
      throws IOException, InterruptedException {
    var request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/transactions"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body));
    for (var key : keys) {
      request.header("Idempotency-Key", key);
    }
    return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }

  private void assertOneProviderCallAndOneRow() {
    PROVIDER.verify(1, postRequestedFor(urlEqualTo(EXECUTE_PATH)));
    assertThat(rowCount()).isEqualTo(1);
  }

  private long rowCount() {
    return jdbc.sql("SELECT count(*) FROM transactions").query(Long.class).single();
  }

  private String idOf(HttpResponse<String> response) {
    return json.readTree(response.body()).get("id").stringValue();
  }

  private static void stubApproved() {
    stubProvider(
        200,
        """
        {"transactionId": "provider-tx-1", "status": "APPROVED",
         "balance": 2500.00, "executedAt": "2026-11-27T10:15:31.654321Z"}
        """);
  }

  private static void stubProvider(int httpStatus, String body) {
    PROVIDER.stubFor(
        post(EXECUTE_PATH)
            .willReturn(
                aResponse()
                    .withStatus(httpStatus)
                    .withHeader("Content-Type", "application/json")
                    .withBody(body)));
  }

  private static String credit(String amount, String description) {
    return """
    {"accountId": "account-1", "type": "CREDIT", "amount": %s,
     "currency": "MXN", "description": %s}
    """
        .formatted(amount, description);
  }

  private static String creditWithoutDescription() {
    return """
    {"accountId": "account-1", "type": "CREDIT", "amount": 1500.00, "currency": "MXN"}
    """;
  }

  private HttpResponse<String> postTransaction(String key, String body)
      throws IOException, InterruptedException {
    var request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/transactions"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body));
    if (key != null) {
      request.header("Idempotency-Key", key);
    }
    return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }
}
