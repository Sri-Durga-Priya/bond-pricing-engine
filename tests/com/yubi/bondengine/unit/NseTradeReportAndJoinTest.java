package com.yubi.bondengine.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yubi.bondengine.adapters.in.CsvFileProfiler;
import com.yubi.bondengine.adapters.in.CsvFileProfiler.FileKind;
import com.yubi.bondengine.adapters.in.CsvFileProfiler.FileProfile;
import com.yubi.bondengine.adapters.in.cli.BondEngineCli;
import com.yubi.bondengine.adapters.out.csv.ColumnMapper;
import com.yubi.bondengine.adapters.out.csv.CsvHolidayCalendarLoader;
import com.yubi.bondengine.adapters.out.memory.InMemoryHolidayCalendarRepository;
import com.yubi.bondengine.application.JoinedBatchService;
import com.yubi.bondengine.application.JoinedBatchService.JoinConfig;
import com.yubi.bondengine.application.JoinedBatchService.JoinReport;
import com.yubi.bondengine.application.JoinedBatchService.JoinedRow;
import com.yubi.bondengine.application.JoinedBatchService.QuoteChoice;
import com.yubi.bondengine.application.PricingService;
import com.yubi.bondengine.application.ScheduleCache;
import com.yubi.bondengine.domain.dates.HolidayCalendar;
import com.yubi.bondengine.domain.model.ErrorCode;
import com.yubi.bondengine.domain.pricing.Pricer;
import com.yubi.bondengine.domain.schedule.ScheduleGenerator;
import com.yubi.bondengine.domain.validation.BondValidator;
import com.yubi.bondengine.domain.validation.RawBondInput;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * Tests NSE trade-report classification, header normalization, ISIN normalization, percent
 * conversion, two-file ISIN join rules, date policies, ScheduleCache date-independence, and JAR
 * resource loading.
 */
class NseTradeReportAndJoinTest {

  private static final String NSE_TRADE_HEADER =
      "ISIN,Security Description,Trade Date,No. of Trades,Total Traded Value (Rs. Lacs),"
          + "Weighted Average Price (Rs.),Last Trade Price (Rs.),"
          + "Weighted Average Yield (YTM) (%),Last Trade Yield (YTM) (%)";

  private static final String MASTER_HEADER =
      "isin,issue_date,maturity_date,face_value,coupon_type,coupon_rate,frequency,"
          + "day_count,roll_convention,calendar_id,stub_type,currency";

  @Test
  void profiles742RowTradeReportAndUnknownFilesWithSingleSummaryMessage(@TempDir Path tempDir)
      throws IOException {
    CsvFileProfiler profiler = new CsvFileProfiler();

    Path trade742 = tempDir.resolve("cbm_trd20261204.csv");
    List<String> lines = new ArrayList<>(743);
    lines.add(NSE_TRADE_HEADER);
    for (int i = 0; i < 742; i++) {
      lines.add(
          "INE"
              + String.format("%06d", i)
              + "   ,TEST NCD 8.25% 2029,04-Dec-2026,2,50.00,101.2500,101.3000,7.7500,7.7200");
    }
    Files.write(trade742, lines);

    FileProfile tradeProfile = profiler.profile(trade742);
    assertEquals(FileKind.TRADE_REPORT, tradeProfile.kind());
    assertEquals(742L, tradeProfile.dataRows());
    assertEquals(
        "Trade report with 742 rows; no term sheets. Upload a bond master to price.",
        tradeProfile.summaryMessage());

    // CLI single-file run emits ONE clear summary message and creates no 742-row error file.
    Path cliOut = tempDir.resolve("should_not_exist.csv");
    PrintStream origErr = System.err;
    ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
    int exit;
    try {
      System.setErr(new PrintStream(errBuf, true, StandardCharsets.UTF_8));
      exit =
          new CommandLine(new BondEngineCli())
              .execute(
                  "price-batch", "--input", trade742.toString(), "--output", cliOut.toString());
    } finally {
      System.setErr(origErr);
    }
    assertEquals(2, exit);
    assertFalse(Files.exists(cliOut));
    assertEquals(tradeProfile.summaryMessage(), errBuf.toString(StandardCharsets.UTF_8).trim());

    Path unknown = tempDir.resolve("unknown.csv");
    Files.writeString(unknown, "foo,bar,baz\n1,2,3\n4,5,6\n");
    FileProfile unknownProfile = profiler.profile(unknown);
    assertEquals(FileKind.UNKNOWN, unknownProfile.kind());
    assertEquals(2L, unknownProfile.dataRows());
    assertTrue(unknownProfile.summaryMessage().contains("Unknown CSV file format with 2 rows"));
  }

