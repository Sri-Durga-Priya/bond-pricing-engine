package com.yubi.bondengine.adapters.in.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.yubi.bondengine.adapters.in.CsvFileProfiler;
import com.yubi.bondengine.adapters.in.CsvFileProfiler.FileKind;
import com.yubi.bondengine.adapters.in.CsvFileProfiler.FileProfile;
import com.yubi.bondengine.adapters.in.web.WebDtos.BatchRequest;
import com.yubi.bondengine.adapters.in.web.WebDtos.BatchResponse;
import com.yubi.bondengine.adapters.in.web.WebDtos.BatchRowDto;
import com.yubi.bondengine.adapters.in.web.WebDtos.CashFlowDto;
import com.yubi.bondengine.adapters.in.web.WebDtos.CurveSummaryDto;
import com.yubi.bondengine.adapters.in.web.WebDtos.CurvesResponse;
import com.yubi.bondengine.adapters.in.web.WebDtos.FileProfileDto;
import com.yubi.bondengine.adapters.in.web.WebDtos.JoinBatchRequest;
import com.yubi.bondengine.adapters.in.web.WebDtos.JoinBatchResponse;
import com.yubi.bondengine.adapters.in.web.WebDtos.OrderBookAnalysisDto;
import com.yubi.bondengine.adapters.in.web.WebDtos.OrderBookRequest;
import com.yubi.bondengine.adapters.in.web.WebDtos.ProofResponse;
import com.yubi.bondengine.adapters.in.web.WebDtos.SinglePriceRequest;
import com.yubi.bondengine.adapters.in.web.WebDtos.SinglePriceResponse;
import com.yubi.bondengine.adapters.out.csv.ColumnMapper;
import com.yubi.bondengine.adapters.out.csv.CsvCurveLoader;
import com.yubi.bondengine.adapters.out.csv.CsvHolidayCalendarLoader;
import com.yubi.bondengine.adapters.out.json.MarketQuotesReader;
import com.yubi.bondengine.adapters.out.json.RunManifest;
import com.yubi.bondengine.adapters.out.memory.InMemoryHolidayCalendarRepository;
import com.yubi.bondengine.adapters.out.memory.InMemorySpreadCurveRepository;
import com.yubi.bondengine.adapters.out.memory.InMemoryYieldCurveRepository;
import com.yubi.bondengine.application.BatchJobService;
import com.yubi.bondengine.application.BatchJobService.BatchConfig;
import com.yubi.bondengine.application.JoinedBatchService;
import com.yubi.bondengine.application.JoinedBatchService.JoinConfig;
import com.yubi.bondengine.application.JoinedBatchService.JoinReport;
import com.yubi.bondengine.application.JoinedBatchService.QuoteChoice;
import com.yubi.bondengine.application.PricingService;
import com.yubi.bondengine.application.ScheduleCache;
import com.yubi.bondengine.domain.curve.SpreadCurve;
import com.yubi.bondengine.domain.curve.YieldCurve;
import com.yubi.bondengine.domain.dates.HolidayCalendar;
import com.yubi.bondengine.domain.demand.ElasticityModel;
import com.yubi.bondengine.domain.demand.ElasticityResult;
import com.yubi.bondengine.domain.demand.OrderBook;
import com.yubi.bondengine.domain.model.CashFlow;
import com.yubi.bondengine.domain.model.ErrorCode;
import com.yubi.bondengine.domain.model.PriceResult;
import com.yubi.bondengine.domain.pricing.Pricer;
import com.yubi.bondengine.domain.schedule.ScheduleGenerator;
import com.yubi.bondengine.domain.schedule.ScheduleResult;
import com.yubi.bondengine.domain.validation.BondValidator;
import com.yubi.bondengine.domain.validation.RawBondInput;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.staticfiles.Location;
import io.javalin.json.JavalinJackson;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;

/**
 * Embedded Javalin 6.7.0 HTTP server exposing pricing, batch, curve, order-book elasticity, and
 * proof APIs alongside the offline static UI in {@code web/}.
 */
public final class BondWebServer implements AutoCloseable {

  private final Javalin app;
  private final HolidayCalendar defaultCalendar;
  private final Map<String, YieldCurve> yieldCurves;
  private final Map<String, SpreadCurve> spreadCurves;
  private final PricingService pricingService;
  private final BatchJobService batchJobService;
  private final JoinedBatchService joinedBatchService;
  private final ColumnMapper columnMapper;
  private final CsvFileProfiler csvFileProfiler;
  private final ScheduleGenerator scheduleGenerator = new ScheduleGenerator();
  private final BondValidator bondValidator = new BondValidator();
  private final Path dataDir;

