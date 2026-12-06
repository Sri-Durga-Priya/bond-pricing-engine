package com.yubi.bondengine.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yubi.bondengine.adapters.out.csv.AliasMappingResolver.FieldMappingDetail;
import com.yubi.bondengine.adapters.out.csv.AliasMappingResolver.MappingLayer;
import com.yubi.bondengine.adapters.out.csv.ColumnMapper;
import com.yubi.bondengine.adapters.out.csv.ColumnMapper.QuoteUnit;
import com.yubi.bondengine.adapters.out.csv.CsvHolidayCalendarLoader;
import com.yubi.bondengine.adapters.out.json.SavedMappingStore;
import com.yubi.bondengine.adapters.out.memory.InMemoryHolidayCalendarRepository;
import com.yubi.bondengine.application.FlexibleImportService;
import com.yubi.bondengine.application.FlexibleImportService.ImportConfig;
import com.yubi.bondengine.application.FlexibleImportService.ImportOutcome;
import com.yubi.bondengine.application.FlexibleImportService.PricedImportedRow;
import com.yubi.bondengine.application.JoinedBatchService.QuoteChoice;
import com.yubi.bondengine.application.PricingService;
import com.yubi.bondengine.application.ScheduleCache;
import com.yubi.bondengine.domain.dates.HolidayCalendar;
import com.yubi.bondengine.domain.model.ErrorCode;
import com.yubi.bondengine.domain.pricing.Pricer;
import com.yubi.bondengine.domain.schedule.ScheduleGenerator;
import com.yubi.bondengine.domain.validation.BondValidator;
import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for the 4-layer mapping engine (exact alias, fuzzy header token overlap, content inference
 * with evidence, saved mappings by header fingerprint), unit ambiguity, and non-priceable files.
 */
class FourLayerMappingEngineTest {

  private static FlexibleImportService createService(Path storePath) throws IOException {
    HolidayCalendar cal =
        new CsvHolidayCalendarLoader()
            .load("IN_MUMBAI", Path.of("data", "sample", "holidays_IN_MUMBAI.csv"));
    InMemoryHolidayCalendarRepository repo = new InMemoryHolidayCalendarRepository();
    repo.save(cal);
    PricingService pricing =
        new PricingService(
            repo, new BondValidator(), new Pricer(new ScheduleCache(new ScheduleGenerator())));
    return new FlexibleImportService(
        pricing,
        cal,
        new ColumnMapper(),
        storePath == null ? new SavedMappingStore() : new SavedMappingStore(storePath));
  }