  @Test
  void doesNotGuessMissingTermSheetFields() throws IOException {
    HolidayCalendar cal =
        new CsvHolidayCalendarLoader()
            .load("IN_MUMBAI", Path.of("data", "sample", "holidays_IN_MUMBAI.csv"));
    BondValidator validator = new BondValidator();
    LocalDate valDate = LocalDate.of(2026, 12, 4);

    RawBondInput missingIssue =
        new RawBondInput(
            "INE001A01036",
            "",
            "2029-01-15",
            "1000",
            "FIXED",
            "0.0825",
            "2",
            "ACT/365",
            "MODIFIED_FOLLOWING",
            "IN_MUMBAI",
            "NONE",
            "INR",
            "",
            "",
            "YIELD",
            "0.0775");
    assertEquals(
        ErrorCode.MISSING_FIELD,
        ((BondValidator.Result.Invalid) validator.validate(missingIssue, valDate, 1, cal))
            .errorCode());

    RawBondInput missingCoupon =
        new RawBondInput(
            "INE001A01036",
            "2024-01-15",
            "2029-01-15",
            "1000",
            "FIXED",
            "",
            "2",
            "ACT/365",
            "MODIFIED_FOLLOWING",
            "IN_MUMBAI",
            "NONE",
            "INR",
            "",
            "",
            "YIELD",
            "0.0775");
    assertEquals(
        ErrorCode.MISSING_FIELD,
        ((BondValidator.Result.Invalid) validator.validate(missingCoupon, valDate, 1, cal))
            .errorCode());
  }

