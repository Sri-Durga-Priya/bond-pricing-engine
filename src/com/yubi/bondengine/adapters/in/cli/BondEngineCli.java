package com.yubi.bondengine.adapters.in.cli;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yubi.bondengine.Main;
import com.yubi.bondengine.adapters.in.CsvFileProfiler;
import com.yubi.bondengine.adapters.in.CsvFileProfiler.FileKind;
import com.yubi.bondengine.adapters.in.CsvFileProfiler.FileProfile;
import com.yubi.bondengine.adapters.in.web.BondWebServer;
import com.yubi.bondengine.adapters.out.csv.AliasMappingResolver.FieldMappingDetail;
import com.yubi.bondengine.adapters.out.csv.ColumnMapper;
import com.yubi.bondengine.adapters.out.csv.CsvCurveLoader;
import com.yubi.bondengine.adapters.out.csv.CsvHolidayCalendarLoader;
import com.yubi.bondengine.adapters.out.json.RunManifest;
import com.yubi.bondengine.adapters.out.json.SavedMappingStore;
import com.yubi.bondengine.adapters.out.memory.InMemoryHolidayCalendarRepository;
import com.yubi.bondengine.adapters.out.memory.InMemorySpreadCurveRepository;
import com.yubi.bondengine.adapters.out.memory.InMemoryYieldCurveRepository;
import com.yubi.bondengine.application.BatchJobService;
import com.yubi.bondengine.application.BatchJobService.BatchConfig;
import com.yubi.bondengine.application.FlexibleImportService;
import com.yubi.bondengine.application.FlexibleImportService.ImportConfig;
import com.yubi.bondengine.application.FlexibleImportService.ImportOutcome;
import com.yubi.bondengine.application.JoinedBatchService;
import com.yubi.bondengine.application.JoinedBatchService.JoinConfig;
import com.yubi.bondengine.application.JoinedBatchService.JoinReport;
import com.yubi.bondengine.application.JoinedBatchService.PriceDiffSummary;
import com.yubi.bondengine.application.JoinedBatchService.QuoteChoice;
import com.yubi.bondengine.application.PricingService;
import com.yubi.bondengine.application.ScheduleCache;
import com.yubi.bondengine.domain.dates.HolidayCalendar;
import com.yubi.bondengine.domain.model.CanonicalBond;
import com.yubi.bondengine.domain.model.ValidationError;
import com.yubi.bondengine.domain.pricing.Pricer;
import com.yubi.bondengine.domain.schedule.ScheduleGenerator;
import com.yubi.bondengine.domain.validation.BondValidator;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Map;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/**
 * Picocli CLI entry command for the Bond Pricing Engine.
 *
 * <p>Supports running directly with no arguments (end-to-end sample batch) or via the explicit
 * {@code price-batch} subcommand.
 */
@Command(
    name = "bond-engine",
    mixinStandardHelpOptions = true,
    version = "0.1.0",
    description = "Deterministic High-Precision Bond Pricing Engine",
    subcommands = {
      BondEngineCli.PriceBatchCommand.class,
      BondEngineCli.ImportCommand.class,
      BondEngineCli.ServeCommand.class
    })
public final class BondEngineCli implements Callable<Integer> {

  @Override
  public Integer call() throws Exception {
    System.out.println(Main.greeting());
    PriceBatchCommand sampleRun = new PriceBatchCommand();
    return sampleRun.call();
  }

  /** Subcommand executing a streaming CSV batch pricing job and emitting a SHA-256 manifest. */
  @Command(
      name = "price-batch",
      mixinStandardHelpOptions = true,
      description = "Price a CSV batch of bonds in input order with SHA-256 manifest")
  public static final class PriceBatchCommand implements Callable<Integer> {

    @Option(
        names = {"-i", "--input"},
        defaultValue = "data/sample/bond_master.csv",
        description = "Input bond CSV path")
    private Path input = Path.of("data/sample/bond_master.csv");

    @Option(
        names = {"-o", "--output"},
        defaultValue = "target/sample_results.csv",
        description = "Output priced CSV path")
    private Path output = Path.of("target/sample_results.csv");

    @Option(
        names = {"-m", "--manifest"},
        defaultValue = "target/sample_manifest.json",
        description = "Output run manifest JSON path")
    private Path manifest = Path.of("target/sample_manifest.json");

    @Option(
        names = {"-c", "--calendar"},
        defaultValue = "data/sample/holidays_IN_MUMBAI.csv",
        description = "Holiday calendar CSV path")
    private Path calendarCsv = Path.of("data/sample/holidays_IN_MUMBAI.csv");

    @Option(
        names = "--calendar-id",
        defaultValue = "IN_MUMBAI",
        description = "Calendar identifier registered from --calendar")
    private String calendarId = "IN_MUMBAI";

