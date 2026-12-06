package com.yubi.bondengine.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yubi.bondengine.adapters.in.InputFormatDetector.DetectedFormat;
import com.yubi.bondengine.adapters.out.csv.ColumnMapper;
import com.yubi.bondengine.adapters.out.csv.CsvHolidayCalendarLoader;
import com.yubi.bondengine.adapters.out.memory.InMemoryHolidayCalendarRepository;
import com.yubi.bondengine.application.FlexibleImportService;
import com.yubi.bondengine.application.FlexibleImportService.ImportConfig;
import com.yubi.bondengine.application.FlexibleImportService.ImportOutcome;
import com.yubi.bondengine.application.FlexibleImportService.PricedImportedRow;
import com.yubi.bondengine.application.JoinedBatchService.QuoteChoice;
import com.yubi.bondengine.application.PricingService;
import com.yubi.bondengine.application.ScheduleCache;
import com.yubi.bondengine.domain.dates.HolidayCalendar;
import com.yubi.bondengine.domain.model.CanonicalBond;
import com.yubi.bondengine.domain.model.ErrorCode;
import com.yubi.bondengine.domain.model.ValidationError;
import com.yubi.bondengine.domain.pricing.Pricer;
import com.yubi.bondengine.domain.schedule.ScheduleGenerator;
import com.yubi.bondengine.domain.validation.BondValidator;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Step 7 comprehensive fixture suite covering 3 JSON schemas, nested JSON, 2 CSV header sets, NSE
 * trade sheet, missing fields, invalid dates, ISIN checks, duplicate ISINs, malformed inputs, empty
 * files, and wrong content types.
 */
class FlexibleImportFixturesTest {

  private static final Path FIXTURE_DIR = Path.of("tests", "fixtures", "import");

  private static FlexibleImportService createService() throws IOException {
    HolidayCalendar cal =
        new CsvHolidayCalendarLoader()
            .load("IN_MUMBAI", Path.of("data", "sample", "holidays_IN_MUMBAI.csv"));
    InMemoryHolidayCalendarRepository repo = new InMemoryHolidayCalendarRepository();
    repo.save(cal);
    PricingService pricing =
        new PricingService(
            repo, new BondValidator(), new Pricer(new ScheduleCache(new ScheduleGenerator())));
    return new FlexibleImportService(pricing, cal, new ColumnMapper());
  }

  private static String readFixture(String name) throws IOException {
    return Files.readString(FIXTURE_DIR.resolve(name), StandardCharsets.UTF_8);
  }

  @Test
  void importsThreeStructurallyDifferentJsonSchemasConsistently(@TempDir Path dir)
      throws IOException {
    FlexibleImportService svc = createService();

    // 1) Flat JSON object
    ImportOutcome objOutcome =
        svc.execute(
            new ImportConfig(
                readFixture("schema1_flat_object.json"),
                null,
                "schema1_flat_object.json",
                null,
                "IN_MUMBAI",
                null,
                false,
                1,
                QuoteChoice.WEIGHTED_AVERAGE_YIELD,
                Map.of(),
                Map.of(),
                false,
                null,
                null));
    assertEquals("OK", objOutcome.status());
    assertEquals(DetectedFormat.JSON_OBJECT.name(), objOutcome.importResult().detectedFormat());
    assertEquals(1, objOutcome.importResult().eligible().size());
    assertEquals(0, objOutcome.importResult().ineligible().size());
    assertEquals(1, objOutcome.pricedRows().size());
    PricedImportedRow row1 = objOutcome.pricedRows().get(0);
    assertEquals("INE583D07695", row1.isin());
    assertEquals("2026-12-04", row1.valuationDate());
    assertEquals("2026-12-07", row1.settlementDate());
    assertEquals("0.10883400", row1.ytm());

    // 2) JSON array with camelCase + HTML entity header + percent yield + dd-MMM-yy date
    ImportOutcome arrOutcome =
        svc.execute(
            new ImportConfig(
                readFixture("schema2_camel_array.json"),
                null,
                "schema2_camel_array.json",
                null,
                "IN_MUMBAI",
                null,
                false,
                1,
                QuoteChoice.WEIGHTED_AVERAGE_YIELD,
                Map.of(),
                Map.of(),
                false,
                null,
                null));
    assertEquals("OK", arrOutcome.status());
    assertEquals(DetectedFormat.JSON_ARRAY.name(), arrOutcome.importResult().detectedFormat());
    assertEquals(2, arrOutcome.importResult().eligible().size());
    assertEquals(0, arrOutcome.importResult().ineligible().size());
    assertEquals(row1.cleanPrice(), arrOutcome.pricedRows().get(0).cleanPrice());

    // 3) Nested JSON portfolio -> blocked without confirmMappings, succeeds with confirmMappings
    String nested = readFixture("schema3_nested_portfolio.json");
    ImportOutcome blockedNested =
        svc.execute(
            new ImportConfig(
                nested,
                null,
                "schema3_nested_portfolio.json",
                null,
                "IN_MUMBAI",
                null,
                false,
                1,
                QuoteChoice.WEIGHTED_AVERAGE_YIELD,
                Map.of(),
                Map.of(),
                true,
                null,
                null));
    assertEquals("ERR", blockedNested.status());
    assertEquals(
        ErrorCode.AMBIGUOUS_MAPPING, blockedNested.importResult().schemaErrors().get(0).code());

    Path nestedMan = dir.resolve("nested_manifest.json");
    ImportOutcome okNested =
        svc.execute(
            new ImportConfig(
                nested,
                null,
                "schema3_nested_portfolio.json",
                null,
                "IN_MUMBAI",
                null,
                false,
                1,
                QuoteChoice.WEIGHTED_AVERAGE_YIELD,
                Map.of("instruments.quote.rate", "quote_value"),
                Map.of(),
                false,
                dir.resolve("nested_out.csv"),
                nestedMan));
    assertEquals("OK", okNested.status());
    assertEquals(DetectedFormat.NESTED_JSON.name(), okNested.importResult().detectedFormat());
    assertEquals(1, okNested.importResult().eligible().size());
    assertEquals(1, okNested.importResult().ineligible().size());
    CanonicalBond inelig = okNested.importResult().ineligible().get(0);
    assertTrue(inelig.missingFields().contains("issueDate"));
    assertTrue(inelig.missingFields().contains("frequency"));
    assertTrue(inelig.missingFields().contains("dayCount"));
    assertEquals(row1.cleanPrice(), okNested.pricedRows().get(0).cleanPrice());
    assertNotNull(okNested.manifest());
    assertEquals(
        Map.of("instruments.quote.rate", "quote_value"), okNested.manifest().confirmedMappings());
  }

