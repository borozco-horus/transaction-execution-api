package transactions.application.command;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import transactions.domain.AccountId;
import transactions.domain.Transaction;
import transactions.domain.TransactionOrder;
import transactions.domain.TransactionStatus;
import transactions.domain.TransactionType;
import transactions.domain.TransactionViolationException;

class ExecuteTransactionHandlerTest {

  // Database errors can echo row values, so their message must never reach the log.
  private static final String SENSITIVE_ERROR =
      "duplicate key: Key (account_id, amount)=(account-1, 1500.00)";
  private static final Instant NOW = Instant.parse("2026-11-27T10:15:30.123456Z");

  private final InMemoryTransactionCommandRepository repository =
      new InMemoryTransactionCommandRepository();
  private final RecordingTransactionProvider provider =
      new RecordingTransactionProvider(repository);
  private final ExecuteTransactionHandler handler =
      new ExecuteTransactionHandler(repository, provider, Clock.fixed(NOW, ZoneOffset.UTC));
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

  @BeforeEach
  void captureLogs() {
    logs.start();
    handlerLogger().addAppender(logs);
  }

  @AfterEach
  void releaseLogs() {
    handlerLogger().detachAppender(logs);
  }

  @ParameterizedTest
  @CsvSource({
    "CREDIT, 1.00, MXN",
    "DEBIT, 10000.01, MXN",
    "CREDIT, 1500.00, USD",
    "CREDIT, 10.001, MXN"
  })
  void invalidOrderStoresNothingAndDoesNotCallTheProvider(
      TransactionType type, BigDecimal amount, String currency) {
    assertThatThrownBy(() ->
            handler.handle(
                new ExecuteTransactionCommand(
                    new AccountId("account-1"), type, amount, currency, null, null)))
        .isInstanceOf(TransactionViolationException.class);

    assertThat(provider.requests()).isEmpty();
    assertThat(repository.rows()).isEmpty();
  }

  @Test
  void storesPendingTransactionBeforeCallingTheProviderOnce() {
    handler.handle(
        new ExecuteTransactionCommand(
            new AccountId("account-1"),
            TransactionType.CREDIT,
            new BigDecimal("1500"),
            "MXN",
            "salary",
            null));

    assertThat(provider.requests()).hasSize(1);
    Transaction sent = provider.requests().getFirst();
    assertThat(sent.status()).isEqualTo(TransactionStatus.PENDING);
    assertThat(sent.accountId()).isEqualTo("account-1");
    assertThat(sent.type()).isEqualTo(TransactionType.CREDIT);
    assertThat(sent.amount()).isEqualTo(new BigDecimal("1500.00"));
    assertThat(sent.currency()).isEqualTo("MXN");
    assertThat(sent.description()).isEqualTo("salary");
    assertThat(sent.createdAt()).isEqualTo(NOW);
    assertThat(provider.rowsStoredAtCallTime()).containsExactly(sent);
  }

  @Test
  void approvedOutcomeIsStoredAsExecutedWithTheProviderValues() {
    var executedAt = Instant.parse("2026-11-27T10:15:31.654321Z");
    provider.respondWith(
        new ProviderOutcome.Approved("provider-tx-1", new BigDecimal("2500.00"), executedAt));

    Transaction result = executeCredit();

    assertThat(result.status()).isEqualTo(TransactionStatus.EXECUTED);
    assertThat(result.providerTransactionId()).isEqualTo("provider-tx-1");
    assertThat(result.balanceAfter()).isEqualTo(new BigDecimal("2500.00"));
    assertThat(result.executedAt()).isEqualTo(executedAt);
    assertThat(result.rejectionCode()).isNull();
    assertThat(result.rejectionMessage()).isNull();
    assertThat(repository.rows()).containsExactly(result);
  }

  @Test
  void rejectedOutcomeIsStoredAsRejectedWithCodeAndMessage() {
    provider.respondWith(new ProviderOutcome.Rejected("INSUFFICIENT_FUNDS", "Not enough funds"));

    Transaction result = executeCredit();

    assertThat(result.status()).isEqualTo(TransactionStatus.REJECTED);
    assertThat(result.rejectionCode()).isEqualTo("INSUFFICIENT_FUNDS");
    assertThat(result.rejectionMessage()).isEqualTo("Not enough funds");
    assertNoProviderValues(result);
    assertThat(repository.rows()).containsExactly(result);
  }