    @Option(
        names = {"-v", "--valuation-date"},
        defaultValue = "2026-03-16",
        description = "Valuation date in ISO-8601 format (yyyy-MM-dd)")
    private LocalDate valuationDate = LocalDate.of(2026, 3, 16);

    @Option(
        names = "--lag",
        defaultValue = "1",
        description = "Settlement lag in business days (default T+1)")
    private int settlementLag = 1;

    @Option(names = "--chunk-size", defaultValue = "100000", description = "Streaming chunk size")
    private int chunkSize = BatchJobService.DEFAULT_CHUNK_SIZE;

    @Option(
        names = "--threads",
        defaultValue = "0",
        description = "Worker threads (0 = available processors)")
    private int threads = 0;

    @Option(
        names = "--column-map",
        description = "Optional JSON file mapping input headers to canonical fields")
    private Path columnMapJson;

    @Option(
        names = "--yield-curve",
        defaultValue = "data/sample/yield_curve.csv",
        description = "Optional yield curve CSV path")
    private Path yieldCurveCsv = Path.of("data/sample/yield_curve.csv");

    @Option(
        names = "--spread-curve",
        defaultValue = "data/sample/credit_spreads.csv",
        description = "Optional credit spread curve CSV path")
    private Path spreadCurveCsv = Path.of("data/sample/credit_spreads.csv");

    @Option(
        names = {"-q", "--trade-file", "--quotes-file"},
        description = "Optional NSE trade report or market quotes CSV to join by ISIN")
    private Path tradeFile;

    @Option(
        names = "--override-valuation-date",
        defaultValue = "false",
        description = "Override per-row Trade Date with --valuation-date in join mode")
    private boolean overrideValuationDate = false;

    @Option(
        names = "--quote-choice",
        defaultValue = "WEIGHTED_AVERAGE_YIELD",
        description =
            "Quote column in trade join (WEIGHTED_AVERAGE_YIELD | LAST_TRADE_YIELD | WEIGHTED_AVERAGE_PRICE)")
    private QuoteChoice quoteChoice = QuoteChoice.WEIGHTED_AVERAGE_YIELD;

    @Override
    public Integer call() throws Exception {
      ColumnMapper columnMapper =
          columnMapJson != null ? ColumnMapper.fromJsonFile(columnMapJson) : new ColumnMapper();
      CsvFileProfiler profiler = new CsvFileProfiler(columnMapper);

      FileProfile inputProfile = profiler.profile(input);
      if (inputProfile.kind() != FileKind.BOND_MASTER) {
        System.err.println(inputProfile.summaryMessage());
        return 2;
      }
      if (inputProfile.dataRows() == 0L) {
        System.err.println(
            "0 rows read from input: file contains headers only or zero data records.");
        return 2;
      }

      CsvHolidayCalendarLoader loader = new CsvHolidayCalendarLoader();
      HolidayCalendar calendar = loader.load(calendarId, calendarCsv);
      InMemoryHolidayCalendarRepository repo = new InMemoryHolidayCalendarRepository();
      repo.save(calendar);

      InMemoryYieldCurveRepository yieldRepo = new InMemoryYieldCurveRepository();
      InMemorySpreadCurveRepository spreadRepo = new InMemorySpreadCurveRepository();
      CsvCurveLoader curveLoader = new CsvCurveLoader();
      if (yieldCurveCsv != null && java.nio.file.Files.exists(yieldCurveCsv)) {
        yieldRepo.saveAll(curveLoader.loadYieldCurves(yieldCurveCsv));
      }
      if (spreadCurveCsv != null && java.nio.file.Files.exists(spreadCurveCsv)) {
        spreadRepo.saveAll(curveLoader.loadSpreadCurves(spreadCurveCsv));
      }

      ScheduleCache scheduleCache = new ScheduleCache(new ScheduleGenerator());
      Pricer pricer = new Pricer(scheduleCache);
      PricingService pricingService =
          new PricingService(repo, yieldRepo, spreadRepo, new BondValidator(), pricer);

      if (tradeFile != null) {
        FileProfile tradeProfile = profiler.profile(tradeFile);
        if (tradeProfile.kind() != FileKind.TRADE_REPORT
            && tradeProfile.kind() != FileKind.MARKET_QUOTES) {
          System.err.println(tradeProfile.summaryMessage());
          return 2;
        }
        if (tradeProfile.dataRows() == 0L) {
          System.err.println(
              "0 rows read from trade/quote input: file contains headers only or zero data records.");
          return 2;
        }
        JoinedBatchService joinService = new JoinedBatchService(pricingService, calendar);
        JoinReport report =
            joinService.run(
                new JoinConfig(
                    input,
                    tradeFile,
                    output,
                    manifest,
                    calendarId,
                    valuationDate,
                    overrideValuationDate,
                    settlementLag,
                    quoteChoice,
                    columnMapper));
        RunManifest jm = report.manifest();
        PriceDiffSummary pd = report.priceDiffSummary();
        System.out.printf(
            java.util.Locale.ROOT,
            "Joined batch complete: total=%d ok=%d err=%d datePolicy=%s override=%s output=%s sha256=%s%n",
            jm.totalRows(),
            jm.okCount(),
            jm.errorCount(),
            jm.datePolicy(),
            jm.overrideValuationDate(),
            jm.outputFile(),
            jm.outputSha256());
        System.out.printf(
            java.util.Locale.ROOT,
            "Price Diff Summary (|implied - reported|): <=0.05: %d | 0.05-0.5: %d | >0.5: %d%n",
            pd.within005(),
            pd.between005And05(),
            pd.above05());
        System.out.printf(
            java.util.Locale.ROOT,
            "Unquoted bond master ISINs: %d | Conflicting master ISINs: %d%n",
            report.unquotedMasterIsins().size(),
            report.conflictingMasterIsins().size());
        return 0;
      }

      BatchJobService batchService = new BatchJobService(pricingService);

      RunManifest result =
          batchService.run(
              new BatchConfig(
                  input,
                  output,
                  manifest,
                  calendarId,
                  valuationDate,
                  settlementLag,
                  chunkSize,
                  threads,
                  columnMapper));

      System.out.printf(
          java.util.Locale.ROOT,
          "Batch complete: total=%d ok=%d err=%d output=%s sha256=%s%n",
          result.totalRows(),
          result.okCount(),
          result.errorCount(),
          result.outputFile(),
          result.outputSha256());
      return 0;
    }
  }

