package transactions.infrastructure.provider;

import java.net.http.HttpClient;
import java.time.Instant;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import transactions.application.ProviderOutcome;
import transactions.application.TransactionProvider;
import transactions.domain.Transaction;

public class HttpTransactionProvider implements TransactionProvider {

  private static final String EXECUTE_PATH = "/provider/v1/execute";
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
    return client
        .post()
        .uri(EXECUTE_PATH)
        .contentType(MediaType.APPLICATION_JSON)
        .body(JSON.writeValueAsBytes(request))
        .exchange((req, response) -> {
          JsonNode body = JSON.readTree(response.getBody());
          if (response.getStatusCode().isError()) {
            return rejected(body);
          }
          return new ProviderOutcome.Approved(
              body.get("transactionId").stringValue(),
              body.get("balance").decimalValue(),
              Instant.parse(body.get("executedAt").stringValue()));
        });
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