  @Test
  void unknownOutcomeIsStoredAsUnknown() {
    provider.respondWith(new ProviderOutcome.Unknown("http-502"));

    Transaction result = executeCredit();

    assertThat(result.status()).isEqualTo(TransactionStatus.UNKNOWN);
    assertNoProviderValues(result);
    assertNoRejection(result);
    assertThat(repository.rows()).containsExactly(result);
  }

  @Test
  void notReachedOutcomeIsStoredAsFailed() {
    provider.respondWith(new ProviderOutcome.NotReached());

    Transaction result = executeCredit();

    assertThat(result.status()).isEqualTo(TransactionStatus.FAILED);
    assertNoProviderValues(result);
    assertNoRejection(result);
    assertThat(repository.rows()).containsExactly(result);
  }

  @Test
  void resultKeepsTheIdAndOrderOfThePendingTransaction() {
    provider.respondWith(new ProviderOutcome.Unknown("http-502"));

    Transaction result = executeCredit();

    Transaction sent = provider.requests().getFirst();
    assertThat(result.id()).isEqualTo(sent.id());
    assertThat(result.accountId()).isEqualTo(sent.accountId());
    assertThat(result.amount()).isEqualTo(sent.amount());
    assertThat(result.createdAt()).isEqualTo(sent.createdAt());
  }

  @Test
  void whenTheFinalUpdateMatchesNoRowItRespondsWithThePersistedStatusAndLogsTheAnomaly() {
    provider.respondWith(new ProviderOutcome.Unknown("http-502"));
    var otherWriterResult = new Transaction[1];
    provider.duringCall(pending -> {
      otherWriterResult[0] =
          pending.executed("provider-tx-9", new BigDecimal("100.00"), NOW.plusSeconds(1));
      repository.replace(otherWriterResult[0]);
    });

    Transaction result = executeCredit();

    assertThat(result).isEqualTo(otherWriterResult[0]);
    assertThat(repository.rows()).containsExactly(otherWriterResult[0]);
    assertThat(logs.list).hasSize(2);
    String line = logs.list.getLast().getFormattedMessage();
    assertThat(line).contains(result.id().toString(), "UNKNOWN", "EXECUTED");
    assertThat(line).doesNotContain("account-1");
  }

  @Test
  void whenTheFinalUpdateMatchesNoRowAndTheRowIsStillPendingItRespondsPending() {
    provider.respondWith(
        new ProviderOutcome.Approved("provider-tx-1", new BigDecimal("2500.00"), NOW));
    repository.makeUpdatesMatchNoRow();

    Transaction result = executeCredit();

    assertThat(result.status()).isEqualTo(TransactionStatus.PENDING);
    assertThat(result.id()).isEqualTo(provider.requests().getFirst().id());
    assertThat(logs.list).hasSize(1);
    assertThat(logs.list.getFirst().getFormattedMessage())
        .contains(result.id().toString(), "EXECUTED", "provider-tx-1");
  }

  @Test
  void whenTheFinalUpdateMatchesNoRowAndTheRowIsGoneItRespondsPending() {
    provider.duringCall(pending -> repository.delete(pending.id()));

    Transaction result = executeCredit();

    assertThat(result).isEqualTo(provider.requests().getFirst());
    assertThat(logs.list).hasSize(2);
  }

  @Test
  void whenTheFinalUpdateMatchesNoRowAndTheReReadFailsItRespondsPending() {
    repository.makeUpdatesMatchNoRow();
    repository.failReadsWith(new IllegalStateException(SENSITIVE_ERROR));

    Transaction result = executeCredit();

    assertThat(result).isEqualTo(provider.requests().getFirst());
    assertThat(logs.list).hasSize(2);
    var anomaly = logs.list.getLast();
    assertThat(anomaly.getFormattedMessage())
        .contains(result.id().toString(), "UNKNOWN", IllegalStateException.class.getName())
        .doesNotContain("account-1", "1500.00");
    assertThat(anomaly.getThrowableProxy()).isNull();
  }

