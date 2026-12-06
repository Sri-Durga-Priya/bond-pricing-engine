package com.yubi.bondengine.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yubi.bondengine.adapters.in.cli.BondEngineCli;
import com.yubi.bondengine.adapters.out.csv.AliasMappingResolver;
import com.yubi.bondengine.adapters.out.csv.ColumnMapper;
import com.yubi.bondengine.adapters.out.csv.CsvHolidayCalendarLoader;
import com.yubi.bondengine.adapters.out.memory.InMemoryHolidayCalendarRepository;
import com.yubi.bondengine.application.FlexibleImportService;
import com.yubi.bondengine.application.FlexibleImportService.ImportConfig;
import com.yubi.bondengine.application.FlexibleImportService.ImportOutcome;
import com.yubi.bondengine.application.JoinedBatchService.QuoteChoice;
import com.yubi.bondengine.application.PricingService;
import com.yubi.bondengine.application.ScheduleCache;
import com.yubi.bondengine.domain.dates.HolidayCalendar;
import com.yubi.bondengine.domain.model.ErrorCode;
import com.yubi.bondengine.domain.pricing.Pricer;
import com.yubi.bondengine.domain.schedule.ScheduleGenerator;
import com.yubi.bondengine.domain.validation.BondValidator;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/** Integration tests for Step 6 {@link FlexibleImportService} staged workflow and CLI. */
class FlexibleImportServiceTest {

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