  @Test
  void importsTwoDistinctCsvHeaderSetsJoinedAgainstNseTradeSheet() throws IOException {
    FlexibleImportService svc = createService();
    String tradeCsv = readFixture("trade_sheet_cbm_trd.csv");

    ImportOutcome snakeOutcome =
        svc.execute(
            new ImportConfig(
                readFixture("master_snake_case.csv"),
                tradeCsv,
                "master_snake_case.csv",
                "trade_sheet_cbm_trd.csv",
                "IN_MUMBAI",
                null,
                false,
                1,
                QuoteChoice.WEIGHTED_AVERAGE_YIELD,
                Map.of(),
                Map.of(),
                false,
                null,
                null));

    ImportOutcome vendorOutcome =
        svc.execute(
            new ImportConfig(
                readFixture("master_vendor_aliases.csv"),
                tradeCsv,
                "master_vendor_aliases.csv",
                "trade_sheet_cbm_trd.csv",
                "IN_MUMBAI",
                null,
                false,
                1,
                QuoteChoice.WEIGHTED_AVERAGE_YIELD,
                Map.of(),
                Map.of(),
                false,
                null,
                null));

    assertEquals("OK", snakeOutcome.status());
    assertEquals("OK", vendorOutcome.status());
    assertEquals("GENERIC_CSV+TRADE_SHEET_CSV", snakeOutcome.importResult().detectedFormat());
    assertEquals("GENERIC_CSV+TRADE_SHEET_CSV", vendorOutcome.importResult().detectedFormat());
    assertEquals(3, snakeOutcome.pricedRows().size());
    assertEquals(3, vendorOutcome.pricedRows().size());

    for (int i = 0; i < 3; i++) {
      assertEquals(
          snakeOutcome.pricedRows().get(i).cleanPrice(),
          vendorOutcome.pricedRows().get(i).cleanPrice());
      assertEquals(snakeOutcome.pricedRows().get(i).ytm(), vendorOutcome.pricedRows().get(i).ytm());
      assertFalse(snakeOutcome.pricedRows().get(i).impliedPriceFromYield().isEmpty());
      assertFalse(snakeOutcome.pricedRows().get(i).reportedWeightedPrice().isEmpty());
      assertFalse(snakeOutcome.pricedRows().get(i).priceDiff().isEmpty());
    }
  }