  @Test
  void sameDataUnderFiveDifferentHeaderSpellingsProducesIdenticalPricedResults()
      throws IOException {
    FlexibleImportService svc = createService(null);

    List<String> csvVariants =
        List.of(
            // 1) Canonical snake_case
            """
            isin,issue_date,maturity_date,face_value,coupon_type,coupon_rate,frequency,day_count,calendar_id,quote_type,quote_value,valuation_date
            INE583D07695,2024-01-15,2029-01-15,1000,FIXED,0.0825,2,ACT/365,IN_MUMBAI,YIELD,0.108834,2026-12-04
            """,
            // 2) camelCase
            """
            isin,issueDate,maturityDate,faceValue,couponType,couponRate,frequency,dayCount,calendarId,quoteType,quoteValue,valuationDate
            INE583D07695,2024-01-15,2029-01-15,1000,FIXED,0.0825,2,ACT/365,IN_MUMBAI,YIELD,0.108834,2026-12-04
            """,
            // 3) Vendor/NSE aliases with % yield and dd-MMM-yy date
            """
            Security ID,Date of Allotment,Redemption Date,Par Value,Coupon Type,Interest Rate,Pay Frequency,Day Count Convention,Calendar,Quote Type,Weighted Average Yield (YTM) (%),Trade Date
            INE583D07695,15-Jan-2024,15-Jan-2029,1000,FIXED,0.0825,2,ACT/365,IN_MUMBAI,YIELD,10.8834,04-Dec-26
            """,
            // 4) HTML entities + spaced words
            """
            Bond&nbsp;Id,Issue&nbsp;Date,Maturity&nbsp;Date,Face&amp;Amount,Coupon&nbsp;Type,Coupon&nbsp;Rate,Payments&nbsp;Per&nbsp;Year,Day&nbsp;Count,Calendar&nbsp;Id,Quote&nbsp;Type,Market&nbsp;Yield,Trade&nbsp;Date
            INE583D07695,2024-01-15,2029-01-15,1000,FIXED,0.0825,2,ACT/365,IN_MUMBAI,YIELD,0.108834,2026-12-04
            """,
            // 5) Layer 2 fuzzy header token overlap (plus % coupon rate & % quote yield)
            """
            Security ISIN Code,Bond Issue Date,NCD Maturity Date,Nominal Face Value,Bond Coupon Type,Bond Coupon Rate (%),Coupon Pay Frequency,Accrual Day Count,Holiday Calendar Id,Bond Quote Type,Market Quote Yield (%),Valuation Date
            INE583D07695,2024-01-15,2029-01-15,1000,FIXED,8.25,2,ACT/365,IN_MUMBAI,YIELD,10.8834,2026-12-04
            """);

    PricedImportedRow baseline = null;
    for (int i = 0; i < csvVariants.size(); i++) {
      ImportOutcome out =
          svc.execute(
              new ImportConfig(
                  csvVariants.get(i),
                  null,
                  "variant_" + (i + 1) + ".csv",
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
      assertEquals("OK", out.status(), "Variant " + (i + 1) + " failed: " + out.summaryMessage());
      assertTrue(out.priceable());
      assertEquals(1, out.pricedRows().size());
      PricedImportedRow row = out.pricedRows().get(0);
      if (baseline == null) {
        baseline = row;
      } else {
        assertEquals(
            baseline.cleanPrice(), row.cleanPrice(), "Clean mismatch on variant " + (i + 1));
        assertEquals(
            baseline.dirtyPrice(), row.dirtyPrice(), "Dirty mismatch on variant " + (i + 1));
        assertEquals(baseline.accrued(), row.accrued(), "Accrued mismatch on variant " + (i + 1));
        assertEquals(baseline.ytm(), row.ytm(), "YTM mismatch on variant " + (i + 1));
        assertEquals(baseline.dv01(), row.dv01(), "DV01 mismatch on variant " + (i + 1));
      }
      if (i == 4) {
        assertTrue(
            out.mappingDetails().stream()
                .anyMatch(d ->
                    d.layer() == MappingLayer.FUZZY_HEADER && "HIGH".equals(d.confidenceBadge())),
            "Variant 5 should use Layer 2 fuzzy header matching with HIGH confidence");
      }
    }
  }

  @Test
  void mapsGenericCol1Col2HeadersByContentInferenceAndShowsEvidenceNeverAutoInferringTerms()
      throws IOException {
    FlexibleImportService svc = createService(null);

    String genericHeadersCsv =
        """
        col1,col2,col3,col4,col5,col6,col7,col8,col9,col10,col11
        INE583D07695,2024-01-15,2029-01-15,1000,FIXED,0.0825,2,ACT/365,IN_MUMBAI,YIELD,0.108834
        INE115A07OF5,2024-02-01,2029-02-01,1000,FIXED,0.0850,2,ACT/365,IN_MUMBAI,YIELD,0.085000
        """;

    // Without confirmation: col1 (ISIN checksum) & col9 (IN_MUMBAI) auto-map with HIGH confidence,
    // while date shapes / {1,2,4,12} / day-count text / percent-like numbers produce evidence and
    // require explicit user confirmation (never silently inferred).
    ImportOutcome preview =
        svc.execute(
            new ImportConfig(
                genericHeadersCsv,
                null,
                "opaque_cols.csv",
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
    assertEquals("ERR", preview.status());
    assertFalse(preview.priceable());
    assertTrue(
        preview.importResult().schemaErrors().stream()
            .anyMatch(e -> e.code() == ErrorCode.AMBIGUOUS_MAPPING));

    FieldMappingDetail col1 =
        preview.mappingDetails().stream()
            .filter(d -> "col1".equals(d.sourceField()))
            .findFirst()
            .orElseThrow();
    assertEquals("isin", col1.canonicalTarget());
    assertEquals(MappingLayer.CONTENT_INFERENCE, col1.layer());
    assertEquals("HIGH", col1.confidenceBadge());
    assertTrue(col1.evidence().contains("pass ISIN checksum"));

    FieldMappingDetail col7 =
        preview.mappingDetails().stream()
            .filter(d -> "col7".equals(d.sourceField()))
            .findFirst()
            .orElseThrow();
    assertNull(col7.canonicalTarget());
    assertTrue(col7.requiresConfirmation());
    assertTrue(col7.evidence().contains("{1,2,4,12}"));

    FieldMappingDetail col8 =
        preview.mappingDetails().stream()
            .filter(d -> "col8".equals(d.sourceField()))
            .findFirst()
            .orElseThrow();
    assertNull(col8.canonicalTarget());
    assertTrue(col8.requiresConfirmation());
    assertTrue(col8.evidence().contains("day-count text"));

    FieldMappingDetail col9 =
        preview.mappingDetails().stream()
            .filter(d -> "col9".equals(d.sourceField()))
            .findFirst()
            .orElseThrow();
    assertEquals("calendar_id", col9.canonicalTarget());
    assertEquals(MappingLayer.CONTENT_INFERENCE, col9.layer());

    // Confirming opaque column mappings allows accurate pricing.
    ImportOutcome confirmed =
        svc.execute(
            new ImportConfig(
                genericHeadersCsv,
                null,
                "opaque_cols.csv",
                null,
                "IN_MUMBAI",
                LocalDate.of(2026, 12, 4),
                false,
                1,
                QuoteChoice.WEIGHTED_AVERAGE_YIELD,
                Map.of(
                    "col2", "issue_date",
                    "col3", "maturity_date",
                    "col4", "face_value",
                    "col5", "coupon_type",
                    "col6", "coupon_rate",
                    "col7", "frequency",
                    "col8", "day_count",
                    "col10", "quote_type",
                    "col11", "quote_value"),
                Map.of(),
                false,
                null,
                null));
    assertEquals("OK", confirmed.status());
    assertTrue(confirmed.priceable());
    assertEquals(2, confirmed.pricedRows().size());
    assertEquals("INE583D07695", confirmed.pricedRows().get(0).isin());
  }

  @Test
  void detectsAmbiguousPairUnitAmbiguityAndReusesSavedMappingsAcrossUploads(@TempDir Path dir)
      throws IOException {
    Path storePath = dir.resolve("saved_mappings.json");
    FlexibleImportService svc1 = createService(storePath);

    // 1) Ambiguous pair ("bond rate" fuzzy-collides on 'rate' + unit ambiguity on
    // 'market_yield'=10.8834)
    String unitAmbiguousCsv =
        """
        isin,issue_date,maturity_date,face_value,coupon_type,coupon_rate,frequency,day_count,calendar_id,quote_type,market_yield,valuation_date
        INE583D07695,2024-01-15,2029-01-15,1000,FIXED,0.0825,2,ACT/365,IN_MUMBAI,YIELD,10.8834,2026-12-04
        """;
    ImportOutcome unitBlocked =
        svc1.execute(
            new ImportConfig(
                unitAmbiguousCsv,
                null,
                "unit_ambig.csv",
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
    assertEquals("ERR", unitBlocked.status());
    assertEquals(
        ErrorCode.AMBIGUOUS_MAPPING, unitBlocked.importResult().schemaErrors().get(0).code());
    assertTrue(
        unitBlocked.mappingDetails().stream()
            .anyMatch(d -> "market_yield".equals(d.sourceField()) && d.unitAmbiguous()));

    // Confirm unit = PERCENT (also tests Layer 4 persistence)
    Path manifest1 = dir.resolve("run1_manifest.json");
    ImportOutcome confirmedRun =
        svc1.execute(
            new ImportConfig(
                unitAmbiguousCsv,
                null,
                "unit_ambig.csv",
                null,
                "IN_MUMBAI",
                null,
                false,
                1,
                QuoteChoice.WEIGHTED_AVERAGE_YIELD,
                Map.of("market_yield", "quote_value"),
                Map.of(),
                Map.of("market_yield", QuoteUnit.PERCENT),
                Map.of(),
                false,
                null,
                manifest1));
    assertEquals("OK", confirmedRun.status());
    assertEquals("0.10883400", confirmedRun.pricedRows().get(0).ytm());

    // 2) Re-upload with same header fingerprint on a fresh service instance WITHOUT passing confirm
    // maps
    FlexibleImportService svc2 = createService(storePath);
    String secondUploadSameHeaders =
        """
        isin,issue_date,maturity_date,face_value,coupon_type,coupon_rate,frequency,day_count,calendar_id,quote_type,market_yield,valuation_date
        INE115A07OF5,2024-02-01,2029-02-01,1000,FIXED,0.0850,2,ACT/365,IN_MUMBAI,YIELD,8.5,2026-12-04
        """;
    ImportOutcome reused =
        svc2.execute(
            new ImportConfig(
                secondUploadSameHeaders,
                null,
                "unit_ambig_2.csv",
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
                dir.resolve("run2_manifest.json")));
    assertEquals("OK", reused.status());
    assertTrue(reused.usedSavedMappings());
    assertEquals("0.08500000", reused.pricedRows().get(0).ytm());
    assertNotNull(reused.manifest());
    assertEquals("quote_value", reused.manifest().confirmedMappings().get("market_yield"));

    // 3) Ambiguous fuzzy pair ("bond rate" hits generic ambiguous root 'rate')
    String ambigPairCsv =
        """
        isin,issue_date,maturity_date,face_value,coupon_type,bond rate,frequency,day_count,calendar_id,quote_type,quote_value,valuation_date
        INE583D07695,2024-01-15,2029-01-15,1000,FIXED,0.0825,2,ACT/365,IN_MUMBAI,YIELD,0.108834,2026-12-04
        """;
    ImportOutcome ambigRes =
        svc1.execute(
            new ImportConfig(
                ambigPairCsv,
                null,
                "ambig_pair.csv",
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
    assertEquals("ERR", ambigRes.status());
    assertEquals(ErrorCode.AMBIGUOUS_MAPPING, ambigRes.importResult().schemaErrors().get(0).code());
  }

  @Test
  void reportsFileWithNoContractTermsAsNotPriceableWithMissingFields() throws IOException {
    FlexibleImportService svc = createService(null);

    String quotesOnlyCsv =
        """
        isin,quote_type,quote_value
        INE583D07695,YIELD,0.108834
        """;
    ImportOutcome out =
        svc.execute(
            new ImportConfig(
                quotesOnlyCsv,
                null,
                "quotes_only.csv",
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
    assertEquals("ERR", out.status());
    assertFalse(out.priceable());
    assertTrue(out.summaryMessage().startsWith("Not priceable"));
    assertTrue(out.missingTermFields().contains("issue_date"));
    assertTrue(out.missingTermFields().contains("maturity_date"));
    assertTrue(out.missingTermFields().contains("coupon_rate"));
    assertTrue(out.missingTermFields().contains("frequency"));
    assertTrue(out.missingTermFields().contains("day_count"));
    assertEquals(1, out.dataRowsRead());
    assertEquals(
        out.dataRowsRead(),
        out.importResult().eligible().size() + out.importResult().ineligible().size());
  }

  @Test
  void masterOnlyShapeWithNextInterestPaymentNeverMapsIssueDateAndMarksEveryRowIneligible()
      throws IOException {
    FlexibleImportService svc = createService(null);

    String masterOnlyCsv =
        """
        ISIN,Company Name,Face Value,Total Bonds,Listing Date,Maturity Date,Next Interest Payment Date
        INE583D07695,TEST CORP A,1000,50000,03-Jul-2024,15-Jan-2029,15-Jan-2027
        INE115A07OF5,TEST CORP B,1000,25000,27-Sep-2023,01-Feb-2029,01-Feb-2027
        INE033L07IY0,TEST CORP C,1000,10000,25-Sep-2025,01-Mar-2030,01-Mar-2027
        """;

    ImportOutcome preview =
        svc.execute(
            new ImportConfig(
                masterOnlyCsv,
                null,
                "master_only.csv",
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

    assertEquals("OK", preview.status());
    assertFalse(preview.priceable());
    assertEquals(3, preview.dataRowsRead());
    assertEquals(0, preview.importResult().eligible().size());
    assertEquals(3, preview.importResult().ineligible().size());
    assertEquals(
        preview.dataRowsRead(),
        preview.importResult().eligible().size() + preview.importResult().ineligible().size());

    // Confirm Column 7 ('Next Interest Payment Date') is NOT mapped to issue_date and has full
    // evidence.
    assertFalse(preview.importResult().fieldMappings().containsValue("issue_date"));
    FieldMappingDetail col7 =
        preview.mappingDetails().stream()
            .filter(d -> "Next Interest Payment Date".equals(d.sourceField()))
            .findFirst()
            .orElseThrow();
    assertNull(col7.canonicalTarget());
    assertEquals(MappingLayer.CONTENT_INFERENCE, col7.layer());
    assertTrue(col7.evidence().contains("Next Interest Payment Date"));
    assertTrue(col7.evidence().contains("match date shapes"));
    assertTrue(col7.evidence().contains("never mapped to issue_date"));

    // Every row is ineligible with preserved ISIN and exact missing fields.
    List<String> expectedMissing =
        List.of("issueDate", "couponType", "couponRate", "frequency", "dayCount", "calendarId");
    assertEquals(
        List.of("INE583D07695", "INE115A07OF5", "INE033L07IY0"),
        preview.importResult().ineligible().stream().map(b -> b.isin()).toList());
    preview
        .importResult()
        .ineligible()
        .forEach(bad ->
            assertTrue(
                bad.missingFields().containsAll(expectedMissing),
                "Missing fields incomplete on row " + bad.row() + ": " + bad.missingFields()));

    // Header-only CSV (0 data rows) reports explicit "0 rows read" reason, never silent zeros.
    String headerOnlyCsv =
        "ISIN,Company Name,Face Value,Total Bonds,Listing Date,Maturity Date,Next Interest Payment Date\n";
    ImportOutcome zeroRows =
        svc.execute(
            new ImportConfig(
                headerOnlyCsv,
                null,
                "headers_only.csv",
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
    assertEquals("ERR", zeroRows.status());
    assertEquals(0, zeroRows.dataRowsRead());
    assertTrue(zeroRows.summaryMessage().contains("0 rows read"));
  }
}