  /** Subcommand launching the Javalin web server and offline frontend UI. */
  @Command(
      name = "serve",
      mixinStandardHelpOptions = true,
      description = "Start the Javalin HTTP API and offline Web UI")
  public static final class ServeCommand implements Callable<Integer> {

    @Option(
        names = {"-p", "--port"},
        defaultValue = "8080",
        description = "HTTP port to listen on")
    private int port = 8080;

    @Option(names = "--web-dir", defaultValue = "web", description = "Static web assets directory")
    private Path webDir = Path.of("web");

    @Option(
        names = "--data-dir",
        defaultValue = "data",
        description = "Data directory containing sample/ files")
    private Path dataDir = Path.of("data");

    @Override
    public Integer call() throws Exception {
      BondWebServer server =
          new BondWebServer(
              webDir,
              dataDir,
              BondWebServer.DEFAULT_MAX_REQUEST_SIZE_BYTES,
              new SavedMappingStore(dataDir.resolve("saved_mappings.json")));
      int boundPort = server.start(port);
      System.out.println("Bond Engine UI & API listening at http://localhost:" + boundPort);
      Thread.currentThread().join();
      return 0;
    }
  }

  /** Subcommand executing the Step 6 staged flexible import workflow for JSON and CSV inputs. */
  @Command(
      name = "import-bonds",
      mixinStandardHelpOptions = true,
      description =
          "Detect, preview, normalize, validate, join, and price JSON or CSV bond imports")
  public static final class ImportCommand implements Callable<Integer> {

    @Option(
        names = {"-i", "--input"},
        required = true,
        description = "Primary JSON or CSV bond input file")
    private Path input;

    @Option(
        names = {"-q", "--trade-file", "--quotes-file"},
        description = "Optional trade report or market observation CSV/JSON file")
    private Path tradeFile;

    @Option(
        names = {"-o", "--output"},
        defaultValue = "target/import_results.csv",
        description = "Output priced CSV path")
    private Path output = Path.of("target/import_results.csv");

    @Option(
        names = {"-m", "--manifest"},
        defaultValue = "target/import_manifest.json",
        description = "Output run manifest JSON path")
    private Path manifest = Path.of("target/import_manifest.json");

    @Option(
        names = {"-c", "--calendar"},
        defaultValue = "data/sample/holidays_IN_MUMBAI.csv",
        description = "Holiday calendar CSV path")
    private Path calendarCsv = Path.of("data/sample/holidays_IN_MUMBAI.csv");

    @Option(names = "--calendar-id", defaultValue = "IN_MUMBAI")
    private String calendarId = "IN_MUMBAI";

    @Option(names = {"-v", "--valuation-date"})
    private LocalDate valuationDate;

    @Option(names = "--override-valuation-date", defaultValue = "false")
    private boolean overrideValuationDate = false;

    @Option(
        names = "--lag",
        defaultValue = "1",
        description = "Explicit settlement lag in business days (shown in preview)")
    private int settlementLag = 1;

    @Option(names = "--column-map", description = "JSON file confirming field mapping overrides")
    private Path columnMapJson;

