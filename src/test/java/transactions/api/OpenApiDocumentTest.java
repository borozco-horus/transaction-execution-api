package transactions.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;
import transactions.api.error.ApiExceptionHandler;
import transactions.api.request.ExecuteTransactionRequest;
import transactions.api.response.TransactionPageResponse;
import transactions.api.response.TransactionResponse;
import transactions.domain.TransactionStatus;
import transactions.domain.TransactionType;
import transactions.domain.TransactionViolation;

// Checks the hand-written docs/openapi.yaml against the code and the spec (D2, D3, D4, D7, D8).
class OpenApiDocumentTest {

  private static final String SCHEMAS = "#/components/schemas/";
  private static final String BY_ID = "/transactions/{id}";
  private static final String JSON = "application/json";
  private static final String PROBLEM_JSON = "application/problem+json";

  private static Map<String, Object> document;

  @BeforeAll
  static void load() throws IOException {
    try (var reader = Files.newBufferedReader(Path.of("docs/openapi.yaml"))) {
      document = asMap(new Yaml().load(reader));
    }
  }

  @Test
  void declaresOpenApi31AndTheTransactionsPathsWithTheirOperations() {
    assertThat(document.get("openapi")).isEqualTo("3.1.0");
    var paths = asMap(document.get("paths"));
    assertThat(paths.keySet()).containsExactly("/transactions", BY_ID);
    assertThat(asMap(paths.get("/transactions")).keySet())
        .filteredOn(key -> Set.of("get", "post", "put", "patch", "delete").contains(key))
        .containsExactlyInAnyOrder("get", "post");
    assertThat(asMap(paths.get(BY_ID)).keySet())
        .filteredOn(key -> Set.of("get", "post", "put", "patch", "delete").contains(key))
        .containsExactly("get");
  }

  @Test
  void everyReferenceResolvesToAComponent() {
    var refs = new ArrayList<String>();
    collectRefs(document, refs);

    assertThat(refs).isNotEmpty();
    for (var ref : refs) {
      assertThat(ref).startsWith("#/components/");
      assertThat(resolve(ref)).as(ref).isNotNull();
    }
  }

  @Test
  void documentsTheResponseStatusCodesOfEachOperation() {
    assertThat(responses("post").keySet())
        .containsExactlyInAnyOrder("201", "202", "400", "409", "415", "422", "500", "503");
    assertThat(responses("get").keySet()).containsExactlyInAnyOrder("200", "400", "500", "503");
    assertThat(responses(BY_ID, "get").keySet())
        .containsExactlyInAnyOrder("200", "400", "404", "500", "503");
  }

  @Test
  void createdAndAcceptedResponsesDocumentTheLocationHeader() {
    for (var status : List.of("201", "202")) {
      var headers = asMap(resolveResponse(responses("post").get(status)).get("headers"));
      assertThat(headers.keySet()).as(status).containsExactly("Location");
    }
  }

  @Test
  void documentsTheProblemCodesOfEachResponse() {
    assertThat(codes("post", "400"))
        .containsExactlyInAnyOrder(
            "MALFORMED_REQUEST",
            "UNKNOWN_FIELD",
            "INVALID_FIELD_VALUE",
            "MISSING_FIELD",
            "FIELD_TOO_LONG",
            "INVALID_AMOUNT_SCALE",
            "AMOUNT_OUT_OF_RANGE",
            "INVALID_IDEMPOTENCY_KEY");
    assertThat(codes("post", "409")).containsExactly("IDEMPOTENCY_KEY_REUSED");
    assertThat(codes("post", "415")).containsExactly("UNSUPPORTED_MEDIA_TYPE");
    assertThat(codes("post", "422"))
        .containsExactlyInAnyOrder(
            "AMOUNT_TOO_LOW", "DEBIT_LIMIT_EXCEEDED", "UNSUPPORTED_CURRENCY");
    assertThat(codes("post", "500")).containsExactly("INTERNAL_ERROR");
    assertThat(codes("post", "503"))
        .containsExactlyInAnyOrder("PROVIDER_NOT_REACHED", "SERVICE_UNAVAILABLE");
    assertThat(codes("get", "400"))
        .containsExactlyInAnyOrder(
            "INVALID_QUERY_PARAMETER", "UNKNOWN_QUERY_PARAMETER", "MALFORMED_REQUEST");
    assertThat(codes("get", "500")).containsExactly("INTERNAL_ERROR");
    assertThat(codes("get", "503")).containsExactly("SERVICE_UNAVAILABLE");
    assertThat(codes(BY_ID, "get", "400")).containsExactly("INVALID_TRANSACTION_ID");
    assertThat(codes(BY_ID, "get", "404")).containsExactly("TRANSACTION_NOT_FOUND");
    assertThat(codes(BY_ID, "get", "500")).containsExactly("INTERNAL_ERROR");
    assertThat(codes(BY_ID, "get", "503")).containsExactly("SERVICE_UNAVAILABLE");
  }