  @Test
  void unexpectedProviderFailureIsStoredAsUnknownAndLogsOnlyTheExceptionType() {
    provider.duringCall(pending -> {
      throw new IllegalStateException(SENSITIVE_ERROR);
    });

    Transaction result = executeCredit();

    assertThat(result.status()).isEqualTo(TransactionStatus.UNKNOWN);
    assertThat(result.id()).isEqualTo(provider.requests().getFirst().id());
    assertNoProviderValues(result);
    assertNoRejection(result);
    assertThat(repository.rows()).containsExactly(result);
    assertThat(logs.list).hasSize(1);
    var line = logs.list.getFirst();
    assertThat(line.getLevel()).isEqualTo(Level.WARN);
    assertThat(line.getThrowableProxy()).isNull();
    assertThat(line.getFormattedMessage())
        .contains(result.id().toString(), "UNKNOWN", IllegalStateException.class.getName())
        .doesNotContain("duplicate key", "account-1", "1500.00");
  }

  @Test
  void anErrorFromTheProviderIsNotClassifiedAndTheRowStaysPending() {
    var error = new StackOverflowError("provider");
    provider.duringCall(pending -> {
      throw error;
    });

    assertThatThrownBy(this::executeCredit).isSameAs(error);
    assertThat(repository.rows())
        .singleElement()
        .satisfies(row -> assertThat(row.status()).isEqualTo(TransactionStatus.PENDING));
  }

  @Test
  void whenTheFinalSaveFailsItRespondsPendingAndLogsWithoutSensitiveData() {
    provider.respondWith(
        new ProviderOutcome.Approved("provider-tx-1", new BigDecimal("2500.00"), NOW));
    repository.failUpdatesWith(new IllegalStateException(SENSITIVE_ERROR));

    Transaction result = executeCredit();

    assertThat(result).isEqualTo(provider.requests().getFirst());
    assertThat(result.status()).isEqualTo(TransactionStatus.PENDING);
    assertThat(repository.rows()).containsExactly(result);
    assertOneLogLineWithoutSensitiveData(result, "EXECUTED");
    assertThat(logs.list.getFirst().getFormattedMessage())
        .contains("provider-tx-1", IllegalStateException.class.getName());
  }

  private void assertOneLogLineWithoutSensitiveData(Transaction result, String outcome) {
    assertThat(logs.list).hasSize(1);
    ILoggingEvent line = logs.list.getFirst();
    assertThat(line.getFormattedMessage())
        .contains(result.id().toString(), outcome)
        .doesNotContain("account-1", "1500.00");
    assertThat(line.getThrowableProxy()).isNull();
  }

  @Test
  void anUnknownOutcomeWritesOneWarnLineWithTheIdAndTheCauseOnly() {
    provider.respondWith(new ProviderOutcome.Unknown("http-502"));

    var result =
        handler.handle(
            new ExecuteTransactionCommand(
                new AccountId("distinct-account-77"),
                TransactionType.CREDIT,
                new BigDecimal("4321.09"),
                "MXN",
                "distinct description",
                null));

    assertThat(logs.list)
        .singleElement()
        .satisfies(line -> {
          assertThat(line.getLevel()).isEqualTo(Level.WARN);
          assertThat(line.getFormattedMessage())
              .contains(result.id().toString(), "http-502")
              .doesNotContain("distinct-account-77", "4321.09", "distinct description");
        });
  }

  @Test
  void aSuccessfulFinalUpdateLogsNothing() {
    provider.respondWith(
        new ProviderOutcome.Approved("provider-tx-1", new BigDecimal("2500.00"), NOW));
    executeCredit();

    assertThat(logs.list).isEmpty();
  }

  @Test
  void truncatesCreatedAtAndExecutedAtToMicroseconds() {
    var clock = Clock.fixed(Instant.parse("2026-11-27T10:15:30.123456789Z"), ZoneOffset.UTC);
    var nanosecondHandler = new ExecuteTransactionHandler(repository, provider, clock);
    provider.respondWith(
        new ProviderOutcome.Approved(
            "provider-tx-1",
            new BigDecimal("2500.00"),
            Instant.parse("2026-11-27T10:15:31.654321999Z")));

    var result =
        nanosecondHandler.handle(
            new ExecuteTransactionCommand(
                new AccountId("account-1"),
                TransactionType.CREDIT,
                new BigDecimal("1500"),
                "MXN",
                null,
                null));

    var createdAt = Instant.parse("2026-11-27T10:15:30.123456Z");
    var executedAt = Instant.parse("2026-11-27T10:15:31.654321Z");
    assertThat(provider.requests().getFirst().createdAt()).isEqualTo(createdAt);
    assertThat(result.createdAt()).isEqualTo(createdAt);
    assertThat(result.executedAt()).isEqualTo(executedAt);
    assertThat(repository.rows()).containsExactly(result);
  }