  @Test
  void joinsTradeReportWithPercentConversionDatesErrorsDuplicatesAndScheduleCache(@TempDir Path dir)
      throws IOException {
    HolidayCalendar cal =
        new CsvHolidayCalendarLoader()
            .load("IN_MUMBAI", Path.of("data", "sample", "holidays_IN_MUMBAI.csv"));
    InMemoryHolidayCalendarRepository repo = new InMemoryHolidayCalendarRepository();
    repo.save(cal);

    ScheduleCache cache = new ScheduleCache(new ScheduleGenerator());
    PricingService pricingService =
        new PricingService(repo, new BondValidator(), new Pricer(cache));
    JoinedBatchService joinService = new JoinedBatchService(pricingService, cal);

    Path masterCsv = dir.resolve("master.csv");
    Files.writeString(
        masterCsv,
        MASTER_HEADER
            + "\n"
            // Normal bond
            + "INE001A01036,2024-01-15,2029-01-15,1000,FIXED,0.0825,2,ACT/365,MODIFIED_FOLLOWING,IN_MUMBAI,NONE,INR\n"
            // Identical duplicate ISIN (trailing spaces & equivalent number/date formatting) ->
            // accepted
            + " ine001a01036  ,15-Jan-2024,15-Jan-2029,1000.00,FIXED,0.08250,2,A/365F,MODIFIED_FOLLOWING,IN_MUMBAI,NONE,INR\n"
            // Conflicting duplicate ISIN -> DUPLICATE_BOND_MASTER
            + "INE999D00001,2024-01-15,2029-01-15,1000,FIXED,0.0800,2,ACT/365,MODIFIED_FOLLOWING,IN_MUMBAI,NONE,INR\n"
            + "INE999D00001,2024-01-15,2029-01-15,1000,FIXED,0.0900,2,ACT/365,MODIFIED_FOLLOWING,IN_MUMBAI,NONE,INR\n"
            // Unquoted master ISIN
            + "INE888U00002,2024-01-15,2030-01-15,1000,FIXED,0.0750,2,ACT/365,MODIFIED_FOLLOWING,IN_MUMBAI,NONE,INR\n");

    // Pre-compute clean price using a separate Pricer so joinService starts with an empty cache.
    PricingService refPricer = new PricingService(repo, new BondValidator(), new Pricer());
    var refOk =
        (com.yubi.bondengine.domain.model.PriceResult.Ok)
            refPricer.price(
                new RawBondInput(
                    "INE001A01036",
                    "2024-01-15",
                    "2029-01-15",
                    "1000",
                    "FIXED",
                    "0.0825",
                    "2",
                    "ACT/365",
                    "MODIFIED_FOLLOWING",
                    "IN_MUMBAI",
                    "NONE",
                    "INR",
                    "",
                    "",
                    "YIELD",
                    "0.0775"),
                LocalDate.of(2026, 12, 3),
                1);
    String exactCleanStr = String.format(java.util.Locale.ROOT, "%.4f", refOk.clean());
    String bigDiffStr = String.format(java.util.Locale.ROOT, "%.4f", refOk.clean() - 1.25);

    Path tradeCsv = dir.resolve("cbm_trd20261204.csv");
    Files.writeString(
        tradeCsv,
        NSE_TRADE_HEADER
            + "\n"
            // Row 0: trailing space lowercase ISIN, dd-MMM-yyyy, duplicate ISIN trade day 1 (diff
            // <= 0.05)
            + " ine001a01036   ,NCD 8.25%,03-Dec-2026,4,120.0,"
            + exactCleanStr
            + ","
            + exactCleanStr
            + ",7.75,7.70\n"
            // Row 1: same ISIN on 04-Dec-2026 -> reuses ScheduleCache even though valuationDate
            // differs; diff > 0.5
            + "INE001A01036 ,NCD 8.25%,04-Dec-2026,2,80.0,"
            + bigDiffStr
            + ","
            + bigDiffStr
            + ",7.75,7.75\n"
            // Row 2: '-' quote cell -> MISSING_FIELD
            + "INE001A01036,NCD 8.25%,04-Dec-2026,1,10.0,100.00,100.00,-,7.75\n"
            // Row 3: non-numeric quote cell -> BAD_NUMBER
            + "INE001A01036,NCD 8.25%,04-Dec-2026,1,10.0,100.00,100.00,BAD_NUM,7.75\n"
            // Row 4: unmatched ISIN -> NO_BOND_MASTER
            + "INE000MISSING,NCD X,04-Dec-2026,1,10.0,99.50,99.50,8.10,8.10\n"
            // Row 5: conflicting master ISIN -> DUPLICATE_BOND_MASTER
            + "INE999D00001,NCD CONFLICT,04-Dec-2026,1,10.0,100.00,100.00,8.00,8.00\n");

    Path outCsv = dir.resolve("joined_out.csv");
    Path manJson = dir.resolve("joined_manifest.json");
    JoinReport report =
        joinService.run(
            new JoinConfig(
                masterCsv,
                tradeCsv,
                outCsv,
                manJson,
                "IN_MUMBAI",
                LocalDate.of(2026, 12, 4),
                false,
                1,
                QuoteChoice.WEIGHTED_AVERAGE_YIELD,
                new ColumnMapper()));

    assertEquals(6L, report.manifest().totalRows());
    assertEquals(2L, report.manifest().okCount());
    assertEquals(4L, report.manifest().errorCount());
    assertEquals("TRADE_DATE_PLUS_LAG", report.manifest().datePolicy());
    assertFalse(report.manifest().overrideValuationDate());

    List<JoinedRow> rows = report.previewRows();
    // Row 0: ISIN trimmed+uppercased, 7.75% -> 0.07750000, tradeDate -> 2026-12-03, T+1 ->
    // 2026-12-04
    assertEquals("INE001A01036", rows.get(0).isin());
    assertEquals("OK", rows.get(0).status());
    assertEquals("0.07750000", rows.get(0).ytm());
    assertEquals("2026-12-03", rows.get(0).valuationDate());
    assertEquals("2026-12-04", rows.get(0).settlementDate());

    // Row 1: duplicate quote row on 04-Dec-2026 -> ScheduleCache hit! (1 miss for row 0, 1 hit for
    // row 1)
    assertEquals("OK", rows.get(1).status());
    assertEquals("2026-12-04", rows.get(1).valuationDate());
    assertEquals(
        "2026-12-07", rows.get(1).settlementDate()); // Fri Dec 4 + T+1 skips Sat/Sun -> Mon Dec 7
    assertEquals(1L, cache.misses());
    assertEquals(1L, cache.hits());

    assertEquals("MISSING_FIELD", rows.get(2).errorCode());
    assertEquals("BAD_NUMBER", rows.get(3).errorCode());
    assertEquals("NO_BOND_MASTER", rows.get(4).errorCode());
    assertEquals("DUPLICATE_BOND_MASTER", rows.get(5).errorCode());

    assertEquals(1L, report.priceDiffSummary().within005());
    assertEquals(0L, report.priceDiffSummary().between005And05());
    assertEquals(1L, report.priceDiffSummary().above05());
    assertEquals(List.of("INE888U00002"), report.unquotedMasterIsins());
    assertEquals(List.of("INE999D00001"), report.conflictingMasterIsins());

    String csvOutput = Files.readString(outCsv);
    assertTrue(csvOutput.contains("implied_price_from_yield,reported_weighted_price,price_diff"));

    // Override flag test: forces all trade rows to UI valuationDate 2026-12-04 + lag.
    JoinReport overrideReport =
        joinService.run(
            new JoinConfig(
                masterCsv,
                tradeCsv,
                dir.resolve("override_out.csv"),
                dir.resolve("override_manifest.json"),
                "IN_MUMBAI",
                LocalDate.of(2026, 12, 4),
                true,
                1,
                QuoteChoice.WEIGHTED_AVERAGE_YIELD,
                new ColumnMapper()));
    assertEquals("UI_OVERRIDE_PLUS_LAG", overrideReport.manifest().datePolicy());
    assertTrue(overrideReport.manifest().overrideValuationDate());
    assertEquals("2026-12-04", overrideReport.previewRows().get(0).valuationDate());
    assertEquals("2026-12-07", overrideReport.previewRows().get(0).settlementDate());
  }

