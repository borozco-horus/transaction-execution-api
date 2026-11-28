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
          return new ProviderOutcome.Approved(
              body.get("transactionId").stringValue(),
              body.get("balance").decimalValue(),
              Instant.parse(body.get("executedAt").stringValue()));
        });
  }
}