  public BondWebServer(Path webDir, Path dataDir) throws IOException {
    this.dataDir = dataDir;
    this.columnMapper = new ColumnMapper();
    this.csvFileProfiler = new CsvFileProfiler(columnMapper);
    this.defaultCalendar =
        new CsvHolidayCalendarLoader()
            .load("IN_MUMBAI", dataDir.resolve("sample/holidays_IN_MUMBAI.csv"));
    InMemoryHolidayCalendarRepository calRepo = new InMemoryHolidayCalendarRepository();
    calRepo.save(defaultCalendar);

    CsvCurveLoader curveLoader = new CsvCurveLoader();
    this.yieldCurves = curveLoader.loadYieldCurves(dataDir.resolve("sample/yield_curve.csv"));
    this.spreadCurves = curveLoader.loadSpreadCurves(dataDir.resolve("sample/credit_spreads.csv"));

    InMemoryYieldCurveRepository yRepo = new InMemoryYieldCurveRepository();
    yRepo.saveAll(yieldCurves);
    InMemorySpreadCurveRepository sRepo = new InMemorySpreadCurveRepository();
    sRepo.saveAll(spreadCurves);

    Pricer pricer = new Pricer(new ScheduleCache(scheduleGenerator));
    this.pricingService = new PricingService(calRepo, yRepo, sRepo, bondValidator, pricer);
    this.batchJobService = new BatchJobService(pricingService);
    this.joinedBatchService = new JoinedBatchService(pricingService, defaultCalendar);

    ObjectMapper mapper =
        new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    this.app =
        Javalin.create(config -> {
          config.jsonMapper(new JavalinJackson(mapper, false));
          if (webDir != null && Files.isDirectory(webDir)) {
            config.staticFiles.add(sf -> {
              sf.hostedPath = "/";
              sf.directory = webDir.toAbsolutePath().toString();
              sf.location = Location.EXTERNAL;
            });
          }
        });
    registerRoutes();
  }

  public int start(int port) {
    app.start(port);
    return app.port();
  }

  public int port() {
    return app.port();
  }

  @Override
  public void close() {
    app.stop();
  }

  private void registerRoutes() {
    app.get(
        "/api/health",
        ctx ->
            ctx.json(
                Map.of(
                    "status",
                    "ok",
                    "engineVersion",
                    BatchJobService.ENGINE_VERSION,
                    "javaVersion",
                    String.valueOf(Runtime.version().feature()))));
    app.post("/api/price", this::handleSinglePrice);
    app.post("/api/batch", this::handleBatchUpload);
    app.post("/api/batch/join", this::handleJoinBatch);
    app.get("/api/batch/sample", this::handleSampleBatch);
    app.get("/api/curves", this::handleGetCurves);
    app.get("/api/orderbooks", this::handleGetOrderBooks);
    app.post("/api/orderbooks/analyze", this::handleAnalyzeOrderBook);
    app.get("/api/proof", this::handleProof);
  }

  private void handleSinglePrice(Context ctx) {
    SinglePriceRequest req = ctx.bodyAsClass(SinglePriceRequest.class);
    LocalDate valDate =
        req.valuationDate() == null || req.valuationDate().isBlank()
            ? LocalDate.of(2026, 3, 16)
            : parseDateOrNull(req.valuationDate());
    if (valDate == null) {
      ctx.json(errResponse(ErrorCode.BAD_DATE, "invalid valuationDate"));
      return;
    }
    int lag = req.settlementLag() == null ? 1 : req.settlementLag();
    RawBondInput raw =
        new RawBondInput(
            req.isin(),
            req.issueDate(),
            req.maturityDate(),
            req.faceValue(),
            req.couponType(),
            req.couponRate(),
            req.frequency(),
            req.dayCount(),
            req.rollConvention(),
            req.calendarId(),
            req.stubType(),
            req.currency(),
            req.discountCurveId(),
            req.spreadCurveId(),
            req.quoteType(),
            req.quoteValue());

    PriceResult result = pricingService.price(raw, valDate, lag);
    if (result instanceof PriceResult.Err err) {
      ctx.json(errResponse(err.errorCode(), err.detail()));
      return;
    }
    PriceResult.Ok ok = (PriceResult.Ok) result;
    List<CashFlowDto> flows = buildCashFlowDtos(raw, valDate, lag);
    ctx.json(
        new SinglePriceResponse(
            "OK",
            null,
            null,
            ok.clean(),
            ok.dirty(),
            ok.accrued(),
            ok.ytm(),
            ok.modifiedDuration(),
            ok.convexity(),
            ok.dv01(),
            flows));
  }