  @Test
  void aKeyedFirstCallStoresOneRowWithTheKeyAndTheRequestHashAndCallsTheProviderOnce() {
    var result = executeKeyed("key-1", "1500", "salary");

    assertThat(provider.requests()).hasSize(1);
    assertThat(repository.rows()).containsExactly(result);
    var stored = repository.findByIdempotencyKey("key-1").orElseThrow();
    assertThat(stored.transaction()).isEqualTo(result);
    var order = new TransactionOrder(TransactionType.CREDIT, new BigDecimal("1500.00"), "MXN");
    assertThat(stored.requestHash()).isEqualTo(RequestHash.of("account-1", order, "salary"));
  }

  @Test
  void aRepeatWithTheSameKeyAndContentReturnsTheStoredTransactionWithoutCallingTheProvider() {
    provider.respondWith(
        new ProviderOutcome.Approved("provider-tx-1", new BigDecimal("2500.00"), NOW));
    var first = executeKeyed("key-1", "1500.00", "salary");

    var repeat = executeKeyed("key-1", "1500.00", "salary");

    assertThat(first.status()).isEqualTo(TransactionStatus.EXECUTED);
    assertThat(repeat).isEqualTo(first);
    assertThat(provider.requests()).hasSize(1);
    assertThat(repository.rows()).containsExactly(first);
  }

  @Test
  void numericallyEqualAmountsAreTheSameContent() {
    var first = executeKeyed("key-1", "1500", "salary");

    var repeat = executeKeyed("key-1", "1500.00", "salary");

    assertThat(repeat.id()).isEqualTo(first.id());
    assertThat(provider.requests()).hasSize(1);
    assertThat(repository.rows()).hasSize(1);
  }

  @Test
  void aRepeatWhileTheOriginalIsPendingReturnsThePendingTransaction() {
    var repeats = new ArrayList<Transaction>();
    provider.duringCall(sent -> repeats.add(executeKeyed("key-1", "1500.00", "salary")));

    var first = executeKeyed("key-1", "1500.00", "salary");

    assertThat(repeats).hasSize(1);
    assertThat(repeats.getFirst().status()).isEqualTo(TransactionStatus.PENDING);
    assertThat(repeats.getFirst().id()).isEqualTo(first.id());
    assertThat(provider.requests()).hasSize(1);
    assertThat(repository.rows()).hasSize(1);
  }

  @Test
  void aRepeatAfterAFailedOriginalCallsTheProviderAgainAndStoresTheNewOutcome() {
    provider.respondWith(new ProviderOutcome.NotReached());
    var first = executeKeyed("key-1", "1500.00", "salary");
    provider.respondWith(
        new ProviderOutcome.Approved("provider-tx-1", new BigDecimal("2500.00"), NOW));

    var repeat = executeKeyed("key-1", "1500.00", "salary");

    assertThat(first.status()).isEqualTo(TransactionStatus.FAILED);
    assertThat(repeat.status()).isEqualTo(TransactionStatus.EXECUTED);
    assertThat(repeat.id()).isEqualTo(first.id());
    assertThat(repeat.createdAt()).isEqualTo(first.createdAt());
    assertThat(provider.requests()).hasSize(2);
    assertThat(provider.requests().get(1).status()).isEqualTo(TransactionStatus.PENDING);
    assertThat(repository.rows()).containsExactly(repeat);
  }

  @Test
  void aRepeatAfterAFailedOriginalThatIsNotReachedAgainReturnsFailedAfterOneMoreCall() {
    provider.respondWith(new ProviderOutcome.NotReached());
    var first = executeKeyed("key-1", "1500.00", "salary");

    var repeat = executeKeyed("key-1", "1500.00", "salary");

    assertThat(repeat).isEqualTo(first);
    assertThat(provider.requests()).hasSize(2);
    assertThat(repository.rows()).containsExactly(first);
  }