  @Test
  void documentsEveryDomainViolationAmongTheRequestErrors() {
    var documented = new TreeSet<>(codes("post", "400"));
    documented.addAll(codes("post", "422"));

    var violations =
        Arrays.stream(TransactionViolation.values())
            .map(ApiExceptionHandler::codeFor)
            .collect(Collectors.toSet());
    assertThat(documented).containsAll(violations);
  }

  @Test
  void transactionSchemaHasTheFieldsOfTheResponseRecord() {
    var schema = schema("Transaction");

    assertThat(asMap(schema.get("properties")).keySet())
        .containsExactlyInAnyOrderElementsOf(componentNames(TransactionResponse.class));
    assertThat(asList(schema.get("required")))
        .containsExactlyInAnyOrderElementsOf(componentNames(TransactionResponse.class));
  }

  @Test
  void nullableTransactionFieldsAllowNull() {
    var properties = asMap(schema("Transaction").get("properties"));

    for (var name :
        List.of(
            "providerTransactionId",
            "balanceAfter",
            "executedAt",
            "rejectionCode",
            "rejectionMessage",
            "description")) {
      assertThat(asList(asMap(properties.get(name)).get("type")))
          .as(name)
          .contains("null")
          .hasSize(2);
    }
  }

  @Test
  void pageSchemaHasTheFieldsOfThePageRecord() {
    assertThat(asMap(schema("TransactionPage").get("properties")).keySet())
        .containsExactlyInAnyOrderElementsOf(componentNames(TransactionPageResponse.class));
  }

  @Test
  void requestSchemaHasTheFieldsOfTheRequestRecordAndRejectsUnknownOnes() {
    var schema = schema("ExecuteTransactionRequest");

    assertThat(asMap(schema.get("properties")).keySet())
        .containsExactlyInAnyOrderElementsOf(componentNames(ExecuteTransactionRequest.class));
    assertThat(schema.get("additionalProperties")).isEqualTo(false);
    assertThat(asList(schema.get("required")))
        .containsExactlyInAnyOrder("accountId", "type", "amount", "currency");
  }

  @Test
  void statusAndTypeEnumsMatchTheDomain() {
    assertThat(asList(schema("TransactionStatus").get("enum")))
        .containsExactlyElementsOf(names(TransactionStatus.values()));
    assertThat(asList(schema("TransactionType").get("enum")))
        .containsExactlyElementsOf(names(TransactionType.values()));
    assertThat(propertyRef("Transaction", "status")).isEqualTo(SCHEMAS + "TransactionStatus");
    assertThat(propertyRef("Transaction", "type")).isEqualTo(SCHEMAS + "TransactionType");
    assertThat(propertyRef("ExecuteTransactionRequest", "type"))
        .isEqualTo(SCHEMAS + "TransactionType");
  }

  @Test
  void getTakesExactlyTheQueryParametersOfSpecD7() {
    var parameters = parameters("get");

    assertThat(parameters.stream().map(p -> p.get("name")))
        .containsExactlyInAnyOrder("accountId", "status", "type", "page", "limit");
    assertThat(parameters).allSatisfy(p -> assertThat(p.get("in")).isEqualTo("query"));
    assertThat(parameters).allSatisfy(p -> assertThat(p.get("required")).isNotEqualTo(true));
    assertThat(schemaOf(parameter(parameters, "status")))
        .containsEntry("$ref", SCHEMAS + "TransactionStatus");
    assertThat(schemaOf(parameter(parameters, "type")))
        .containsEntry("$ref", SCHEMAS + "TransactionType");

    var page = schemaOf(parameter(parameters, "page"));
    assertThat(page).containsEntry("type", "integer");
    assertThat(page).containsEntry("minimum", 1).containsEntry("maximum", 2147483647);
    assertThat(page).containsEntry("default", 1);
    var limit = schemaOf(parameter(parameters, "limit"));
    assertThat(limit).containsEntry("type", "integer");
    assertThat(limit).containsEntry("minimum", 1).containsEntry("maximum", 100);
    assertThat(limit).containsEntry("default", 20);
    assertThat(schemaOf(parameter(parameters, "accountId"))).containsEntry("maxLength", 64);
  }

  @Test
  void postTakesAnOptionalIdempotencyKeyHeader() {
    var header = parameter(parameters("post"), "Idempotency-Key");

    assertThat(header.get("in")).isEqualTo("header");
    assertThat(header.get("required")).isNotEqualTo(true);
    var schema = schemaOf(header);
    assertThat(schema).containsEntry("pattern", "^[\\x21-\\x7E]{1,64}$");
  }

  @Test
  void successResponsesAreJsonAndProblemsAreProblemJson() {
    var operations = List.of(responses("post"), responses("get"), responses(BY_ID, "get"));
    for (var responses : operations) {
      responses.forEach((status, response) -> {
        var mediaTypes = asMap(resolveResponse(response).get("content")).keySet();
        var expected = status.startsWith("2") ? JSON : PROBLEM_JSON;
        assertThat(mediaTypes).as(status).containsExactly(expected);
      });
    }
  }

