package com.yubi.bondengine.unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yubi.bondengine.adapters.in.CsvFileProfiler;
import com.yubi.bondengine.adapters.in.CsvFileProfiler.FileKind;
import com.yubi.bondengine.adapters.in.CsvFileProfiler.FileProfile;
import com.yubi.bondengine.adapters.out.csv.ColumnMapper;
import com.yubi.bondengine.adapters.out.csv.CsvHolidayCalendarLoader;
import com.yubi.bondengine.adapters.out.json.RunManifest;
import com.yubi.bondengine.adapters.out.memory.InMemoryHolidayCalendarRepository;
import com.yubi.bondengine.application.BatchJobService;
import com.yubi.bondengine.application.BatchJobService.BatchConfig;
import com.yubi.bondengine.application.FlexibleImportService;
import com.yubi.bondengine.application.FlexibleImportService.ImportConfig;
import com.yubi.bondengine.application.FlexibleImportService.ImportOutcome;
import com.yubi.bondengine.application.JoinedBatchService;
import com.yubi.bondengine.application.JoinedBatchService.JoinConfig;
import com.yubi.bondengine.application.JoinedBatchService.JoinReport;
import com.yubi.bondengine.application.JoinedBatchService.QuoteChoice;
import com.yubi.bondengine.application.PricingService;
import com.yubi.bondengine.application.ScheduleCache;
import com.yubi.bondengine.domain.dates.HolidayCalendar;
import com.yubi.bondengine.domain.model.CanonicalBond;
import com.yubi.bondengine.domain.model.ErrorCode;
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

/** Fixture-driven hardening suite covering items 1-6 under {@code tests/resources/hardening/}. */
class BulkCsvHardeningFixturesTest {

  private static final Path HARDENING_DIR = Path.of("tests", "resources", "hardening");

  private static PricingService createPricingService(HolidayCalendar cal) {
    InMemoryHolidayCalendarRepository repo = new InMemoryHolidayCalendarRepository();
    repo.save(cal);
    return new PricingService(
        repo, new BondValidator(), new Pricer(new ScheduleCache(new ScheduleGenerator())));
  }

  private static HolidayCalendar loadMumbai() throws IOException {
    return new CsvHolidayCalendarLoader()
        .load("IN_MUMBAI", Path.of("data", "sample", "holidays_IN_MUMBAI.csv"));
  }

  private static String readFixture(String name) throws IOException {
    return Files.readString(HARDENING_DIR.resolve(name), StandardCharsets.UTF_8);
  }