  @Test
  void isolatesMissingFieldsInvalidDatesIsinErrorsAndDuplicateIsins() throws IOException {
    FlexibleImportService svc = createService();

    // Missing fields + invalid dates + ISIN shape/checksum errors in single batch
    ImportOutcome mixedOutcome =
        svc.execute(
            new ImportConfig(
                readFixture("edge_missing_and_bad_dates.csv"),
                null,
                "edge_missing_and_bad_dates.csv",
                null,
                "IN_MUMBAI",
                LocalDate.of(2026, 12, 4),
                false,
                1,
                QuoteChoice.WEIGHTED_AVERAGE_YIELD,
                Map.of(),
                Map.of(),
                false,
                null,
                null));
    assertEquals("OK", mixedOutcome.status());
    assertEquals(1, mixedOutcome.importResult().eligible().size());
    assertEquals(4, mixedOutcome.importResult().ineligible().size());
    assertEquals(1, mixedOutcome.pricedRows().size());

    List<CanonicalBond> badRows = mixedOutcome.importResult().ineligible();
    // Row 2: listingDate present does NOT fabricate issueDate
    assertTrue(badRows.get(0).missingFields().contains("issueDate"));
    assertTrue(badRows.get(0).missingFields().contains("frequency"));
    assertTrue(badRows.get(0).missingFields().contains("dayCount"));
    // Row 3: invalid dates
    assertTrue(badRows.get(1).errors().stream().anyMatch(e -> e.code() == ErrorCode.BAD_DATE));
    // Row 4: valid ISIN shape, wrong check digit
    assertTrue(
        badRows.get(2).errors().stream()
            .anyMatch(e -> e.code() == ErrorCode.INVALID_ISIN_CHECKSUM));
    // Row 5: invalid ISIN shape
    assertTrue(
        badRows.get(3).errors().stream().anyMatch(e -> e.code() == ErrorCode.INVALID_ISIN_FORMAT));

    // Duplicate ISINs in two-source join: identical duplicate accepted, conflicting rejected
    ImportOutcome dupOutcome =
        svc.execute(
            new ImportConfig(
                readFixture("edge_duplicate_isins.csv"),
                readFixture("trade_sheet_cbm_trd.csv"),
                "edge_duplicate_isins.csv",
                "trade_sheet_cbm_trd.csv",
                "IN_MUMBAI",
                null,
                false,
                1,
                QuoteChoice.WEIGHTED_AVERAGE_YIELD,
                Map.of(),
                Map.of(),
                false,
                null,
                null));
    assertEquals("OK", dupOutcome.status());
    assertEquals(1, dupOutcome.pricedRows().size());
    assertEquals("INE583D07695", dupOutcome.pricedRows().get(0).isin());
    assertTrue(dupOutcome.importResult().unmatchedObservationIsins().contains("INE033L07IY0"));
    List<ValidationError> dupErrors =
        dupOutcome.importResult().ineligible().stream().flatMap(b -> b.errors().stream()).toList();
    assertTrue(dupErrors.stream().anyMatch(e -> e.code() == ErrorCode.DUPLICATE_BOND_MASTER));
    assertTrue(dupErrors.stream().anyMatch(e -> e.code() == ErrorCode.NO_BOND_MASTER));
  }

  @Test
  void rejectsMalformedJsonMalformedCsvEmptyFileHtmlAndUnknownCsvCleanly() throws IOException {
    FlexibleImportService svc = createService();

    for (String badFixture :
        List.of(
            "edge_malformed.json",
            "edge_malformed.csv",
            "edge_empty.csv",
            "edge_wrong_content_html.html",
            "edge_unknown_schema.csv")) {
      ImportOutcome res =
          svc.execute(
              new ImportConfig(
                  readFixture(badFixture),
                  null,
                  badFixture,
                  null,
                  "IN_MUMBAI",
                  LocalDate.of(2026, 12, 4),
                  false,
                  1,
                  QuoteChoice.WEIGHTED_AVERAGE_YIELD,
                  Map.of(),
                  Map.of(),
                  true,
                  null,
                  null));
      assertEquals("ERR", res.status(), "Expected ERR for " + badFixture);
      assertFalse(
          res.importResult().schemaErrors().isEmpty(), "Expected schemaError for " + badFixture);
      assertTrue(res.pricedRows().isEmpty(), "Expected 0 pricedRows for " + badFixture);
    }

    // Trade-sheet CSV uploaded alone without bond master -> single NO_BOND_MASTER summary error
    ImportOutcome lonelyTradeSheet =
        svc.execute(
            new ImportConfig(
                readFixture("trade_sheet_cbm_trd.csv"),
                null,
                "trade_sheet_cbm_trd.csv",
                null,
                "IN_MUMBAI",
                LocalDate.of(2026, 12, 4),
                false,
                1,
                QuoteChoice.WEIGHTED_AVERAGE_YIELD,
                Map.of(),
                Map.of(),
                true,
                null,
                null));
    assertEquals("ERR", lonelyTradeSheet.status());
    assertEquals(
        ErrorCode.NO_BOND_MASTER, lonelyTradeSheet.importResult().schemaErrors().get(0).code());
  }
}