  @Test
  void aRepeatThatLosesTheReattemptAnswersFromTheRowAsItIsNowWithoutCallingTheProvider() {
    provider.respondWith(new ProviderOutcome.NotReached());
    var first = executeKeyed("key-1", "1500.00", "salary");
    repository.letAnotherRequestWinTheMarking();

    var repeat = executeKeyed("key-1", "1500.00", "salary");

    assertThat(repeat).isEqualTo(first.pendingAgain());
    assertThat(provider.requests()).hasSize(1);
  }

  @Test
  void differentContentWithTheKeyOfAFailedTransactionIsStillTheReuseError() {
    provider.respondWith(new ProviderOutcome.NotReached());
    var first = executeKeyed("key-1", "1500.00", "salary");

    assertThatThrownBy(() -> executeKeyed("key-1", "1500.01", "salary"))
        .isInstanceOf(IdempotencyKeyReusedException.class);

    assertThat(provider.requests()).hasSize(1);
    assertThat(repository.rows()).containsExactly(first);
  }

  @Test
  void anInvalidOrderWithAKeyStoresNothingAndLeavesTheKeyFree() {
    assertThatThrownBy(() -> executeKeyed("key-1", "1.00", "salary"))
        .isInstanceOf(TransactionViolationException.class);
    assertThat(repository.findByIdempotencyKey("key-1")).isEmpty();
    assertThat(repository.rows()).isEmpty();

    var result = executeKeyed("key-1", "1500.00", "salary");

    assertThat(provider.requests()).hasSize(1);
    assertThat(repository.rows()).containsExactly(result);
  }

  @ParameterizedTest(name = "{0} changed")
  @CsvSource({
    "accountId, account-2, CREDIT, 1500.00, salary",
    "type, account-1, DEBIT, 1500.00, salary",
    "amount, account-1, CREDIT, 1500.01, salary",
    "description, account-1, CREDIT, 1500.00, payroll"
  })
  void theSameKeyWithDifferentContentIsRejectedAndChangesNothing(
      String changed,
      String accountId,
      TransactionType type,
      BigDecimal amount,
      String description) {
    var first = executeKeyed("key-1", "1500.00", "salary");

    assertThatThrownBy(() ->
            handler.handle(
                new ExecuteTransactionCommand(
                    new AccountId(accountId), type, amount, "MXN", description, "key-1")))
        .isInstanceOf(IdempotencyKeyReusedException.class);

    assertThat(provider.requests()).hasSize(1);
    assertThat(repository.rows()).containsExactly(first);
  }

  @Test
  void anEmptyDescriptionAndAnAbsentOneAreDifferentContent() {
    executeKeyed("key-1", "1500.00", "");
    assertThatThrownBy(() -> executeKeyed("key-1", "1500.00", null))
        .isInstanceOf(IdempotencyKeyReusedException.class);

    executeKeyed("key-2", "1500.00", null);
    assertThatThrownBy(() -> executeKeyed("key-2", "1500.00", ""))
        .isInstanceOf(IdempotencyKeyReusedException.class);

    assertThat(provider.requests()).hasSize(2);
  }

  @Test
  void theReuseErrorRevealsNeitherTheKeyNorTheStoredContent() {
    executeKeyed("secret-key-1", "1500.00", "salary");

    assertThatThrownBy(() -> executeKeyed("secret-key-1", "1500.01", "salary"))
        .isInstanceOf(IdempotencyKeyReusedException.class)
        .message()
        .doesNotContain("secret-key-1", "account-1", "salary", "1500");
  }

  private Transaction executeKeyed(String key, String amount, String description) {
    return handler.handle(
        new ExecuteTransactionCommand(
            new AccountId("account-1"),
            TransactionType.CREDIT,
            new BigDecimal(amount),
            "MXN",
            description,
            key));
  }

  private static Logger handlerLogger() {
    return (Logger) LoggerFactory.getLogger(ExecuteTransactionHandler.class);
  }

  private Transaction executeCredit() {
    return handler.handle(
        new ExecuteTransactionCommand(
            new AccountId("account-1"),
            TransactionType.CREDIT,
            new BigDecimal("1500.00"),
            "MXN",
            null,
            null));
  }

  private static void assertNoProviderValues(Transaction result) {
    assertThat(result.providerTransactionId()).isNull();
    assertThat(result.balanceAfter()).isNull();
    assertThat(result.executedAt()).isNull();
  }

  private static void assertNoRejection(Transaction result) {
    assertThat(result.rejectionCode()).isNull();
    assertThat(result.rejectionMessage()).isNull();
  }
}