  private List<CashFlowDto> buildCashFlowDtos(RawBondInput raw, LocalDate valDate, int lag) {
    BondValidator.Result validated = bondValidator.validate(raw, valDate, lag, defaultCalendar);
    if (!(validated instanceof BondValidator.Result.Valid valid)) {
      return List.of();
    }
    ScheduleResult sched =
        scheduleGenerator.generate(valid.bond(), valid.settlementDate(), valid.calendar());
    if (!(sched instanceof ScheduleResult.Ok ok)) {
      return List.of();
    }
    List<CashFlow> cashFlows = ok.cashFlows();
    List<CashFlowDto> dtos = new ArrayList<>();
    for (CashFlow cf : cashFlows) {
      if (cf.paymentDate().isAfter(valid.settlementDate())) {
        dtos.add(
            new CashFlowDto(
                cf.unadjustedStart().toString(),
                cf.unadjustedEnd().toString(),
                cf.paymentDate().toString(),
                cf.amount(),
                cf.isStub()));
      }
    }
    return dtos;
  }

  private void handleBatchUpload(Context ctx) throws IOException {
    BatchRequest req = ctx.bodyAsClass(BatchRequest.class);
    if (req.csv() == null || req.csv().isBlank()) {
      ctx.status(400).json(Map.of("error", "csv content is required"));
      return;
    }
    FileProfile profile = csvFileProfiler.profileString(req.csv());
    FileProfileDto profileDto = toProfileDto(profile);
    if (profile.kind() != FileKind.BOND_MASTER) {
      ctx.json(new BatchResponse(profileDto, null, List.of(), ""));
      return;
    }
    LocalDate valDate =
        req.valuationDate() == null || req.valuationDate().isBlank()
            ? LocalDate.of(2026, 3, 16)
            : LocalDate.parse(req.valuationDate().trim());
    int lag = req.settlementLag() == null ? 1 : req.settlementLag();
    Path tempIn = Files.createTempFile("yubi-batch-in-", ".csv");
    Path tempOut = Files.createTempFile("yubi-batch-out-", ".csv");
    try {
      Files.writeString(tempIn, req.csv(), StandardCharsets.UTF_8);
      RunManifest manifest =
          batchJobService.run(
              new BatchConfig(
                  tempIn, tempOut, null, "IN_MUMBAI", valDate, lag, 10_000, 0, columnMapper));
      String csvOut = Files.readString(tempOut, StandardCharsets.UTF_8);
      ctx.json(new BatchResponse(profileDto, manifest, parseResultRows(tempOut, 500), csvOut));
    } finally {
      Files.deleteIfExists(tempIn);
      Files.deleteIfExists(tempOut);
    }
  }