  // Item 1: Encoding / format (UTF-8 BOM, CRLF/LF, trailing blank lines, quoted commas,
  // whitespace, semicolon & tab delimiters).
  @Test
  void item1HandlesBomCrlfTrailingBlankLinesQuotedCommasSemicolonAndTabDelimiters(
      @TempDir Path tempDir) throws IOException {
    HolidayCalendar cal = loadMumbai();
    PricingService pricing = createPricingService(cal);
    FlexibleImportService flex = new FlexibleImportService(pricing, cal, new ColumnMapper());
    BatchJobService batch = new BatchJobService(pricing);

    String semicolonBomPayload = readFixture("item1_bom_crlf_semicolon_quoted.csv");
    assertTrue(semicolonBomPayload.startsWith("\uFEFF"), "Fixture must contain UTF-8 BOM");
    ImportOutcome semiOutcome =
        flex.execute(
            new ImportConfig(
                semicolonBomPayload,
                null,
                "item1_bom_crlf_semicolon_quoted.csv",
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
    assertEquals("OK", semiOutcome.status());
    assertEquals(1, semiOutcome.dataRowsRead());
    assertEquals(1, semiOutcome.importResult().eligible().size());
    assertEquals(0, semiOutcome.importResult().ineligible().size());
    assertEquals("INE583D07695", semiOutcome.pricedRows().get(0).isin());

    String tabPayload = readFixture("item1_tab_delimited.tsv");
    ImportOutcome tabOutcome =
        flex.execute(
            new ImportConfig(
                tabPayload,
                null,
                "item1_tab_delimited.tsv",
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
    assertEquals("OK", tabOutcome.status());
    assertEquals(1, tabOutcome.pricedRows().size());
    assertEquals(
        semiOutcome.pricedRows().get(0).cleanPrice(), tabOutcome.pricedRows().get(0).cleanPrice());

    // BatchJobService streaming path also strips BOM, handles semicolon, and skips trailing blank
    // lines.
    RunManifest batchManifest =
        batch.run(
            new BatchConfig(
                HARDENING_DIR.resolve("item1_bom_crlf_semicolon_quoted.csv"),
                tempDir.resolve("item1_out.csv"),
                tempDir.resolve("item1_man.json"),
                "IN_MUMBAI",
                LocalDate.of(2026, 12, 4),
                1,
                100,
                2,
                new ColumnMapper()));
    assertEquals(1L, batchManifest.totalRows());
    assertEquals(1L, batchManifest.okCount());
  }

  // Item 2: Headers (duplicate headers, empty headers, header-only, empty file -> ONE clear
  // message).
  @Test
  void item2RejectsDuplicateEmptyHeaderOnlyAndEmptyFilesWithSingleClearMessage()
      throws IOException {
    HolidayCalendar cal = loadMumbai();
    FlexibleImportService flex =
        new FlexibleImportService(createPricingService(cal), cal, new ColumnMapper());
    CsvFileProfiler profiler = new CsvFileProfiler();

    for (String fixture :
        List.of(
            "item2_duplicate_header.csv",
            "item2_empty_header.csv",
            "item2_header_only.csv",
            "item2_empty_file.csv")) {
      String content = readFixture(fixture);
      ImportOutcome out =
          flex.execute(
              new ImportConfig(
                  content,
                  null,
                  fixture,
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
      assertEquals("ERR", out.status(), "Expected ERR for " + fixture);
      assertEquals(1, out.importResult().schemaErrors().size(), "Exactly 1 error for " + fixture);
      assertEquals(0, out.importResult().ineligible().size(), "Never N identical row errors");
      assertFalse(out.summaryMessage().isBlank());
    }

    FileProfile dupProfile = profiler.profile(HARDENING_DIR.resolve("item2_duplicate_header.csv"));
    assertEquals(FileKind.UNKNOWN, dupProfile.kind());
    assertTrue(dupProfile.summaryMessage().contains("Duplicate"));

    FileProfile emptyHeaderProfile =
        profiler.profile(HARDENING_DIR.resolve("item2_empty_header.csv"));
    assertEquals(FileKind.UNKNOWN, emptyHeaderProfile.kind());
    assertTrue(emptyHeaderProfile.summaryMessage().contains("Empty CSV header"));
  }

  // Item 3: Values (Indian 1,00,000 grouping, '%' in rate cells, '-'/'NA'/'N/A'/blank, multi-format
  // dates, reject ambiguous dd/MM vs MM/dd).
  @Test
  void item3ParsesIndianGroupingPercentSuffixNaPlaceholdersAndRejectsAmbiguousNumericDates()
      throws IOException {
    HolidayCalendar cal = loadMumbai();
    FlexibleImportService flex =
        new FlexibleImportService(createPricingService(cal), cal, new ColumnMapper());

    ImportOutcome out =
        flex.execute(
            new ImportConfig(
                readFixture("item3_indian_numbers_pct_na_dates.csv"),
                null,
                "item3_indian_numbers_pct_na_dates.csv",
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
    assertEquals("OK", out.status());
    assertEquals(3, out.dataRowsRead());
    assertEquals(1, out.importResult().eligible().size());
    assertEquals(2, out.importResult().ineligible().size());
    assertEquals(3, out.importResult().eligible().size() + out.importResult().ineligible().size());

    // Row 1 (15/01/2024, 15-01-2029, "1,00,000", 8.25%, 10.8834%) prices cleanly.
    assertEquals("INE583D07695", out.pricedRows().get(0).isin());
    assertEquals("0.10883400", out.pricedRows().get(0).ytm());

    // Row 2 (05/04/2024) must be rejected as ambiguous dd/MM vs MM/dd, never guessed.
    CanonicalBond ambigDateRow = out.importResult().ineligible().get(0);
    assertEquals("INE115A07OF5", ambigDateRow.isin());
    assertTrue(
        ambigDateRow.errors().stream()
            .anyMatch(e ->
                e.code() == ErrorCode.BAD_DATE && e.message().toLowerCase().contains("ambiguous")));

    // Row 3 (NA, N/A, '-') treats all placeholders as MISSING_FIELD.
    CanonicalBond missingRow = out.importResult().ineligible().get(1);
    assertTrue(
        missingRow.missingFields().containsAll(List.of("faceValue", "couponRate", "quoteValue")));
  }

  // Item 4: Scale (very long single line without crash; chunked streaming with BatchJobService).
  @Test
  void item4HandlesVeryLongSingleLineWithoutCrashingAndStreamsCleanly(@TempDir Path tempDir)
      throws IOException {
    HolidayCalendar cal = loadMumbai();
    PricingService pricing = createPricingService(cal);
    FlexibleImportService flex = new FlexibleImportService(pricing, cal, new ColumnMapper());

    ImportOutcome longLineOutcome =
        flex.execute(
            new ImportConfig(
                readFixture("item4_very_long_line.csv"),
                null,
                "item4_very_long_line.csv",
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
    assertEquals("OK", longLineOutcome.status());
    assertEquals(1, longLineOutcome.pricedRows().size());
    assertEquals("INE583D07695", longLineOutcome.pricedRows().get(0).isin());

    BatchJobService batch = new BatchJobService(pricing);
    RunManifest m =
        batch.run(
            new BatchConfig(
                HARDENING_DIR.resolve("item4_very_long_line.csv"),
                tempDir.resolve("long_out.csv"),
                tempDir.resolve("long_man.json"),
                "IN_MUMBAI",
                LocalDate.of(2026, 12, 4),
                1,
                10,
                2,
                new ColumnMapper()));
    assertEquals(1L, m.okCount());
  }

  // Item 5: Joins (duplicate ISINs same vs conflicting, duplicate quotes, ISIN case/spaces,
  // master-only, quotes-only, and invariant eligible + ineligible == rows read).
  @Test
  void item5EnforcesJoinRulesDuplicatesCaseTrimmingAndRowCountInvariant(@TempDir Path tempDir)
      throws IOException {
    HolidayCalendar cal = loadMumbai();
    PricingService pricing = createPricingService(cal);
    FlexibleImportService flex = new FlexibleImportService(pricing, cal, new ColumnMapper());

    // 1) Two-file join: INE583D07695 identical duplicate (with 2 quote rows) + case/space
    // normalization; INE115A07OF5 conflicting duplicate; INE033L07IY0 unquoted; INE000MISSING
    // unmatched.
    ImportOutcome joinOut =
        flex.execute(
            new ImportConfig(
                readFixture("item5_join_master.csv"),
                readFixture("item5_join_quotes.csv"),
                "item5_join_master.csv",
                "item5_join_quotes.csv",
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
    assertEquals("OK", joinOut.status());
    assertEquals(4, joinOut.dataRowsRead());
    assertEquals(2, joinOut.importResult().eligible().size());
    assertEquals(2, joinOut.importResult().ineligible().size());
    assertEquals(
        joinOut.dataRowsRead(),
        joinOut.importResult().eligible().size() + joinOut.importResult().ineligible().size());
    assertTrue(joinOut.importResult().unquotedMasterIsins().contains("INE033L07IY0"));
    assertTrue(joinOut.importResult().unmatchedObservationIsins().contains("INE000MISSING"));

    // JoinedBatchService parity on disk (streamed).
    JoinedBatchService joinedSvc = new JoinedBatchService(pricing, cal);
    JoinReport jr =
        joinedSvc.run(
            new JoinConfig(
                HARDENING_DIR.resolve("item5_join_master.csv"),
                HARDENING_DIR.resolve("item5_join_quotes.csv"),
                tempDir.resolve("join_out.csv"),
                tempDir.resolve("join_man.json"),
                "IN_MUMBAI",
                null,
                false,
                1,
                QuoteChoice.WEIGHTED_AVERAGE_YIELD,
                new ColumnMapper()));
    assertEquals(4L, jr.manifest().totalRows());
    assertEquals(2L, jr.manifest().okCount());
    assertEquals(2L, jr.manifest().errorCount());
    assertEquals(List.of("INE033L07IY0"), jr.unquotedMasterIsins());
    assertEquals(List.of("INE115A07OF5"), jr.conflictingMasterIsins());

    // 2) Master-only upload -> eligible(0) + ineligible(5) == dataRowsRead(5)
    ImportOutcome masterOnly =
        flex.execute(
            new ImportConfig(
                readFixture("item5_join_master.csv"),
                null,
                "item5_join_master.csv",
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
    assertEquals(5, masterOnly.dataRowsRead());
    assertEquals(
        masterOnly.dataRowsRead(),
        masterOnly.importResult().eligible().size()
            + masterOnly.importResult().ineligible().size());

    // 3) Quotes-only upload -> ERR NO_BOND_MASTER AND eligible(0) + ineligible(2) ==
    // dataRowsRead(2)
    ImportOutcome quotesOnly =
        flex.execute(
            new ImportConfig(
                readFixture("item5_quotes_only.csv"),
                null,
                "item5_quotes_only.csv",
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
    assertEquals("ERR", quotesOnly.status());
    assertEquals(2, quotesOnly.dataRowsRead());
    assertEquals(0, quotesOnly.importResult().eligible().size());
    assertEquals(2, quotesOnly.importResult().ineligible().size());
    assertEquals(
        quotesOnly.dataRowsRead(),
        quotesOnly.importResult().eligible().size()
            + quotesOnly.importResult().ineligible().size());
  }

  // Item 6: Output (row order identical to input, deterministic across thread counts,
  // status/errorCode,
  // exact missing fields on ineligible rows).
  @Test
  void item6PreservesRowOrderCrossThreadDeterminismAndExactMissingFields(@TempDir Path tempDir)
      throws IOException {
    HolidayCalendar cal = loadMumbai();
    PricingService pricing = createPricingService(cal);
    BatchJobService batch = new BatchJobService(pricing);
    FlexibleImportService flex = new FlexibleImportService(pricing, cal, new ColumnMapper());

    Path fixturePath = HARDENING_DIR.resolve("item6_order_status_missing.csv");
    Path out1 = tempDir.resolve("t1.csv");
    Path out8 = tempDir.resolve("t8.csv");
    RunManifest m1 =
        batch.run(
            new BatchConfig(
                fixturePath,
                out1,
                tempDir.resolve("m1.json"),
                "IN_MUMBAI",
                LocalDate.of(2026, 12, 4),
                1,
                2,
                1,
                new ColumnMapper()));
    RunManifest m8 =
        batch.run(
            new BatchConfig(
                fixturePath,
                out8,
                tempDir.resolve("m8.json"),
                "IN_MUMBAI",
                LocalDate.of(2026, 12, 4),
                1,
                2,
                8,
                new ColumnMapper()));
    assertEquals(m1.outputSha256(), m8.outputSha256());
    assertArrayEquals(Files.readAllBytes(out1), Files.readAllBytes(out8));

    List<String> lines = Files.readAllLines(out1, StandardCharsets.UTF_8);
    assertEquals(4, lines.size());
    assertTrue(lines.get(1).startsWith("0,INE583D07695,OK,"));
    assertTrue(lines.get(2).startsWith("1,INE115A07OF5,ERR,MISSING_FIELD,"));
    assertTrue(lines.get(3).startsWith("2,INE033L07IY0,OK,"));

    ImportOutcome flexOut =
        flex.execute(
            new ImportConfig(
                readFixture("item6_order_status_missing.csv"),
                null,
                "item6_order_status_missing.csv",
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
    CanonicalBond row2 = flexOut.importResult().ineligible().get(0);
    assertEquals(2, row2.row());
    assertEquals("INE115A07OF5", row2.isin());
    assertTrue(row2.missingFields().containsAll(List.of("issueDate", "frequency", "calendarId")));
  }
}