  @Test
  void stagedWorkflowPreviewsSplitsEligibleFromIneligibleAndPricesOnlyEligible(@TempDir Path dir)
      throws IOException {
    FlexibleImportService svc = createService();

    String masterCsv =
        """
        isin,issue_date,listing_date,maturity_date,face_value,coupon_type,coupon_rate,frequency,day_count,roll_convention,calendar_id,stub_type,currency
        INE583D07695,2024-01-15,,2029-01-15,1000,FIXED,0.0825,2,ACT/365,MODIFIED_FOLLOWING,IN_MUMBAI,NONE,INR
        INE115A07OF5,,2024-02-01,2029-01-15,1000,FIXED,0.0850,,ACT/365,MODIFIED_FOLLOWING,IN_MUMBAI,NONE,INR
        INE033L07IY0,2024-01-15,,2030-01-15,1000,FIXED,0.0800,2,ACT/365,MODIFIED_FOLLOWING,IN_MUMBAI,NONE,INR
        """;

    String cbmTrdCsv =
        """
        Trade Date,ISIN,Last Trade Price (in Rs.),Last Trade Value (Rs. in lacs),Total Trade Value (Rs. in lacs),Last Trade Yield (YTM) (Annualized) (%),Weighted Average Price  (Rs.),Weighted Average Yield (YTM) (%)
        04-Dec-26,INE583D07695 ,99.0687,4,151.2,11.25,99.3908,10.8834
        04-Dec-26,INE115A07OF5 ,98.756,280,3720,8.5,98.756,8.5
        04-Dec-26,INE000000000 ,99.000,10,100.0,8.1,99.000,8.1
        """;

    // Preview stage: no manifest or pricedRows, shows explicit settlementLag and eligibility split.
    ImportOutcome preview =
        svc.execute(
            new ImportConfig(
                masterCsv,
                cbmTrdCsv,
                "master.csv",
                "cbm_trd.csv",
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
    assertEquals(1, preview.explicitSettlementLag());
    assertNull(preview.manifest());
    assertTrue(preview.pricedRows().isEmpty());
    assertEquals(1, preview.importResult().eligible().size());
    // Ineligible contains row 2 incomplete master (plus joined observation row 2) + unmatched/bad
    // ISIN.
    assertTrue(preview.importResult().ineligible().size() >= 2);
    assertEquals(List.of("INE033L07IY0"), preview.importResult().unquotedMasterIsins());

    // Full execute stage: prices ONLY eligible (INE583D07695) and writes manifest.
    Path manifestPath = dir.resolve("import_manifest.json");
    ImportOutcome executed =
        svc.execute(
            new ImportConfig(
                masterCsv,
                cbmTrdCsv,
                "master.csv",
                "cbm_trd.csv",
                "IN_MUMBAI",
                LocalDate.of(2026, 12, 4),
                false,
                1,
                QuoteChoice.WEIGHTED_AVERAGE_YIELD,
                Map.of(),
                Map.of(),
                false,
                dir.resolve("import_out.csv"),
                manifestPath));
    assertEquals("OK", executed.status());
    assertEquals(1, executed.pricedRows().size());
    assertEquals("INE583D07695", executed.pricedRows().get(0).isin());
    assertEquals("0.10883400", executed.pricedRows().get(0).ytm());
    assertEquals("2026-12-04", executed.pricedRows().get(0).valuationDate());
    assertEquals("2026-12-07", executed.pricedRows().get(0).settlementDate());
    assertNotNull(executed.manifest());
    assertEquals("TRADE_DATE_PLUS_LAG", executed.manifest().datePolicy());
    assertFalse(executed.manifest().overrideValuationDate());
    assertTrue(Files.exists(manifestPath));
  }

  @Test
  void enforcesAmbiguousMappingConfirmationAndInvalidOverrideAndCliEcho(@TempDir Path dir)
      throws IOException {
    FlexibleImportService svc = createService();

    // Two columns mapping to coupon_rate with IDENTICAL values -> AMBIGUOUS_MAPPING.
    String ambiguousJson =
        """
        [
          {
            "isin": "INE583D07695",
            "issueDate": "2024-01-15",
            "maturityDate": "2029-01-15",
            "faceValue": 1000,
            "couponType": "FIXED",
            "couponRate": 0.0825,
            "coupon": 0.0825,
            "frequency": 2,
            "dayCount": "ACT/365",
            "calendarId": "IN_MUMBAI",
            "quoteType": "YIELD",
            "quoteValue": 0.108834
          }
        ]
        """;

    ImportOutcome blocked =
        svc.execute(
            new ImportConfig(
                ambiguousJson,
                null,
                "ambig.json",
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
    assertEquals("ERR", blocked.status());
    assertEquals(ErrorCode.AMBIGUOUS_MAPPING, blocked.importResult().schemaErrors().get(0).code());
    assertTrue(blocked.pricedRows().isEmpty());

    // Non-existent override source field -> INVALID_OVERRIDE.
    ImportOutcome badOverride =
        svc.execute(
            new ImportConfig(
                ambiguousJson,
                null,
                "ambig.json",
                null,
                "IN_MUMBAI",
                LocalDate.of(2026, 12, 4),
                false,
                1,
                QuoteChoice.WEIGHTED_AVERAGE_YIELD,
                Map.of("no_such_field", "coupon_rate"),
                Map.of(),
                false,
                null,
                null));
    assertEquals("ERR", badOverride.status());
    assertEquals(
        ErrorCode.INVALID_OVERRIDE, badOverride.importResult().schemaErrors().get(0).code());

    // Confirm override explicitly via CLI `import-bonds --column-map` and verify manifest echo.
    Path inputFile = dir.resolve("ambig.json");
    Path colMapFile = dir.resolve("confirm.json");
    Path outCsv = dir.resolve("cli_import.csv");
    Path outMan = dir.resolve("cli_manifest.json");
    Files.writeString(inputFile, ambiguousJson);
    Files.writeString(
        colMapFile,
        "{\"couponRate\":\"coupon_rate\",\"coupon\":\""
            + AliasMappingResolver.TARGET_IGNORE
            + "\"}");

    int exit =
        new CommandLine(new BondEngineCli())
            .execute(
                "import-bonds",
                "--input",
                inputFile.toString(),
                "--output",
                outCsv.toString(),
                "--manifest",
                outMan.toString(),
                "--column-map",
                colMapFile.toString(),
                "--valuation-date",
                "2026-12-04",
                "--lag",
                "1");
    assertEquals(0, exit);
    String manJson = Files.readString(outMan);
    assertTrue(manJson.contains("\"confirmedMappings\""));
    assertTrue(manJson.contains("\"couponRate\" : \"coupon_rate\""));
    assertTrue(manJson.contains("\"coupon\" : \"IGNORE\""));
  }
}