  private void handleJoinBatch(Context ctx) throws IOException {
    JoinBatchRequest req = ctx.bodyAsClass(JoinBatchRequest.class);
    if (req.masterCsv() == null
        || req.masterCsv().isBlank()
        || req.tradeCsv() == null
        || req.tradeCsv().isBlank()) {
      ctx.status(400).json(Map.of("error", "masterCsv and tradeCsv are required"));
      return;
    }
    FileProfile masterProfile = csvFileProfiler.profileString(req.masterCsv());
    FileProfile tradeProfile = csvFileProfiler.profileString(req.tradeCsv());
    FileProfileDto masterDto = toProfileDto(masterProfile);
    FileProfileDto tradeDto = toProfileDto(tradeProfile);
    if (masterProfile.kind() != FileKind.BOND_MASTER) {
      ctx.json(
          new JoinBatchResponse(
              "ERR",
              masterProfile.summaryMessage(),
              masterDto,
              tradeDto,
              null,
              null,
              List.of(),
              List.of(),
              List.of(),
              ""));
      return;
    }
    if (tradeProfile.kind() != FileKind.TRADE_REPORT
        && tradeProfile.kind() != FileKind.MARKET_QUOTES) {
      ctx.json(
          new JoinBatchResponse(
              "ERR",
              tradeProfile.summaryMessage(),
              masterDto,
              tradeDto,
              null,
              null,
              List.of(),
              List.of(),
              List.of(),
              ""));
      return;
    }
    LocalDate valDate =
        req.valuationDate() == null || req.valuationDate().isBlank()
            ? null
            : BondValidator.parseFlexibleDate(req.valuationDate());
    int lag = req.settlementLag() == null ? 1 : req.settlementLag();
    QuoteChoice choice = parseQuoteChoice(req.quoteChoice());

    Path tempMaster = Files.createTempFile("yubi-join-master-", ".csv");
    Path tempTrade = Files.createTempFile("yubi-join-trade-", ".csv");
    Path tempOut = Files.createTempFile("yubi-join-out-", ".csv");
    try {
      Files.writeString(tempMaster, req.masterCsv(), StandardCharsets.UTF_8);
      Files.writeString(tempTrade, req.tradeCsv(), StandardCharsets.UTF_8);
      JoinReport report =
          joinedBatchService.run(
              new JoinConfig(
                  tempMaster,
                  tempTrade,
                  tempOut,
                  null,
                  "IN_MUMBAI",
                  valDate,
                  req.overrideValuationDate(),
                  lag,
                  choice,
                  columnMapper));
      String csvOut = Files.readString(tempOut, StandardCharsets.UTF_8);
      ctx.json(
          new JoinBatchResponse(
              "OK",
              null,
              masterDto,
              tradeDto,
              report.manifest(),
              report.priceDiffSummary(),
              report.unquotedMasterIsins(),
              report.conflictingMasterIsins(),
              report.previewRows(),
              csvOut));
    } finally {
      Files.deleteIfExists(tempMaster);
      Files.deleteIfExists(tempTrade);
      Files.deleteIfExists(tempOut);
    }
  }

  private void handleSampleBatch(Context ctx) throws IOException {
    Path sampleIn = dataDir.resolve("sample/bond_master.csv");
    FileProfile profile = csvFileProfiler.profile(sampleIn);
    Path tempOut = Files.createTempFile("yubi-sample-out-", ".csv");
    try {
      RunManifest manifest =
          batchJobService.run(
              new BatchConfig(
                  sampleIn,
                  tempOut,
                  null,
                  "IN_MUMBAI",
                  LocalDate.of(2026, 3, 16),
                  1,
                  100_000,
                  0,
                  columnMapper));
      String csvOut = Files.readString(tempOut, StandardCharsets.UTF_8);
      ctx.json(
          new BatchResponse(
              toProfileDto(profile), manifest, parseResultRows(tempOut, 500), csvOut));
    } finally {
      Files.deleteIfExists(tempOut);
    }
  }

  private static FileProfileDto toProfileDto(FileProfile profile) {
    return new FileProfileDto(
        profile.kind().name(),
        profile.dataRows(),
        profile.normalizedHeaders(),
        profile.summaryMessage());
  }

  private static QuoteChoice parseQuoteChoice(String raw) {
    if (raw == null || raw.isBlank()) {
      return QuoteChoice.WEIGHTED_AVERAGE_YIELD;
    }
    try {
      return QuoteChoice.valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
    } catch (IllegalArgumentException ex) {
      return QuoteChoice.WEIGHTED_AVERAGE_YIELD;
    }
  }

  private void handleGetCurves(Context ctx) {
    double[] gridTenors = {0.25, 0.5, 1.0, 1.5, 2.0, 3.0, 4.0, 5.0, 7.0, 10.0, 12.0, 15.0};
    List<CurveSummaryDto> yDtos = new ArrayList<>();
    for (YieldCurve yc : yieldCurves.values()) {
      double[] gridVals = new double[gridTenors.length];
      for (int i = 0; i < gridTenors.length; i++) {
        gridVals[i] = yc.zeroRate(gridTenors[i]);
      }
      yDtos.add(
          new CurveSummaryDto(
              yc.curveId(),
              "YIELD",
              yc.sourceCompounding().name(),
              yc.tenors(),
              yc.continuousZeroRates(),
              gridTenors,
              gridVals));
    }
    List<CurveSummaryDto> sDtos = new ArrayList<>();
    for (SpreadCurve sc : spreadCurves.values()) {
      double[] gridVals = new double[gridTenors.length];
      for (int i = 0; i < gridTenors.length; i++) {
        gridVals[i] = sc.spread(gridTenors[i]);
      }
      sDtos.add(
          new CurveSummaryDto(
              sc.spreadCurveId(),
              "SPREAD",
              "DECIMAL",
              sc.tenors(),
              sc.decimalSpreads(),
              gridTenors,
              gridVals));
    }
    ctx.json(new CurvesResponse(yDtos, sDtos));
  }