  @Test
  void everySuccessResponseCarriesAnExample() {
    for (var response :
        List.of(
            responses("post").get("201"),
            responses("post").get("202"),
            responses("get").get("200"),
            responses(BY_ID, "get").get("200"))) {
      var media = asMap(asMap(resolveResponse(response).get("content")).get(JSON));
      assertThat(media.keySet()).containsAnyOf("example", "examples");
    }
    var request =
        asMap(asMap(asMap(operation("post").get("requestBody")).get("content")).get(JSON));
    assertThat(request.keySet()).containsAnyOf("example", "examples");
  }

  private static Set<String> codes(String operation, String status) {
    return codes("/transactions", operation, status);
  }

  private static Set<String> codes(String path, String operation, String status) {
    var content = asMap(resolveResponse(responses(path, operation).get(status)).get("content"));
    var schema = asMap(asMap(content.get(PROBLEM_JSON)).get("schema"));
    var codes = new TreeSet<String>();
    collectCodes(schema, codes);
    assertThat(codes).as(path + " " + operation + " " + status).isNotEmpty();
    return codes;
  }

  // The enum on the "code" property may sit in the schema itself or in any allOf branch.
  private static void collectCodes(Map<String, Object> schema, Set<String> codes) {
    if (schema.containsKey("$ref")) {
      collectCodes(asMap(resolve((String) schema.get("$ref"))), codes);
      return;
    }
    var properties = schema.get("properties");
    if (properties != null && asMap(properties).get("code") != null) {
      var code = asMap(asMap(properties).get("code"));
      if (code.get("enum") != null) {
        asList(code.get("enum")).forEach(value -> codes.add((String) value));
      }
    }
    if (schema.get("allOf") != null) {
      asList(schema.get("allOf")).forEach(branch -> collectCodes(asMap(branch), codes));
    }
  }

  private static Map<String, Object> operation(String name) {
    return operation("/transactions", name);
  }

  private static Map<String, Object> operation(String path, String name) {
    return asMap(asMap(asMap(document.get("paths")).get(path)).get(name));
  }

  private static Map<String, Map<String, Object>> responses(String operation) {
    return responses("/transactions", operation);
  }

  private static Map<String, Map<String, Object>> responses(String path, String operation) {
    var responses = asMap(operation(path, operation).get("responses"));
    return responses.entrySet().stream()
        .collect(
            Collectors.toMap(
                entry -> String.valueOf(entry.getKey()),
                entry -> asMap(entry.getValue()),
                (a, b) -> a));
  }

  private static Map<String, Object> resolveResponse(Map<String, Object> response) {
    return response.containsKey("$ref") ? asMap(resolve((String) response.get("$ref"))) : response;
  }

  private static List<Map<String, Object>> parameters(String operation) {
    return asList(operation(operation).get("parameters")).stream()
        .map(OpenApiDocumentTest::asMap)
        .map(p -> p.containsKey("$ref") ? asMap(resolve((String) p.get("$ref"))) : p)
        .toList();
  }

  private static Map<String, Object> parameter(List<Map<String, Object>> parameters, String name) {
    return parameters.stream().filter(p -> name.equals(p.get("name"))).findFirst().orElseThrow();
  }

  private static Map<String, Object> schemaOf(Map<String, Object> parameter) {
    return asMap(parameter.get("schema"));
  }

  private static Map<String, Object> schema(String name) {
    return asMap(asMap(asMap(document.get("components")).get("schemas")).get(name));
  }

  private static String propertyRef(String schemaName, String property) {
    return (String) asMap(asMap(schema(schemaName).get("properties")).get(property)).get("$ref");
  }

  private static List<String> componentNames(Class<? extends Record> type) {
    return Arrays.stream(type.getRecordComponents()).map(RecordComponent::getName).toList();
  }

  private static List<String> names(Enum<?>[] values) {
    return Stream.of(values).map(Enum::name).toList();
  }

  private static Object resolve(String ref) {
    Object node = document;
    for (var segment : ref.substring(2).split("/")) {
      if (!(node instanceof Map<?, ?> map)) {
        return null;
      }
      node = map.get(segment);
    }
    return node;
  }

  private static void collectRefs(Object node, List<String> refs) {
    if (node instanceof Map<?, ?> map) {
      map.forEach((key, value) -> {
        if ("$ref".equals(key)) {
          refs.add((String) value);
        } else {
          collectRefs(value, refs);
        }
      });
    } else if (node instanceof List<?> list) {
      list.forEach(item -> collectRefs(item, refs));
    }
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> asMap(Object value) {
    assertThat(value).isInstanceOf(Map.class);
    return (Map<String, Object>) value;
  }

  @SuppressWarnings("unchecked")
  private static List<Object> asList(Object value) {
    assertThat(value).isInstanceOf(List.class);
    return (List<Object>) value;
  }
}
