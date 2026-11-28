package transactions.infrastructure.provider;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.ConnectException;
import java.net.http.HttpClient;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.UnresolvedAddressException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import transactions.application.ProviderOutcome;
import transactions.application.TransactionProvider;
import transactions.domain.Transaction;

public class HttpTransactionProvider implements TransactionProvider {

  private static final String EXECUTE_PATH = "/provider/v1/execute";
  private static final int MAX_TRANSACTION_ID_LENGTH = 128;
  private static final int MONEY_SCALE = 2;
  private static final BigDecimal NUMERIC_19_2_MAXIMUM = new BigDecimal("99999999999999999.99");
  private static final int MAX_CODE_CODE_POINTS = 64;
  private static final int MAX_MESSAGE_CODE_POINTS = 512;

  // Floats are read as BigDecimal so a balance never passes through double.
  private static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

  private final RestClient client;

  public HttpTransactionProvider(ProviderProperties properties) {
    var httpClient =
        HttpClient.newBuilder()
            .connectTimeout(properties.connectTimeout())
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    var requestFactory = new JdkClientHttpRequestFactory(httpClient);
    requestFactory.setReadTimeout(properties.responseTimeout());
    this.client =
        RestClient.builder()
            .baseUrl(properties.baseUrl().toString())
            .requestFactory(requestFactory)
            .build();
  }

  @Override
  public ProviderOutcome execute(Transaction pending) {
    var request =
        JSON.createObjectNode()
            .put("accountId", pending.accountId())
            .put("type", pending.type().name())
            .put("amount", pending.amount())
            .put("currency", pending.currency());
    try {
      return send(request);
    } catch (ResourceAccessException e) {
      return notSentOrUnknown(e);
    }
  }

  // Spec D6: FAILED only for the causes proven not sent with this client: connection refused
  // (ClosedChannelException) and an unresolvable host. Anything else is UNKNOWN.
  static ProviderOutcome notSentOrUnknown(ResourceAccessException e) {
    if (e.getCause() instanceof ConnectException connect
        && (connect.getCause() instanceof ClosedChannelException
            || connect.getCause() instanceof UnresolvedAddressException)) {
      return new ProviderOutcome.NotReached();
    }
    return new ProviderOutcome.Unknown();
  }

  private ProviderOutcome send(ObjectNode request) {
    return client
        .post()
        .uri(EXECUTE_PATH)
        .contentType(MediaType.APPLICATION_JSON)
        .body(JSON.writeValueAsBytes(request))
        .exchange((req, response) -> {
          JsonNode body;
          try {
            body = JSON.readTree(response.getBody());
          } catch (JacksonException e) {
            return new ProviderOutcome.Unknown();
          }
          if (response.getStatusCode().isError()) {
            return rejected(body);
          }
          if (response.getStatusCode().value() != 200) {
            return new ProviderOutcome.Unknown();
          }
          return approved(body);
        });
  }

  // Spec D6: anything short of a valid APPROVED is UNKNOWN. The balance is never rounded.
  private static ProviderOutcome approved(JsonNode body) {
    var transactionId = body.path("transactionId");
    var balance = body.path("balance");
    var executedAt = body.path("executedAt");
    if (!"APPROVED".equals(body.path("status").stringValue(null))
        || !transactionId.isString()
        || transactionId.stringValue().isBlank()
        || transactionId.stringValue().codePointCount(0, transactionId.stringValue().length())
            > MAX_TRANSACTION_ID_LENGTH
        || transactionId.stringValue().contains("\u0000")
        || !balance.isNumber()
        || !executedAt.isString()) {
      return new ProviderOutcome.Unknown();
    }
    var amount = balance.decimalValue();
    if (amount.stripTrailingZeros().scale() > MONEY_SCALE
        || amount.abs().compareTo(NUMERIC_19_2_MAXIMUM) > 0) {
      return new ProviderOutcome.Unknown();
    }
    Instant instant;
    try {
      instant = Instant.parse(executedAt.stringValue());
    } catch (DateTimeParseException e) {
      return new ProviderOutcome.Unknown();
    }
    return new ProviderOutcome.Approved(
        transactionId.stringValue(),
        amount.setScale(MONEY_SCALE, RoundingMode.UNNECESSARY),
        instant);
  }

  // Spec D6: NUL is removed first, then the code must be non-blank, then both are cut by code
  // points so a surrogate pair is never split.
  private static ProviderOutcome rejected(JsonNode body) {
    var code = body.path("code");
    var message = body.path("message");
    if (!"REJECTED".equals(body.path("status").stringValue(null))
        || !code.isString()
        || !(message.isMissingNode() || message.isNull() || message.isString())) {
      return new ProviderOutcome.Unknown();
    }
    var cleanCode = withoutNul(code.stringValue());
    if (cleanCode.isBlank()) {
      return new ProviderOutcome.Unknown();
    }
    var cleanMessage = message.isString() ? withoutNul(message.stringValue()) : null;
    return new ProviderOutcome.Rejected(
        truncate(cleanCode, MAX_CODE_CODE_POINTS),
        cleanMessage == null ? null : truncate(cleanMessage, MAX_MESSAGE_CODE_POINTS));
  }

  private static String withoutNul(String value) {
    return value.replace("\u0000", "");
  }

  private static String truncate(String value, int maxCodePoints) {
    if (value.codePointCount(0, value.length()) <= maxCodePoints) {
      return value;
    }
    return value.substring(0, value.offsetByCodePoints(0, maxCodePoints));
  }
}