  private void handleGetOrderBooks(Context ctx) throws IOException {
    List<OrderBook> books =
        new MarketQuotesReader().loadOrderBooks(dataDir.resolve("sample/market_quotes.json"));
    List<OrderBookAnalysisDto> out = new ArrayList<>(books.size());
    for (OrderBook b : books) {
      out.add(toOrderBookDto(b));
    }
    ctx.json(out);
  }

  private void handleAnalyzeOrderBook(Context ctx) {
    OrderBookRequest req = ctx.bodyAsClass(OrderBookRequest.class);
    OrderBook book = new OrderBook(req.isin(), req.bids(), req.asks());
    ctx.json(toOrderBookDto(book));
  }

  private void handleProof(Context ctx) throws IOException {
    Path sampleIn = dataDir.resolve("sample/bond_master.csv");
    Path tempOut = Files.createTempFile("yubi-proof-out-", ".csv");
    RunManifest manifest;
    try {
      manifest =
          batchJobService.run(
              new BatchConfig(
                  sampleIn,
                  tempOut,
                  null,
                  "IN_MUMBAI",
                  LocalDate.of(2026, 3, 16),
                  1,
                  100_000,
                  0,
                  new ColumnMapper()));
    } finally {
      Files.deleteIfExists(tempOut);
    }
    Path benchFile = Path.of("benchmarks/latest_benchmark.txt");
    String benchReport =
        Files.exists(benchFile)
            ? Files.readString(benchFile, StandardCharsets.UTF_8)
            : "Run `make bench` to generate 1M-bond benchmark metrics.";

    Map<String, String> versions = new LinkedHashMap<>();
    versions.put("Java", System.getProperty("java.version"));
    versions.put("Javalin", "6.7.0");
    versions.put("Jackson", "2.23.0");
    versions.put("Commons CSV", "1.14.1");
    versions.put("picocli", "4.7.7");
    versions.put("JUnit 5 / jqwik / ArchUnit", "5.14.5 / 1.10.2 / 1.5.1");
    versions.put("Chart.js (local)", "4.4.8");

    ctx.json(
        new ProofResponse(
            BatchJobService.ENGINE_VERSION,
            System.getProperty("java.version"),
            defaultCalendar.coveredYears(),
            manifest,
            benchReport,
            versions));
  }

  private static OrderBookAnalysisDto toOrderBookDto(OrderBook book) {
    ElasticityResult res = ElasticityModel.analyze(book);
    if (res instanceof ElasticityResult.Ok ok) {
      return new OrderBookAnalysisDto(
          ok.isin(),
          "OK",
          null,
          null,
          ok.assumptionNotice(),
          book.bids(),
          book.asks(),
          ok.arcSegments(),
          ok.averageArcElasticity(),
          ok.logLogIntercept(),
          ok.logLogElasticity(),
          ok.rSquared());
    }
    ElasticityResult.Unavailable u = (ElasticityResult.Unavailable) res;
    return new OrderBookAnalysisDto(
        u.isin(),
        "UNAVAILABLE",
        u.reason().name(),
        u.detail(),
        u.assumptionNotice(),
        book.bids(),
        book.asks(),
        List.of(),
        null,
        null,
        null,
        null);
  }

  private static List<BatchRowDto> parseResultRows(Path csvPath, int maxRows) throws IOException {
    List<BatchRowDto> rows = new ArrayList<>();
    CSVFormat fmt = CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).get();
    try (Reader reader = Files.newBufferedReader(csvPath, StandardCharsets.UTF_8);
        CSVParser parser = fmt.parse(reader)) {
      for (CSVRecord r : parser) {
        if (rows.size() >= maxRows) {
          break;
        }
        rows.add(
            new BatchRowDto(
                Long.parseLong(r.get("row_index")),
                r.get("isin"),
                r.get("status"),
                r.get("error_code"),
                r.get("error_detail"),
                r.get("clean_price"),
                r.get("dirty_price"),
                r.get("accrued"),
                r.get("ytm"),
                r.get("modified_duration"),
                r.get("convexity"),
                r.get("dv01")));
      }
    }
    return rows;
  }

  private static SinglePriceResponse errResponse(ErrorCode code, String detail) {
    return new SinglePriceResponse(
        "ERR", code.name(), detail, null, null, null, null, null, null, null, List.of());
  }

  private static LocalDate parseDateOrNull(String raw) {
    try {
      return LocalDate.parse(raw.trim());
    } catch (RuntimeException ex) {
      return null;
    }
  }
}