  @Test
  void packagedShadedJarContainsAndExecutesColumnAliasesAndTradeJoin(@TempDir Path dir)
      throws Exception {
    Path shadedJar = Path.of("target", "bond-engine.jar");
    if (!Files.exists(shadedJar)) {
      // Fallback check when running plain `mvn test` prior to `mvn package`.
      assertNotNull(
          ColumnMapper.class.getResource(
              "/com/yubi/bondengine/adapters/out/csv/column_aliases.json"));
      return;
    }

    // 1) Verify column_aliases.json is inside the packaged JAR and loads without target/classes.
    try (JarFile jar = new JarFile(shadedJar.toFile())) {
      assertNotNull(
          jar.getEntry("com/yubi/bondengine/adapters/out/csv/column_aliases.json"),
          "Shaded JAR must contain column_aliases.json");
    }
    try (URLClassLoader jarOnlyLoader =
        new URLClassLoader(
            new URL[] {shadedJar.toUri().toURL()}, ClassLoader.getPlatformClassLoader())) {
      Class<?> mapperCls =
          Class.forName("com.yubi.bondengine.adapters.out.csv.ColumnMapper", true, jarOnlyLoader);
      Object mapper = mapperCls.getConstructor().newInstance();
      Object canonical =
          mapperCls
              .getMethod("canonicalFieldForHeader", String.class)
              .invoke(mapper, "Weighted Average Yield (YTM) (%)");
      assertEquals("quote_value", canonical);
    }

    // 2) Run actual `java -jar target/bond-engine.jar price-batch` on a 742-row trade report.
    Path trade742 = dir.resolve("jar_trade742.csv");
    List<String> lines = new ArrayList<>(743);
    lines.add(NSE_TRADE_HEADER);
    for (int i = 0; i < 742; i++) {
      lines.add("INE001A01036 ,DESC,04-Dec-2026,1,10.0,100.0,100.0,7.75,7.75");
    }
    Files.write(trade742, lines);

    Process proc =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar",
                shadedJar.toAbsolutePath().toString(),
                "price-batch",
                "--input",
                trade742.toAbsolutePath().toString())
            .redirectErrorStream(true)
            .start();
    String output;
    try (InputStream in = proc.getInputStream()) {
      output = new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
    }
    int code = proc.waitFor();
    assertEquals(2, code);
    assertEquals(
        "Trade report with 742 rows; no term sheets. Upload a bond master to price.", output);
  }
}