    @Option(
        names = "--mapping-store",
        description = "Optional JSON store for Layer 4 saved header-fingerprint mappings")
    private Path mappingStorePath;

    @Option(names = "--quote-choice", defaultValue = "WEIGHTED_AVERAGE_YIELD")
    private QuoteChoice quoteChoice = QuoteChoice.WEIGHTED_AVERAGE_YIELD;

    @Option(names = "--preview-only", defaultValue = "false")
    private boolean previewOnly = false;

    @Override
    public Integer call() throws Exception {
      Map<String, String> confirmMappings = Map.of();
      if (columnMapJson != null) {
        confirmMappings =
            new ObjectMapper().readValue(columnMapJson.toFile(), new TypeReference<>() {});
      }

      HolidayCalendar calendar = new CsvHolidayCalendarLoader().load(calendarId, calendarCsv);
      InMemoryHolidayCalendarRepository calRepo = new InMemoryHolidayCalendarRepository();
      calRepo.save(calendar);

      InMemoryYieldCurveRepository yieldRepo = new InMemoryYieldCurveRepository();
      InMemorySpreadCurveRepository spreadRepo = new InMemorySpreadCurveRepository();
      CsvCurveLoader curveLoader = new CsvCurveLoader();
      Path ycPath = Path.of("data/sample/yield_curve.csv");
      Path scPath = Path.of("data/sample/credit_spreads.csv");
      if (Files.exists(ycPath)) {
        yieldRepo.saveAll(curveLoader.loadYieldCurves(ycPath));
      }
      if (Files.exists(scPath)) {
        spreadRepo.saveAll(curveLoader.loadSpreadCurves(scPath));
      }

      ColumnMapper mapper = new ColumnMapper();
      PricingService pricingService =
          new PricingService(
              calRepo,
              yieldRepo,
              spreadRepo,
              new BondValidator(),
              new Pricer(new ScheduleCache(new ScheduleGenerator())));
      SavedMappingStore mappingStore =
          mappingStorePath != null
              ? new SavedMappingStore(mappingStorePath)
              : new SavedMappingStore();
      FlexibleImportService service =
          new FlexibleImportService(pricingService, calendar, mapper, mappingStore);

      String primaryContent = Files.readString(input, StandardCharsets.UTF_8);
      String obsContent =
          tradeFile != null ? Files.readString(tradeFile, StandardCharsets.UTF_8) : null;

      ImportOutcome outcome =
          service.execute(
              new ImportConfig(
                  primaryContent,
                  obsContent,
                  input.toString().replace('\\', '/'),
                  tradeFile != null ? tradeFile.toString().replace('\\', '/') : null,
                  calendarId,
                  valuationDate,
                  overrideValuationDate,
                  settlementLag,
                  quoteChoice,
                  confirmMappings,
                  Map.of(),
                  previewOnly,
                  previewOnly ? null : output,
                  previewOnly ? null : manifest));

      System.out.println(outcome.summaryMessage());
      System.out.println("Format: " + outcome.importResult().detectedFormat());
      System.out.println("Header Fingerprint: " + outcome.headerFingerprint());
      System.out.println("Explicit Settlement Lag: T+" + outcome.explicitSettlementLag());
      System.out.println("Field Mappings: " + outcome.importResult().fieldMappings());
      System.out.println(
          "Confirmed Mappings (--column-map): " + outcome.importResult().confirmedMappings());
      for (FieldMappingDetail detail : outcome.mappingDetails()) {
        System.out.println(
            "  Col "
                + detail.columnIndex()
                + " ["
                + detail.sourceField()
                + "] -> "
                + detail.canonicalTarget()
                + " ("
                + detail.layer()
                + ", "
                + detail.confidenceBadge()
                + " "
                + detail.confidenceScore()
                + "): "
                + detail.evidence());
      }
      if (!outcome.importResult().schemaErrors().isEmpty()) {
        for (ValidationError e : outcome.importResult().schemaErrors()) {
          System.err.println(e.code() + " [" + e.field() + "]: " + e.message());
        }
        return 2;
      }
      System.out.println(
          "Eligible: "
              + outcome.importResult().eligible().size()
              + " | Ineligible: "
              + outcome.importResult().ineligible().size());
      for (CanonicalBond bad : outcome.importResult().ineligible()) {
        System.out.println(
            "  Ineligible row "
                + bad.row()
                + " missing="
                + bad.missingFields()
                + " errors="
                + bad.errors());
      }
      if (outcome.manifest() != null) {
        System.out.println(
            "Manifest: outputSha256="
                + outcome.manifest().outputSha256()
                + " datePolicy="
                + outcome.manifest().datePolicy()
                + " override="
                + outcome.manifest().overrideValuationDate());
      }
      return 0;
    }
  }
}
