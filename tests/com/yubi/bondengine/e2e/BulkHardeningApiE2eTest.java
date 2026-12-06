package com.yubi.bondengine.e2e;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yubi.bondengine.adapters.in.web.BondWebServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Item 7 fixture-driven HTTP API & UI hardening verification against {@code
 * tests/resources/hardening/item7_api_master_only.csv}.
 */
public class BulkHardeningApiE2eTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Path FIXTURE =
      Path.of("tests", "resources", "hardening", "item7_api_master_only.csv");

  private static BondWebServer server;
  private static HttpClient client;
  private static String baseUrl;

  @BeforeAll
  static void startServer() throws Exception {
    server = new BondWebServer(Path.of("web"), Path.of("data"));
    int port = server.start(0);
    baseUrl = "http://127.0.0.1:" + port;
    client = HttpClient.newHttpClient();
  }

  @AfterAll
  static void stopServer() {
    if (server != null) {
      server.close();
    }
  }

  private HttpResponse<String> postJson(String path, Object body) throws Exception {
    HttpRequest req =
        HttpRequest.newBuilder()
            .uri(URI.create(baseUrl + path))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body)))
            .build();
    return client.send(req, HttpResponse.BodyHandlers.ofString());
  }

  private HttpResponse<String> get(String path) throws Exception {
    HttpRequest req = HttpRequest.newBuilder().uri(URI.create(baseUrl + path)).GET().build();
    return client.send(req, HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void item7AllApiEndpointsReturnUnifiedJsonEnvelopeNoHtmlErrorPagesAndUiHandlesFailures()
      throws Exception {
    // 1. Success responses on object endpoints consistently expose {status, errors}.
    for (String okPath : List.of("/api/health", "/api/batch/sample", "/api/curves", "/api/proof")) {
      HttpResponse<String> res = get(okPath);
      assertEquals(200, res.statusCode(), "Expected HTTP 200 on " + okPath);
      JsonNode json = MAPPER.readTree(res.body());
      assertTrue(json.has("status"), "Missing status on " + okPath);
      assertTrue(json.has("errors") && json.get("errors").isArray(), "Missing errors on " + okPath);
    }

    // 2. Fixture upload failing validation on /api/batch and /api/import returns JSON envelope.
    String csvFixture = Files.readString(FIXTURE, StandardCharsets.UTF_8);
    HttpResponse<String> batchRes = postJson("/api/batch", Map.of("csv", csvFixture));
    JsonNode batchJson = MAPPER.readTree(batchRes.body());
    assertEquals("ERR", batchJson.get("status").asText());
    assertTrue(batchJson.get("errors").isArray() && !batchJson.get("errors").isEmpty());

    HttpResponse<String> headerOnlyRes =
        postJson(
            "/api/batch",
            Map.of("csv", "isin,issue_date,maturity_date,face_value,coupon_rate,day_count\n"));
    assertEquals(400, headerOnlyRes.statusCode());
    JsonNode headerOnlyJson = MAPPER.readTree(headerOnlyRes.body());
    assertEquals("ERR", headerOnlyJson.get("status").asText());
    assertTrue(headerOnlyJson.get("errors").get(0).get("message").asText().contains("0 rows read"));

    HttpResponse<String> importMasterOnlyRes =
        postJson("/api/import", Map.of("content", csvFixture, "settlementLag", 1));
    assertEquals(200, importMasterOnlyRes.statusCode());
    JsonNode importMasterOnlyJson = MAPPER.readTree(importMasterOnlyRes.body());
    assertEquals("OK", importMasterOnlyJson.get("status").asText());
    assertTrue(importMasterOnlyJson.has("errors") && importMasterOnlyJson.get("errors").isArray());
    assertFalse(importMasterOnlyJson.get("priceable").asBoolean());
    assertEquals(0, importMasterOnlyJson.get("eligibleCount").asInt());
    assertEquals(1, importMasterOnlyJson.get("ineligibleCount").asInt());

    HttpResponse<String> importErrRes =
        postJson("/api/import", Map.of("content", "isin,isin\nA,B\n", "settlementLag", 1));
    assertEquals(400, importErrRes.statusCode());
    JsonNode importErrJson = MAPPER.readTree(importErrRes.body());
    assertEquals("ERR", importErrJson.get("status").asText());
    assertTrue(importErrJson.get("errors").isArray() && !importErrJson.get("errors").isEmpty());

    // 3. HTTP error paths (404 GET without Accept: application/json, 405 wrong method, bad JSON)
    // NEVER return HTML error pages.
    for (HttpResponse<String> errRes :
        List.of(
            get("/api/nonexistent-endpoint"),
            client.send(
                HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/api/health"))
                    .POST(HttpRequest.BodyPublishers.ofString("{}"))
                    .build(),
                HttpResponse.BodyHandlers.ofString()),
            client.send(
                HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/api/price"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{broken"))
                    .build(),
                HttpResponse.BodyHandlers.ofString()))) {
      assertTrue(errRes.statusCode() >= 400);
      assertFalse(
          errRes.body().toLowerCase().contains("<html"), "Must never return HTML error page");
      assertTrue(
          errRes.headers().firstValue("Content-Type").orElse("").contains("application/json"));
      JsonNode node = MAPPER.readTree(errRes.body());
      assertEquals("ERR", node.get("status").asText());
      assertTrue(node.get("errors").isArray() && !node.get("errors").isEmpty());
    }

    // 4. UI scripts catch failures on interactive actions cleanly.
    assertTrue(get("/js/orderbook.js").body().contains("catch (err)"));
    assertTrue(get("/js/curves.js").body().contains("showBanner(statusEl, \"err\""));
  }
}
