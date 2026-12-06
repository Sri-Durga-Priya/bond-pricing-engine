package com.yubi.bondengine.e2e;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yubi.bondengine.adapters.in.web.BondWebServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** End-to-end HTTP API and static offline UI verification for the Phase 12 Javalin web server. */
public class WebServerE2eTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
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

  private static HttpResponse<String> get(String path) throws Exception {
    HttpRequest req = HttpRequest.newBuilder().uri(URI.create(baseUrl + path)).GET().build();
    return client.send(req, HttpResponse.BodyHandlers.ofString());
  }

  private static HttpResponse<String> postJson(String path, Object payload) throws Exception {
    String body = MAPPER.writeValueAsString(payload);
    HttpRequest req =
        HttpRequest.newBuilder()
            .uri(URI.create(baseUrl + path))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
    return client.send(req, HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void healthEndpointReturnsOkAndEngineMetadata() throws Exception {
    HttpResponse<String> res = get("/api/health");
    assertEquals(200, res.statusCode());
    JsonNode json = MAPPER.readTree(res.body());
    assertEquals("ok", json.get("status").asText());
    assertEquals("0.1.0", json.get("engineVersion").asText());
    assertNotNull(json.get("javaVersion"));
  }

  @Test
  void staticOfflinePagesAndLocalChartJsAreServedWithoutCdn() throws Exception {
    String[] pages = {
      "/index.html", "/bulk.html", "/curves.html", "/orderbook.html", "/proof.html"
    };
    for (String page : pages) {
      HttpResponse<String> res = get(page);
      assertEquals(200, res.statusCode(), "Expected HTTP 200 for " + page);
      assertFalse(
          res.body().contains("https://cdn.") || res.body().contains("http://cdn."),
          "Static page must not rely on external CDN: " + page);
    }
    String indexBody = get("/index.html").body();
    assertTrue(indexBody.contains("per Rs.100 face"));
    assertTrue(indexBody.contains("Single Pricer"));
    assertTrue(indexBody.contains("price-form"));
    String bulkBody = get("/bulk.html").body();
    assertTrue(bulkBody.contains("per Rs.100 face"));
    assertTrue(bulkBody.contains("Bulk Batch"));
    assertTrue(bulkBody.contains("import-dropzone"));
    assertTrue(bulkBody.contains("import-mapping-tbody"));
    assertTrue(get("/curves.html").body().contains("per Rs.100 face"));
    assertTrue(get("/curves.html").body().contains("Single Pricer"));
    assertTrue(get("/orderbook.html").body().contains("Bulk Batch"));
    assertTrue(get("/proof.html").body().contains("Single Pricer"));
    assertTrue(get("/js/pricer.js").body().contains("fmtPct("));
    assertTrue(get("/js/bulk.js").body().contains("fmtPct("));
    assertTrue(get("/js/curves.js").body().contains("fmtPct("));
    HttpResponse<String> chartRes = get("/vendor/chart.umd.min.js");
    assertEquals(200, chartRes.statusCode());
    assertTrue(chartRes.body().length() > 100_000, "Local Chart.js bundle must be non-empty");
  }

  @Test
  void singlePriceSupportsYieldCurveAndErrorDiagnostics() throws Exception {
    Map<String, Object> yieldReq =
        Map.ofEntries(
            Map.entry("isin", "INE001A01036"),
            Map.entry("issueDate", "2024-01-15"),
            Map.entry("maturityDate", "2029-01-15"),
            Map.entry("faceValue", "1000"),
            Map.entry("couponType", "FIXED"),
            Map.entry("couponRate", "0.0825"),
            Map.entry("frequency", "2"),
            Map.entry("dayCount", "ACT/365"),
            Map.entry("rollConvention", "MODIFIED_FOLLOWING"),
            Map.entry("calendarId", "IN_MUMBAI"),
            Map.entry("stubType", "NONE"),
            Map.entry("currency", "INR"),
            Map.entry("discountCurveId", ""),
            Map.entry("spreadCurveId", ""),
            Map.entry("quoteType", "YIELD"),
            Map.entry("quoteValue", "0.0850"),
            Map.entry("valuationDate", "2026-03-16"),
            Map.entry("settlementLag", 1));

    HttpResponse<String> yieldRes = postJson("/api/price", yieldReq);
    assertEquals(200, yieldRes.statusCode());
    JsonNode yieldJson = MAPPER.readTree(yieldRes.body());
    assertEquals("OK", yieldJson.get("status").asText());
    assertTrue(yieldJson.get("cleanPrice").asDouble() > 90.0);
    assertTrue(yieldJson.get("cashFlows").isArray() && yieldJson.get("cashFlows").size() > 0);

    Map<String, Object> curveReq =
        Map.ofEntries(
            Map.entry("isin", "INE_CURVE_01"),
            Map.entry("issueDate", "2024-01-15"),
            Map.entry("maturityDate", "2029-01-15"),
            Map.entry("faceValue", "1000"),
            Map.entry("couponType", "FIXED"),
            Map.entry("couponRate", "0.0825"),
            Map.entry("frequency", "2"),
            Map.entry("dayCount", "ACT/365"),
            Map.entry("rollConvention", "MODIFIED_FOLLOWING"),
            Map.entry("calendarId", "IN_MUMBAI"),
            Map.entry("stubType", "NONE"),
            Map.entry("currency", "INR"),
            Map.entry("discountCurveId", "INR_GSEC"),
            Map.entry("spreadCurveId", "SPREAD_AAA"),
            Map.entry("quoteType", "CURVE"),
            Map.entry("quoteValue", "0"),
            Map.entry("valuationDate", "2026-03-16"),
            Map.entry("settlementLag", 1));

    HttpResponse<String> curveRes = postJson("/api/price", curveReq);
    assertEquals(200, curveRes.statusCode());
    JsonNode curveJson = MAPPER.readTree(curveRes.body());
    assertEquals("OK", curveJson.get("status").asText());
    assertTrue(curveJson.get("dirtyPrice").asDouble() > 95.0);

    Map<String, Object> invalidReq =
        Map.ofEntries(
            Map.entry("isin", "BAD_BOND"),
            Map.entry("issueDate", "2029-01-15"),
            Map.entry("maturityDate", "2024-01-15"),
            Map.entry("faceValue", "1000"),
            Map.entry("couponType", "FIXED"),
            Map.entry("couponRate", "0.0825"),
            Map.entry("frequency", "2"),
            Map.entry("dayCount", "ACT/365"),
            Map.entry("rollConvention", "MODIFIED_FOLLOWING"),
            Map.entry("calendarId", "IN_MUMBAI"),
            Map.entry("stubType", "NONE"),
            Map.entry("currency", "INR"),
            Map.entry("discountCurveId", ""),
            Map.entry("spreadCurveId", ""),
            Map.entry("quoteType", "YIELD"),
            Map.entry("quoteValue", "0.0850"),
            Map.entry("valuationDate", "2026-03-16"),
            Map.entry("settlementLag", 1));

    HttpResponse<String> errRes = postJson("/api/price", invalidReq);
    assertEquals(200, errRes.statusCode());
    JsonNode errJson = MAPPER.readTree(errRes.body());
    assertEquals("ERR", errJson.get("status").asText());
    assertNotNull(errJson.get("errorCode").asText());
  }

  @Test
  void sampleAndCustomBatchEndpointsReturnManifestAndRows() throws Exception {
    HttpResponse<String> sampleRes = get("/api/batch/sample");
    assertEquals(200, sampleRes.statusCode());
    JsonNode sampleJson = MAPPER.readTree(sampleRes.body());
    assertTrue(sampleJson.get("manifest").get("totalRows").asInt() >= 10);
    assertTrue(sampleJson.get("rows").isArray() && sampleJson.get("rows").size() >= 10);
    assertTrue(sampleJson.get("csvOutput").asText().contains("clean_price"));

    String csv =
        "isin,issue_date,maturity_date,face_value,coupon_type,coupon_rate,frequency,day_count,"
            + "roll_convention,calendar_id,stub_type,currency,discount_curve_id,spread_curve_id,"
            + "quote_type,quote_value\n"
            + "INE001A01036,2024-01-15,2029-01-15,1000,FIXED,0.0825,2,ACT/365,"
            + "MODIFIED_FOLLOWING,IN_MUMBAI,NONE,INR,,,YIELD,0.0850\n";
    HttpResponse<String> customRes =
        postJson(
            "/api/batch", Map.of("csv", csv, "valuationDate", "2026-03-16", "settlementLag", 1));
    assertEquals(200, customRes.statusCode());
    JsonNode customJson = MAPPER.readTree(customRes.body());
    assertEquals(1, customJson.get("manifest").get("totalRows").asInt());
    assertEquals(1, customJson.get("manifest").get("okCount").asInt());
    assertEquals("OK", customJson.get("rows").get(0).get("status").asText());
  }

  @Test
  void curvesEndpointReturnsYieldAndSpreadCurves() throws Exception {
    HttpResponse<String> res = get("/api/curves");
    assertEquals(200, res.statusCode());
    JsonNode json = MAPPER.readTree(res.body());
    assertTrue(json.get("yieldCurves").isArray() && json.get("yieldCurves").size() >= 2);
    assertTrue(json.get("spreadCurves").isArray() && json.get("spreadCurves").size() >= 2);
  }

  @Test
  void orderBookEndpointsHandleSampleAndCrossedBooks() throws Exception {
    HttpResponse<String> listRes = get("/api/orderbooks");
    assertEquals(200, listRes.statusCode());
    JsonNode listJson = MAPPER.readTree(listRes.body());
    assertTrue(listJson.isArray() && listJson.size() >= 2);

    Map<String, Object> crossedReq =
        Map.of(
            "isin",
            "CROSSED_TEST",
            "bids",
            java.util.List.of(Map.of("price", 101.0, "quantity", 500)),
            "asks",
            java.util.List.of(Map.of("price", 100.5, "quantity", 500)));
    HttpResponse<String> crossedRes = postJson("/api/orderbooks/analyze", crossedReq);
    assertEquals(200, crossedRes.statusCode());
    JsonNode crossedJson = MAPPER.readTree(crossedRes.body());
    assertEquals("UNAVAILABLE", crossedJson.get("status").asText());
    assertEquals("CROSSED_BOOK", crossedJson.get("reason").asText());
  }

  @Test
  void proofEndpointReturnsCoveredYearsManifestAndPinnedVersions() throws Exception {
    HttpResponse<String> res = get("/api/proof");
    assertEquals(200, res.statusCode());
    JsonNode json = MAPPER.readTree(res.body());
    assertEquals("0.1.0", json.get("engineVersion").asText());
    assertTrue(json.get("coveredHolidayYears").isArray());
    assertTrue(json.get("sampleManifest").get("outputSha256").asText().length() == 64);
    assertEquals("6.7.0", json.get("pinnedVersions").get("Javalin").asText());
  }

  @Test
  void batchProfilerAndJoinEndpointHandleTradeReportCorrectly() throws Exception {
    StringBuilder trade742 =
        new StringBuilder(
            "ISIN,Security Description,Trade Date,No. of Trades,Total Traded Value (Rs. Lacs),"
                + "Weighted Average Price (Rs.),Last Trade Price (Rs.),"
                + "Weighted Average Yield (YTM) (%),Last Trade Yield (YTM) (%)\n");
    for (int i = 0; i < 742; i++) {
      trade742.append("ine001a01036 ,NCD 8.25%,04-Dec-2026,2,50.0,101.20,101.20,7.75,7.75\n");
    }
    HttpResponse<String> profileRes =
        postJson(
            "/api/batch",
            Map.of("csv", trade742.toString(), "valuationDate", "2026-12-04", "settlementLag", 1));
    assertEquals(200, profileRes.statusCode());
    JsonNode profileJson = MAPPER.readTree(profileRes.body());
    assertEquals("TRADE_REPORT", profileJson.get("profile").get("kind").asText());
    assertEquals(
        "Trade report with 742 rows; no term sheets. Upload a bond master to price.",
        profileJson.get("profile").get("summaryMessage").asText());
    assertTrue(profileJson.get("manifest").isNull());
    assertEquals(0, profileJson.get("rows").size());

    String masterCsv =
        "isin,issue_date,maturity_date,face_value,coupon_type,coupon_rate,frequency,day_count,"
            + "roll_convention,calendar_id,stub_type,currency\n"
            + "INE001A01036,2024-01-15,2029-01-15,1000,FIXED,0.0825,2,ACT/365,"
            + "MODIFIED_FOLLOWING,IN_MUMBAI,NONE,INR\n";
    String smallTradeCsv =
        "ISIN,Security Description,Trade Date,No. of Trades,Total Traded Value (Rs. Lacs),"
            + "Weighted Average Price (Rs.),Last Trade Price (Rs.),"
            + "Weighted Average Yield (YTM) (%),Last Trade Yield (YTM) (%)\n"
            + " ine001a01036  ,NCD 8.25%,04-Dec-2026,2,50.0,101.20,101.20,7.75,7.75\n"
            + "INE000MISSING,NCD X,04-Dec-2026,1,10.0,99.00,99.00,8.10,8.10\n";

    HttpResponse<String> joinRes =
        postJson(
            "/api/batch/join",
            Map.of(
                "masterCsv",
                masterCsv,
                "tradeCsv",
                smallTradeCsv,
                "valuationDate",
                "2026-12-04",
                "overrideValuationDate",
                false,
                "settlementLag",
                1,
                "quoteChoice",
                "WEIGHTED_AVERAGE_YIELD"));
    assertEquals(200, joinRes.statusCode());
    JsonNode joinJson = MAPPER.readTree(joinRes.body());
    assertEquals("OK", joinJson.get("status").asText());
    assertEquals(2, joinJson.get("manifest").get("totalRows").asInt());
    assertEquals(1, joinJson.get("manifest").get("okCount").asInt());
    assertEquals("TRADE_DATE_PLUS_LAG", joinJson.get("manifest").get("datePolicy").asText());
    assertEquals("0.07750000", joinJson.get("rows").get(0).get("ytm").asText());
    assertEquals("NO_BOND_MASTER", joinJson.get("rows").get(1).get("errorCode").asText());
  }

  @Test
  void globalErrorEnvelopeReturnsJsonAcrossNonJson404And413Responses() throws Exception {
    // 1. Raw non-JSON CSV upload to /api/batch returns 400 + application/json + {status, errors}.
    HttpRequest rawCsvReq =
        HttpRequest.newBuilder()
            .uri(URI.create(baseUrl + "/api/batch"))
            .header("Content-Type", "text/csv")
            .POST(HttpRequest.BodyPublishers.ofString("foo,bar\n1,2\n"))
            .build();
    HttpResponse<String> rawCsvRes = client.send(rawCsvReq, HttpResponse.BodyHandlers.ofString());
    assertEquals(400, rawCsvRes.statusCode());
    assertTrue(
        rawCsvRes.headers().firstValue("Content-Type").orElse("").contains("application/json"));
    JsonNode rawCsvErr = MAPPER.readTree(rawCsvRes.body());
    assertEquals("ERR", rawCsvErr.get("status").asText());
    assertTrue(rawCsvErr.get("errors").isArray() && rawCsvErr.get("errors").size() == 1);
    assertEquals("MALFORMED_JSON", rawCsvErr.get("errors").get(0).get("code").asText());

    // 2. Unknown endpoint with application/json Content-Type still returns JSON 404 envelope.
    HttpRequest notFoundReq =
        HttpRequest.newBuilder()
            .uri(URI.create(baseUrl + "/api/does-not-exist"))
            .header("Content-Type", "application/json")
            .GET()
            .build();
    HttpResponse<String> notFoundRes =
        client.send(notFoundReq, HttpResponse.BodyHandlers.ofString());
    assertEquals(404, notFoundRes.statusCode());
    assertTrue(
        notFoundRes.headers().firstValue("Content-Type").orElse("").contains("application/json"));
    JsonNode notFoundJson = MAPPER.readTree(notFoundRes.body());
    assertEquals("ERR", notFoundJson.get("status").asText());
    assertEquals("HTTP_404", notFoundJson.get("errors").get(0).get("code").asText());

    // 3. Multi-megabyte (> 1MB) payload succeeds under default 50 MiB limit, while exceeding a
    // configured cap returns HTTP 413 JSON envelope instead of plain text.
    StringBuilder multiMbCsv =
        new StringBuilder(
            "isin,issue_date,maturity_date,face_value,coupon_type,coupon_rate,frequency,day_count,"
                + "roll_convention,calendar_id,stub_type,currency,quote_type,quote_value\n");
    while (multiMbCsv.length() < 1_150_000) {
      multiMbCsv.append(
          "INE583D07695,2024-01-15,2029-01-15,1000,FIXED,0.0825,2,ACT/365,"
              + "MODIFIED_FOLLOWING,IN_MUMBAI,NONE,INR,YIELD,0.108834\n");
    }
    HttpResponse<String> multiMbRes =
        postJson(
            "/api/import/preview",
            Map.of(
                "content",
                multiMbCsv.toString(),
                "valuationDate",
                "2026-12-04",
                "settlementLag",
                1));
    assertEquals(200, multiMbRes.statusCode());
    assertTrue(MAPPER.readTree(multiMbRes.body()).get("eligibleCount").asInt() > 9_000);

    try (BondWebServer cappedServer =
        new BondWebServer(Path.of("web"), Path.of("data"), 1_000_000L)) {
      int cappedPort = cappedServer.start(0);
      String largeBody = "{\"csv\":\"" + "a".repeat(1_050_000) + "\"}";
      HttpRequest largeReq =
          HttpRequest.newBuilder()
              .uri(URI.create("http://127.0.0.1:" + cappedPort + "/api/batch"))
              .header("Content-Type", "application/json")
              .POST(HttpRequest.BodyPublishers.ofString(largeBody))
              .build();
      HttpResponse<String> largeRes = client.send(largeReq, HttpResponse.BodyHandlers.ofString());
      assertEquals(413, largeRes.statusCode());
      assertTrue(
          largeRes.headers().firstValue("Content-Type").orElse("").contains("application/json"));
      JsonNode largeJson = MAPPER.readTree(largeRes.body());
      assertEquals("ERR", largeJson.get("status").asText());
      assertEquals("PAYLOAD_TOO_LARGE", largeJson.get("errors").get(0).get("code").asText());
    }

    // 4. Blank csv field returns 400 with standard {status, errors} envelope.
    HttpResponse<String> blankRes = postJson("/api/batch", Map.of("csv", "   "));
    assertEquals(400, blankRes.statusCode());
    JsonNode blankJson = MAPPER.readTree(blankRes.body());
    assertEquals("ERR", blankJson.get("status").asText());
    assertEquals("MISSING_FIELD", blankJson.get("errors").get(0).get("code").asText());
    assertEquals("csv", blankJson.get("errors").get(0).get("field").asText());

    // 5. Frontend helper handles non-JSON responses gracefully without throwing "Invalid JSON
    // from".
    HttpResponse<String> appJs = get("/js/app.js");
    assertFalse(appJs.body().contains("Invalid JSON from "));
    assertTrue(appJs.body().contains("Unexpected non-JSON response"));
  }

  @Test
  void flexibleImportPreviewAndExecuteEndpointsEchoConfirmMappingsAndEligibility()
      throws Exception {
    String nestedJson =
        """
        {
          "valuationDate": "2026-12-04",
          "instruments": [
            {
              "security": {"isin": " INE583D07695 "},
              "terms": {
                "issueDate": "2024-01-15",
                "maturityDate": "2029-01-15",
                "faceValue": 1000,
                "couponType": "FIXED",
                "couponRate": 0.0825,
                "frequency": 2,
                "dayCount": "ACT/365",
                "calendarId": "IN_MUMBAI"
              },
              "quote": {"quoteType": "YIELD", "rate": 0.108834}
            },
            {
              "security": {"isin": "INE115A07OF5"},
              "terms": {
                "listingDate": "2024-02-01",
                "maturityDate": "2029-01-15",
                "faceValue": 1000,
                "couponType": "FIXED",
                "couponRate": 0.085
              },
              "quote": {"quoteType": "YIELD", "rate": 0.085}
            }
          ]
        }
        """;

    // Without confirmMappings -> HTTP 400 AMBIGUOUS_MAPPING JSON envelope on 'quote.rate'.
    HttpResponse<String> ambigRes =
        postJson("/api/import/preview", Map.of("content", nestedJson, "settlementLag", 1));
    assertEquals(400, ambigRes.statusCode());
    JsonNode ambigJson = MAPPER.readTree(ambigRes.body());
    assertEquals("ERR", ambigJson.get("status").asText());
    assertEquals("AMBIGUOUS_MAPPING", ambigJson.get("errors").get(0).get("code").asText());

    // With explicit confirmMappings -> preview separates 1 eligible from 1 ineligible.
    HttpResponse<String> previewRes =
        postJson(
            "/api/import/preview",
            Map.of(
                "content",
                nestedJson,
                "settlementLag",
                1,
                "confirmMappings",
                Map.of("instruments.quote.rate", "quote_value")));
    assertEquals(200, previewRes.statusCode());
    JsonNode previewJson = MAPPER.readTree(previewRes.body());
    assertEquals("NESTED_JSON", previewJson.get("detectedFormat").asText());
    assertEquals(1, previewJson.get("explicitSettlementLag").asInt());
    assertEquals(
        "quote_value", previewJson.get("confirmedMappings").get("instruments.quote.rate").asText());
    assertEquals(1, previewJson.get("eligibleCount").asInt());
    assertEquals(1, previewJson.get("ineligibleCount").asInt());
    assertEquals("INE115A07OF5", previewJson.get("ineligible").get(0).get("isin").asText());
    assertEquals("INE115A07OF5", previewJson.get("ineligible").get(0).get("isin").asText());
    assertTrue(previewJson.get("manifest").isNull());

    // Execute prices ONLY eligible bond and writes confirmedMappings to RunManifest.
    HttpResponse<String> runRes =
        postJson(
            "/api/import",
            Map.of(
                "content",
                nestedJson,
                "settlementLag",
                1,
                "confirmMappings",
                Map.of("instruments.quote.rate", "quote_value")));
    assertEquals(200, runRes.statusCode());
    JsonNode runJson = MAPPER.readTree(runRes.body());
    assertEquals(1, runJson.get("pricedRows").size());
    assertEquals("INE583D07695", runJson.get("pricedRows").get(0).get("isin").asText());
    assertEquals(
        "quote_value",
        runJson.get("manifest").get("confirmedMappings").get("instruments.quote.rate").asText());
  }

  @Test
  void importEndpointsReturnJsonErrorEnvelopesForWrongContentTypeEmptyAndMalformedPayloads()
      throws Exception {
    // 1) Wrong Content-Type (text/csv / text/html) to JSON endpoint -> structured 400/500 JSON
    // envelope, never plain text.
    HttpRequest wrongCtReq =
        HttpRequest.newBuilder()
            .uri(URI.create(baseUrl + "/api/import/preview"))
            .header("Content-Type", "text/html")
            .POST(HttpRequest.BodyPublishers.ofString("<html><body>not json</body></html>"))
            .build();
    HttpResponse<String> wrongCtRes = client.send(wrongCtReq, HttpResponse.BodyHandlers.ofString());
    assertTrue(wrongCtRes.statusCode() >= 400);
    assertTrue(wrongCtRes.headers().firstValue("Content-Type").orElse("").contains("json"));
    JsonNode wrongCtJson = MAPPER.readTree(wrongCtRes.body());
    assertEquals("ERR", wrongCtJson.get("status").asText());
    assertFalse(wrongCtJson.get("errors").isEmpty());

    // 2) Empty content -> HTTP 400 JSON error envelope
    HttpResponse<String> emptyRes =
        postJson("/api/import/preview", Map.of("content", "   ", "settlementLag", 1));
    assertEquals(400, emptyRes.statusCode());
    JsonNode emptyJson = MAPPER.readTree(emptyRes.body());
    assertEquals("ERR", emptyJson.get("status").asText());
    assertEquals("MISSING_FIELD", emptyJson.get("errors").get(0).get("code").asText());

    // 3) Malformed JSON inside content field -> HTTP 400 UNSUPPORTED_FORMAT JSON error envelope
    HttpResponse<String> badJsonRes =
        postJson(
            "/api/import", Map.of("content", "{ \"isin\": \"INE583D07695\", ", "settlementLag", 1));
    assertEquals(400, badJsonRes.statusCode());
    JsonNode badJsonNode = MAPPER.readTree(badJsonRes.body());
    assertEquals("ERR", badJsonNode.get("status").asText());
    assertEquals("UNSUPPORTED_FORMAT", badJsonNode.get("errors").get(0).get("code").asText());
  }

  @Test
  void unifiedImportApiExposesMappingConfidenceEvidenceUnitAmbiguityAndSavedReuse()
      throws Exception {
    String csvWithOpaqueAndUnitAmbig =
        """
        col_isin,issue_date,maturity_date,face_value,coupon_type,coupon_rate,frequency,day_count,calendar_id,quote_type,market_yield,valuation_date
        INE583D07695,2024-01-15,2029-01-15,1000,FIXED,0.0825,2,ACT/365,IN_MUMBAI,YIELD,10.8834,2026-12-04
        """;

    // Preview exposes Layer 3 ISIN evidence + unit ambiguity on market_yield without '%' marker.
    HttpResponse<String> ambigRes =
        postJson(
            "/api/import/preview",
            Map.of("content", csvWithOpaqueAndUnitAmbig, "settlementLag", 1));
    assertEquals(400, ambigRes.statusCode());
    JsonNode ambigJson = MAPPER.readTree(ambigRes.body());
    assertFalse(ambigJson.get("priceable").asBoolean());
    assertTrue(ambigJson.get("mappingDetails").isArray());
    boolean sawIsinEvidence = false;
    boolean sawUnitAmbig = false;
    for (JsonNode d : ambigJson.get("mappingDetails")) {
      if ("col_isin".equals(d.get("sourceField").asText())
          && "CONTENT_INFERENCE".equals(d.get("layer").asText())
          && d.get("evidence").asText().contains("pass ISIN checksum")) {
        sawIsinEvidence = true;
      }
      if ("market_yield".equals(d.get("sourceField").asText())
          && d.get("unitAmbiguous").asBoolean()) {
        sawUnitAmbig = true;
      }
    }
    assertTrue(sawIsinEvidence);
    assertTrue(sawUnitAmbig);

    // Confirm unit = PERCENT -> executes cleanly & saves for the same header fingerprint.
    HttpResponse<String> okRes =
        postJson(
            "/api/import",
            Map.of(
                "content",
                csvWithOpaqueAndUnitAmbig,
                "settlementLag",
                1,
                "confirmMappings",
                Map.of("market_yield", "quote_value"),
                "confirmUnits",
                Map.of("market_yield", "PERCENT")));
    assertEquals(200, okRes.statusCode());
    JsonNode okJson = MAPPER.readTree(okRes.body());
    assertTrue(okJson.get("priceable").asBoolean());
    assertEquals("0.10883400", okJson.get("pricedRows").get(0).get("ytm").asText());

    // Subsequent upload with same normalized-header fingerprint reuses saved unit/mapping without
    // overrides.
    String secondBatch =
        """
        col_isin,issue_date,maturity_date,face_value,coupon_type,coupon_rate,frequency,day_count,calendar_id,quote_type,market_yield,valuation_date
        INE115A07OF5,2024-02-01,2029-02-01,1000,FIXED,0.0850,2,ACT/365,IN_MUMBAI,YIELD,8.5,2026-12-04
        """;
    HttpResponse<String> reusedRes =
        postJson("/api/import", Map.of("content", secondBatch, "settlementLag", 1));
    assertEquals(200, reusedRes.statusCode());
    JsonNode reusedJson = MAPPER.readTree(reusedRes.body());
    assertTrue(reusedJson.get("usedSavedMappings").asBoolean());
    assertEquals("0.08500000", reusedJson.get("pricedRows").get(0).get("ytm").asText());
  }

  @Test
  void masterOnlyUploadReportsEveryRowIneligibleAndUiControlsUnitDropdownAndErrors()
      throws Exception {
    String masterOnlyCsv =
        """
        ISIN,Company Name,Face Value,Total Bonds,Listing Date,Maturity Date,Next Interest Payment Date
        INE583D07695,TEST CORP A,1000,50000,03-Jul-2024,15-Jan-2029,15-Jan-2027
        INE115A07OF5,TEST CORP B,1000,25000,27-Sep-2023,01-Feb-2029,01-Feb-2027
        INE033L07IY0,TEST CORP C,1000,10000,25-Sep-2025,01-Mar-2030,01-Mar-2027
        """;

    HttpResponse<String> previewRes =
        postJson(
            "/api/import/preview",
            Map.of("content", masterOnlyCsv, "valuationDate", "2026-12-04", "settlementLag", 1));
    assertEquals(200, previewRes.statusCode());
    JsonNode json = MAPPER.readTree(previewRes.body());
    assertFalse(json.get("priceable").asBoolean());
    assertEquals(3, json.get("dataRowsRead").asInt());
    assertEquals(0, json.get("eligibleCount").asInt());
    assertEquals(3, json.get("ineligibleCount").asInt());
    assertEquals(3, json.get("ineligible").size());
    assertFalse(json.get("fieldMappings").has("Next Interest Payment Date"));
    assertEquals("INE583D07695", json.get("ineligible").get(0).get("isin").asText());
    assertTrue(
        json.get("mappingDetails")
            .get(6)
            .get("evidence")
            .asText()
            .contains("never mapped to issue_date"));

    // Verify UI assets guard Unit dropdown to rate/yield/price targets and clear counts on errors.
    String bulkJs = get("/js/bulk.js").body();
    assertTrue(bulkJs.contains("RATE_YIELD_PRICE_TARGETS"));
    assertTrue(bulkJs.contains("shouldShowUnitDropdown"));
    assertTrue(bulkJs.contains("clearImportDisplayOnFatalError"));
    assertTrue(bulkJs.contains("evidence-cell"));
  }
}
