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
    assertTrue(get("/index.html").body().contains("per Rs.100 face"));
    assertTrue(get("/bulk.html").body().contains("per Rs.100 face"));
    assertTrue(get("/curves.html").body().contains("per Rs.100 face"));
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
}
