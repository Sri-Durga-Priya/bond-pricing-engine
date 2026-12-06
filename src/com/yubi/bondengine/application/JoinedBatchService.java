package com.yubi.bondengine.application;

import com.yubi.bondengine.adapters.out.csv.ColumnMapper;
import com.yubi.bondengine.adapters.out.csv.ColumnMapper.QuoteUnit;
import com.yubi.bondengine.adapters.out.csv.CsvSupport;
import com.yubi.bondengine.adapters.out.csv.CsvSupport.PreparedCsv;
import com.yubi.bondengine.adapters.out.csv.OutputRounding;
import com.yubi.bondengine.adapters.out.json.RunManifest;
import com.yubi.bondengine.adapters.out.json.RunManifestWriter;
import com.yubi.bondengine.domain.dates.HolidayCalendar;
import com.yubi.bondengine.domain.daycount.DayCount;
import com.yubi.bondengine.domain.daycount.DayCountRegistry;
import com.yubi.bondengine.domain.model.ErrorCode;
import com.yubi.bondengine.domain.model.PriceResult;
import com.yubi.bondengine.domain.model.QuoteType;
import com.yubi.bondengine.domain.validation.BondValidator;
import com.yubi.bondengine.domain.validation.RawBondInput;
import com.yubi.bondengine.domain.validation.ValueParser;
import java.io.BufferedWriter;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;

/**
 * Joins a {@code BOND_MASTER} CSV with a {@code TRADE_REPORT} or {@code MARKET_QUOTES} CSV by
 * normalized ISIN, converting percent yields at the adapter boundary, computing per-row {@code
 * tradeDate + lag} settlement dates, and emitting price-reconciliation buckets without tuning gaps.
 */
public final class JoinedBatchService {

  private static final BigDecimal ONE_HUNDRED = BigDecimal.valueOf(100);

  private static final String OUTPUT_HEADER =
      "row_index,isin,trade_date,valuation_date,settlement_date,status,error_code,error_detail,"
          + "clean_price,dirty_price,accrued,ytm,modified_duration,convexity,dv01,"
          + "implied_price_from_yield,reported_weighted_price,price_diff\n";

  /** User-selectable quote field inside a trade report. */
  public enum QuoteChoice {
    WEIGHTED_AVERAGE_YIELD,
    LAST_TRADE_YIELD,
    WEIGHTED_AVERAGE_PRICE
  }

  /** Configuration for a deterministic two-file ISIN join pricing run. */
  public record JoinConfig(
      Path bondMasterCsv,
      Path tradeOrQuoteCsv,
      Path outputCsv,
      Path manifestJson,
      String calendarId,
      LocalDate valuationDate,
      boolean overrideValuationDate,
      int settlementLag,
      QuoteChoice quoteChoice,
      ColumnMapper columnMapper) {}

  /** Single joined output row DTO for UI previews and programmatic assertions. */
  public record JoinedRow(
      long rowIndex,
      String isin,
      String tradeDate,
      String valuationDate,
      String settlementDate,
      String status,
      String errorCode,
      String errorDetail,
      String cleanPrice,
      String dirtyPrice,
      String accrued,
      String ytm,
      String modifiedDuration,
      String convexity,
      String dv01,
      String impliedPriceFromYield,
      String reportedWeightedPrice,
      String priceDiff) {}

  /** Summary counts of {@code |implied_price_from_yield - reported_weighted_price|}. */
  public record PriceDiffSummary(long within005, long between005And05, long above05) {}

  /**
   * Complete join execution report including manifest, reconciliation buckets, and unquoted ISINs.
   */
  public record JoinReport(
      RunManifest manifest,
      PriceDiffSummary priceDiffSummary,
      List<String> unquotedMasterIsins,
      List<String> conflictingMasterIsins,
      List<JoinedRow> previewRows) {}

  private final PricingService pricingService;
  private final HolidayCalendar defaultCalendar;

  public JoinedBatchService(PricingService pricingService, HolidayCalendar defaultCalendar) {
    this.pricingService = pricingService;
    this.defaultCalendar = defaultCalendar;
  }

  /** Executes a deterministic two-file join pricing batch and writes CSV + JSON manifest. */
  public JoinReport run(JoinConfig config) throws IOException {
    ColumnMapper mapper =
        config.columnMapper() != null ? config.columnMapper() : new ColumnMapper();
    QuoteChoice choice =
        config.quoteChoice() != null ? config.quoteChoice() : QuoteChoice.WEIGHTED_AVERAGE_YIELD;
    int lag = Math.max(0, config.settlementLag());

    CompactMasterIndex masterIndex = indexBondMaster(config.bondMasterCsv(), mapper);
    String inputSha = RunManifestWriter.sha256(config.tradeOrQuoteCsv());

    long totalRows = 0L;
    long okCount = 0L;
    long errorCount = 0L;
    long within005 = 0L;
    long between005And05 = 0L;
    long above05 = 0L;
    boolean hasTradeDateCol = false;
    Map<ErrorCode, Long> errorBreakdown = new EnumMap<>(ErrorCode.class);
    List<JoinedRow> previewRows = new ArrayList<>();

    Path parent = config.outputCsv().getParent();
    if (parent != null) {
      Files.createDirectories(parent);
    }

    try (PreparedCsv prepared = CsvSupport.open(config.tradeOrQuoteCsv());
        CSVParser parser = prepared.format().parse(prepared.reader());
        BufferedWriter writer =
            new BufferedWriter(
                Files.newBufferedWriter(config.outputCsv(), StandardCharsets.UTF_8), 65_536)) {
      List<String> headers = parser.getHeaderNames();
      Optional<String> headerErr = CsvSupport.validateHeaders(headers);
      if (headerErr.isPresent()) {
        throw new IllegalArgumentException(headerErr.get());
      }
      writer.write(OUTPUT_HEADER);

      Map<String, Integer> cols = mapper.resolveCanonicalColumns(headers);
      int isinIdx = cols.getOrDefault("isin", -1);
      int tradeDateIdx = cols.getOrDefault(ColumnMapper.CANONICAL_VALUATION_DATE, -1);
      hasTradeDateCol = tradeDateIdx >= 0;
      int reportedPriceIdx = cols.getOrDefault(ColumnMapper.CANONICAL_CLEAN_PRICE, -1);

      int quoteIdx = resolveQuoteColIndex(cols, choice);
      QuoteUnit quoteUnit =
          quoteIdx >= 0 && quoteIdx < headers.size()
              ? mapper.unitForHeader(headers.get(quoteIdx))
              : QuoteUnit.DECIMAL;
      QuoteType targetQuoteType =
          choice == QuoteChoice.WEIGHTED_AVERAGE_PRICE ? QuoteType.CLEAN_PRICE : QuoteType.YIELD;

      for (CSVRecord record : parser) {
        if (CsvSupport.isEffectivelyBlankRecord(record)) {
          continue;
        }
        long rowIndex = totalRows++;
        JoinedRow row =
            processJoinedRow(
                rowIndex,
                record,
                isinIdx,
                tradeDateIdx,
                reportedPriceIdx,
                quoteIdx,
                quoteUnit,
                targetQuoteType,
                masterIndex,
                config.valuationDate(),
                config.overrideValuationDate(),
                lag);

        if ("OK".equals(row.status())) {
          okCount++;
        } else {
          errorCount++;
          if (row.errorCode() != null && !row.errorCode().isEmpty()) {
            ErrorCode code = ErrorCode.valueOf(row.errorCode());
            errorBreakdown.merge(code, 1L, Long::sum);
          }
        }

        if (!row.priceDiff().isEmpty()) {
          double absDiff = Math.abs(Double.parseDouble(row.priceDiff()));
          if (absDiff <= 0.05) {
            within005++;
          } else if (absDiff <= 0.5) {
            between005And05++;
          } else {
            above05++;
          }
        }

        writeCsvRow(writer, row);
        if (previewRows.size() < 500) {
          previewRows.add(row);
        }
      }
    }

    if (totalRows == 0L) {
      throw new IllegalArgumentException(
          "0 rows read from trade/quote input: file contains headers only or zero data records.");
    }

    String outputSha = RunManifestWriter.sha256(config.outputCsv());
    String datePolicy =
        config.overrideValuationDate()
            ? "UI_OVERRIDE_PLUS_LAG"
            : (hasTradeDateCol ? "TRADE_DATE_PLUS_LAG" : "BATCH_VALUATION_DATE_PLUS_LAG");
    String manifestValDate =
        config.valuationDate() != null ? config.valuationDate().toString() : "PER_ROW_TRADE_DATE";

    RunManifest manifest =
        new RunManifest(
            BatchJobService.ENGINE_VERSION,
            manifestValDate,
            lag,
            BatchJobService.DEFAULT_CHUNK_SIZE,
            1,
            OutputRounding.policySummary(),
            config.calendarId(),
            config.tradeOrQuoteCsv().toString().replace('\\', '/'),
            inputSha,
            config.outputCsv().toString().replace('\\', '/'),
            outputSha,
            totalRows,
            okCount,
            errorCount,
            errorBreakdown,
            datePolicy,
            config.overrideValuationDate());
    if (config.manifestJson() != null) {
      RunManifestWriter.write(config.manifestJson(), manifest);
    }

    List<String> unquoted = masterIndex.collectUnquotedIsins();
    List<String> conflicts = masterIndex.collectConflictingIsins();

    return new JoinReport(
        manifest,
        new PriceDiffSummary(within005, between005And05, above05),
        unquoted,
        conflicts,
        List.copyOf(previewRows));
  }

  private JoinedRow processJoinedRow(
      long rowIndex,
      CSVRecord record,
      int isinIdx,
      int tradeDateIdx,
      int reportedPriceIdx,
      int quoteIdx,
      QuoteUnit quoteUnit,
      QuoteType quoteType,
      CompactMasterIndex masterIndex,
      LocalDate fallbackValuationDate,
      boolean overrideValuationDate,
      int lag) {
    String isin = ColumnMapper.normalizeIsin(cell(record, isinIdx));
    String rawTradeDate = cell(record, tradeDateIdx).trim();
    String rawReportedPrice = cell(record, reportedPriceIdx).trim();
    Double reportedPrice = parseOptionalFiniteDouble(rawReportedPrice);
    String formattedReportedPrice =
        reportedPrice == null ? "" : OutputRounding.formatPrice(reportedPrice);

    LocalDate rowValDate = null;
    if (overrideValuationDate) {
      rowValDate = fallbackValuationDate;
    } else if (tradeDateIdx >= 0 && !isBlankOrDash(rawTradeDate)) {
      try {
        rowValDate = ValueParser.parseDate(rawTradeDate, true);
      } catch (DateTimeParseException ex) {
        return errRow(
            rowIndex,
            isin,
            rawTradeDate,
            "",
            "",
            ErrorCode.BAD_DATE,
            "invalid tradeDate: " + ValueParser.snippet(ex.getMessage()),
            formattedReportedPrice);
      }
    } else {
      rowValDate = fallbackValuationDate;
    }

    if (rowValDate == null) {
      return errRow(
          rowIndex,
          isin,
          rawTradeDate,
          "",
          "",
          ErrorCode.MISSING_FIELD,
          "missing valuationDate / tradeDate",
          formattedReportedPrice);
    }

    String valDateStr = rowValDate.toString();
    String settleDateStr =
        defaultCalendar != null
            ? BondValidator.computeSettlementDate(rowValDate, lag, defaultCalendar).toString()
            : "";

    if (isin.isEmpty()) {
      return errRow(
          rowIndex,
          "",
          rawTradeDate,
          valDateStr,
          settleDateStr,
          ErrorCode.MISSING_FIELD,
          "missing isin",
          formattedReportedPrice);
    }

    int slot = masterIndex.findSlot(isin);
    if (slot < 0) {
      return errRow(
          rowIndex,
          isin,
          rawTradeDate,
          valDateStr,
          settleDateStr,
          ErrorCode.NO_BOND_MASTER,
          "no bond master term sheet for ISIN " + isin,
          formattedReportedPrice);
    }
    if (masterIndex.isConflict(slot)) {
      return errRow(
          rowIndex,
          isin,
          rawTradeDate,
          valDateStr,
          settleDateStr,
          ErrorCode.DUPLICATE_BOND_MASTER,
          "conflicting duplicate bond master rows for ISIN " + isin,
          formattedReportedPrice);
    }

    masterIndex.markMatched(slot);
    String rawQuote = cell(record, quoteIdx).trim();
    if (isBlankOrDash(rawQuote)) {
      return errRow(
          rowIndex,
          isin,
          rawTradeDate,
          valDateStr,
          settleDateStr,
          ErrorCode.MISSING_FIELD,
          "blank or '-' quote value",
          formattedReportedPrice);
    }

    boolean allowPercent = quoteType != QuoteType.CLEAN_PRICE && quoteType != QuoteType.DIRTY_PRICE;
    ValueParser.ParsedNumber parsedNum = ValueParser.parseNumber(rawQuote, allowPercent);
    if (parsedNum == null) {
      return errRow(
          rowIndex,
          isin,
          rawTradeDate,
          valDateStr,
          settleDateStr,
          ErrorCode.BAD_NUMBER,
          "non-numeric quote value: " + ValueParser.snippet(rawQuote),
          formattedReportedPrice);
    }
    String convertedQuote;
    if (parsedNum.hasPercentSuffix()) {
      convertedQuote = parsedNum.decimalValue().stripTrailingZeros().toPlainString();
    } else if (quoteUnit == QuoteUnit.PERCENT) {
      convertedQuote =
          parsedNum.decimalValue().divide(ONE_HUNDRED).stripTrailingZeros().toPlainString();
    } else {
      convertedQuote = parsedNum.decimalValue().toPlainString();
    }

    RawBondInput joined =
        masterIndex.buildJoinedRawBondInput(slot, isin, quoteType, convertedQuote);

    PriceResult res = pricingService.price(joined, rowValDate, lag);
    if (res instanceof PriceResult.Err err) {
      return errRow(
          rowIndex,
          isin,
          rawTradeDate,
          valDateStr,
          settleDateStr,
          err.errorCode(),
          err.detail(),
          formattedReportedPrice);
    }

    PriceResult.Ok ok = (PriceResult.Ok) res;
    String impliedPrice = OutputRounding.formatPrice(ok.clean());
    String priceDiff = "";
    if (reportedPrice != null) {
      priceDiff = OutputRounding.formatPrice(ok.clean() - reportedPrice);
    }

    return new JoinedRow(
        rowIndex,
        isin,
        rawTradeDate,
        valDateStr,
        settleDateStr,
        "OK",
        "",
        "",
        OutputRounding.formatPrice(ok.clean()),
        OutputRounding.formatPrice(ok.dirty()),
        OutputRounding.formatPrice(ok.accrued()),
        OutputRounding.formatYield(ok.ytm()),
        OutputRounding.formatPrice(ok.modifiedDuration()),
        OutputRounding.formatPrice(ok.convexity()),
        OutputRounding.formatPrice(ok.dv01()),
        impliedPrice,
        formattedReportedPrice,
        priceDiff);
  }

  private static int resolveQuoteColIndex(Map<String, Integer> cols, QuoteChoice choice) {
    return switch (choice) {
      case WEIGHTED_AVERAGE_YIELD -> cols.getOrDefault("quote_value", -1);
      case LAST_TRADE_YIELD -> cols.getOrDefault(ColumnMapper.CANONICAL_LAST_TRADE_YIELD, -1);
      case WEIGHTED_AVERAGE_PRICE -> cols.getOrDefault(ColumnMapper.CANONICAL_CLEAN_PRICE, -1);
    };
  }

  private static CompactMasterIndex indexBondMaster(Path bondMasterCsv, ColumnMapper mapper)
      throws IOException {
    CompactMasterIndex index = new CompactMasterIndex();
    long masterRows = 0L;
    try (PreparedCsv prepared = CsvSupport.open(bondMasterCsv);
        CSVParser parser = prepared.format().parse(prepared.reader())) {
      List<String> headers = parser.getHeaderNames();
      Optional<String> headerErr = CsvSupport.validateHeaders(headers);
      if (headerErr.isPresent()) {
        throw new IllegalArgumentException(headerErr.get());
      }
      int[] indices = mapper.resolveHeaderIndices(headers);
      for (CSVRecord record : parser) {
        if (CsvSupport.isEffectivelyBlankRecord(record)) {
          continue;
        }
        masterRows++;
        RawBondInput raw = ColumnMapper.mapRecord(record, indices);
        String isin = ColumnMapper.normalizeIsin(raw.isin());
        if (isin.isEmpty()) {
          continue;
        }
        String signature = termSheetSignature(raw);
        index.putOrCheckConflict(isin, raw, signature);
      }
    }
    if (masterRows == 0L) {
      throw new IllegalArgumentException(
          "0 rows read from bond master input: file contains headers only or zero data records.");
    }
    return index;
  }

  private static String termSheetSignature(RawBondInput raw) {
    return normalizeDateToken(raw.issueDate())
        + "|"
        + normalizeDateToken(raw.maturityDate())
        + "|"
        + normalizeNumberToken(raw.faceValue())
        + "|"
        + normUpper(raw.couponType())
        + "|"
        + normalizeNumberToken(raw.couponRate())
        + "|"
        + normalizeNumberToken(raw.frequency())
        + "|"
        + normalizeDayCountToken(raw.dayCount())
        + "|"
        + (isBlankOrDash(raw.rollConvention())
            ? "MODIFIED_FOLLOWING"
            : normUpper(raw.rollConvention()))
        + "|"
        + normUpper(raw.calendarId())
        + "|"
        + (isBlankOrDash(raw.stubType()) ? "NONE" : normUpper(raw.stubType()))
        + "|"
        + (isBlankOrDash(raw.currency()) ? "INR" : normUpper(raw.currency()))
        + "|"
        + normUpper(raw.discountCurveId())
        + "|"
        + normUpper(raw.spreadCurveId());
  }

  private static String normalizeDateToken(String raw) {
    if (raw == null) {
      return "";
    }
    try {
      return BondValidator.parseFlexibleDate(raw).toString();
    } catch (DateTimeParseException ex) {
      return raw.trim().toUpperCase(Locale.ROOT);
    }
  }

  private static String normalizeNumberToken(String raw) {
    if (ValueParser.isMissingToken(raw)) {
      return "";
    }
    ValueParser.ParsedNumber parsed = ValueParser.parseNumber(raw, true);
    if (parsed != null) {
      return parsed.decimalValue().stripTrailingZeros().toPlainString();
    }
    return raw.trim();
  }

  private static String normalizeDayCountToken(String raw) {
    Optional<DayCount> dc = DayCountRegistry.find(raw);
    return dc.isPresent() ? dc.get().id().name() : normUpper(raw);
  }

  private static String normUpper(String s) {
    return s == null ? "" : s.trim().toUpperCase(Locale.ROOT);
  }

  private static String cell(CSVRecord record, int colIdx) {
    if (colIdx < 0 || colIdx >= record.size()) {
      return "";
    }
    String val = record.get(colIdx);
    return val == null ? "" : val;
  }

  private static boolean isBlankOrDash(String raw) {
    return ValueParser.isMissingToken(raw);
  }

  private static Double parseOptionalFiniteDouble(String raw) {
    if (isBlankOrDash(raw)) {
      return null;
    }
    ValueParser.ParsedNumber parsed = ValueParser.parseNumber(raw, false);
    return parsed == null ? null : parsed.value();
  }

  private static JoinedRow errRow(
      long rowIndex,
      String isin,
      String tradeDate,
      String valDate,
      String settleDate,
      ErrorCode code,
      String detail,
      String reportedWeightedPrice) {
    return new JoinedRow(
        rowIndex,
        isin,
        tradeDate,
        valDate,
        settleDate,
        "ERR",
        code.name(),
        detail,
        "",
        "",
        "",
        "",
        "",
        "",
        "",
        "",
        reportedWeightedPrice,
        "");
  }

  private static void writeCsvRow(BufferedWriter writer, JoinedRow row) throws IOException {
    StringBuilder sb = new StringBuilder(256);
    sb.append(row.rowIndex()).append(',');
    appendCsv(sb, row.isin());
    sb.append(',');
    appendCsv(sb, row.tradeDate());
    sb.append(',');
    appendCsv(sb, row.valuationDate());
    sb.append(',');
    appendCsv(sb, row.settlementDate());
    sb.append(',');
    appendCsv(sb, row.status());
    sb.append(',');
    appendCsv(sb, row.errorCode());
    sb.append(',');
    appendCsv(sb, row.errorDetail());
    sb.append(',');
    appendCsv(sb, row.cleanPrice());
    sb.append(',');
    appendCsv(sb, row.dirtyPrice());
    sb.append(',');
    appendCsv(sb, row.accrued());
    sb.append(',');
    appendCsv(sb, row.ytm());
    sb.append(',');
    appendCsv(sb, row.modifiedDuration());
    sb.append(',');
    appendCsv(sb, row.convexity());
    sb.append(',');
    appendCsv(sb, row.dv01());
    sb.append(',');
    appendCsv(sb, row.impliedPriceFromYield());
    sb.append(',');
    appendCsv(sb, row.reportedWeightedPrice());
    sb.append(',');
    appendCsv(sb, row.priceDiff());
    sb.append('\n');
    writer.write(sb.toString());
  }

  private static void appendCsv(StringBuilder sb, String value) {
    if (value == null || value.isEmpty()) {
      return;
    }
    if (value.indexOf(',') < 0 && value.indexOf('"') < 0 && value.indexOf('\n') < 0) {
      sb.append(value);
      return;
    }
    sb.append('"');
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      if (c == '"') {
        sb.append("\"\"");
      } else {
        sb.append(c);
      }
    }
    sb.append('"');
  }

  /**
   * Compact primitive-backed open-addressing index keeping 1M unique bond masters around ~60-75 MB
   * heap so 1M master + 1M quote CSV joins succeed within {@code -Xmx256m}.
   */
  private static final class CompactMasterIndex {
    private static final byte FLAG_CONFLICT = 1;
    private static final byte FLAG_MATCHED = 2;
    private static final byte FLAG_FALLBACK = 4;

    private final List<String> stringDict = new ArrayList<>();
    private final Map<String, Integer> stringInternMap = new HashMap<>();
    private final Map<Integer, RawBondInput> fallbackRaw = new HashMap<>();

    private byte[] isinData = new byte[4096];
    private int isinDataLen = 0;
    private int[] isinOffsets = new int[257];
    private int[] issueEpochDays = new int[256];
    private int[] maturityEpochDays = new int[256];
    private double[] faceValues = new double[256];
    private double[] couponRates = new double[256];
    private int[] frequencies = new int[256];
    private long[] sigHashes = new long[256];
    private short[] couponTypeIdx = new short[256];
    private short[] dayCountIdx = new short[256];
    private short[] rollIdx = new short[256];
    private short[] calIdx = new short[256];
    private short[] stubIdx = new short[256];
    private short[] currIdx = new short[256];
    private short[] discIdx = new short[256];
    private short[] spreadIdx = new short[256];
    private byte[] state = new byte[256];
    private int size = 0;

    private int[] hashSlots;

    CompactMasterIndex() {
      this.hashSlots = new int[512];
      Arrays.fill(this.hashSlots, -1);
      internString("");
    }

    void putOrCheckConflict(String isin, RawBondInput raw, String signature) {
      byte[] keyBytes = isin.getBytes(StandardCharsets.UTF_8);
      long sigHash = fnv1a64(signature);
      if ((size + 1) * 10 >= hashSlots.length * 7) {
        rehash(hashSlots.length * 2);
      }
      int mask = hashSlots.length - 1;
      int pos = mixHash(keyBytes) & mask;
      while (true) {
        int slot = hashSlots[pos];
        if (slot == -1) {
          int newSlot = appendEntry(keyBytes, raw, sigHash);
          hashSlots[pos] = newSlot;
          return;
        }
        if (equalsIsin(slot, keyBytes)) {
          if ((state[slot] & FLAG_CONFLICT) == 0 && !matchesEntry(slot, raw, sigHash)) {
            state[slot] |= FLAG_CONFLICT;
          }
          return;
        }
        pos = (pos + 1) & mask;
      }
    }

    int findSlot(String isin) {
      byte[] keyBytes = isin.getBytes(StandardCharsets.UTF_8);
      int mask = hashSlots.length - 1;
      int pos = mixHash(keyBytes) & mask;
      while (true) {
        int slot = hashSlots[pos];
        if (slot == -1) {
          return -1;
        }
        if (equalsIsin(slot, keyBytes)) {
          return slot;
        }
        pos = (pos + 1) & mask;
      }
    }

    boolean isConflict(int slot) {
      return (state[slot] & FLAG_CONFLICT) != 0;
    }

    void markMatched(int slot) {
      state[slot] |= FLAG_MATCHED;
    }

    RawBondInput buildJoinedRawBondInput(
        int slot, String isin, QuoteType quoteType, String convertedQuote) {
      if ((state[slot] & FLAG_FALLBACK) != 0) {
        RawBondInput raw = fallbackRaw.get(slot);
        return new RawBondInput(
            isin,
            raw.issueDate(),
            raw.maturityDate(),
            raw.faceValue(),
            raw.couponType(),
            raw.couponRate(),
            raw.frequency(),
            raw.dayCount(),
            raw.rollConvention(),
            raw.calendarId(),
            raw.stubType(),
            raw.currency(),
            raw.discountCurveId(),
            raw.spreadCurveId(),
            quoteType.name(),
            convertedQuote);
      }
      return new RawBondInput(
          isin,
          LocalDate.ofEpochDay(issueEpochDays[slot]).toString(),
          LocalDate.ofEpochDay(maturityEpochDays[slot]).toString(),
          Double.toString(faceValues[slot]),
          stringDict.get(couponTypeIdx[slot]),
          Double.toString(couponRates[slot]),
          Integer.toString(frequencies[slot]),
          stringDict.get(dayCountIdx[slot]),
          stringDict.get(rollIdx[slot]),
          stringDict.get(calIdx[slot]),
          stringDict.get(stubIdx[slot]),
          stringDict.get(currIdx[slot]),
          nullIfEmpty(stringDict.get(discIdx[slot])),
          nullIfEmpty(stringDict.get(spreadIdx[slot])),
          quoteType.name(),
          convertedQuote);
    }

    List<String> collectUnquotedIsins() {
      Set<String> out = new TreeSet<>();
      for (int i = 0; i < size; i++) {
        if ((state[i] & FLAG_CONFLICT) == 0 && (state[i] & FLAG_MATCHED) == 0) {
          out.add(readIsin(i));
        }
      }
      return List.copyOf(out);
    }

    List<String> collectConflictingIsins() {
      Set<String> out = new TreeSet<>();
      for (int i = 0; i < size; i++) {
        if ((state[i] & FLAG_CONFLICT) != 0) {
          out.add(readIsin(i));
        }
      }
      return List.copyOf(out);
    }

    private int appendEntry(byte[] keyBytes, RawBondInput raw, long sigHash) {
      if (size >= issueEpochDays.length) {
        growCapacity(issueEpochDays.length * 2);
      }
      int slot = size++;
      isinOffsets[slot] = isinDataLen;
      ensureIsinCapacity(isinDataLen + keyBytes.length);
      System.arraycopy(keyBytes, 0, isinData, isinDataLen, keyBytes.length);
      isinDataLen += keyBytes.length;
      isinOffsets[slot + 1] = isinDataLen;
      sigHashes[slot] = sigHash;

      try {
        LocalDate iss = BondValidator.parseFlexibleDate(raw.issueDate());
        LocalDate mat = BondValidator.parseFlexibleDate(raw.maturityDate());
        ValueParser.ParsedNumber face = ValueParser.parseNumber(raw.faceValue(), false);
        ValueParser.ParsedNumber coup = ValueParser.parseNumber(raw.couponRate(), true);
        int freq = Integer.parseInt(raw.frequency().trim());
        Optional<DayCount> dc = DayCountRegistry.find(raw.dayCount());
        if (face == null || coup == null || dc.isEmpty()) {
          throw new IllegalArgumentException("unpackable");
        }
        issueEpochDays[slot] = (int) iss.toEpochDay();
        maturityEpochDays[slot] = (int) mat.toEpochDay();
        faceValues[slot] = face.value();
        couponRates[slot] = coup.value();
        frequencies[slot] = freq;
        couponTypeIdx[slot] = internString(normUpper(raw.couponType()));
        dayCountIdx[slot] = internString(dc.get().id().name());
        rollIdx[slot] =
            internString(
                isBlankOrDash(raw.rollConvention())
                    ? "MODIFIED_FOLLOWING"
                    : normUpper(raw.rollConvention()));
        calIdx[slot] = internString(raw.calendarId() == null ? "" : raw.calendarId().trim());
        stubIdx[slot] =
            internString(isBlankOrDash(raw.stubType()) ? "NONE" : normUpper(raw.stubType()));
        currIdx[slot] =
            internString(isBlankOrDash(raw.currency()) ? "INR" : normUpper(raw.currency()));
        discIdx[slot] =
            internString(raw.discountCurveId() == null ? "" : raw.discountCurveId().trim());
        spreadIdx[slot] =
            internString(raw.spreadCurveId() == null ? "" : raw.spreadCurveId().trim());
        state[slot] = 0;
      } catch (RuntimeException ex) {
        state[slot] = FLAG_FALLBACK;
        fallbackRaw.put(slot, raw);
      }
      return slot;
    }

    private boolean matchesEntry(int slot, RawBondInput raw, long sigHash) {
      if (sigHashes[slot] != sigHash) {
        return false;
      }
      if ((state[slot] & FLAG_FALLBACK) != 0) {
        return termSheetSignature(fallbackRaw.get(slot)).equals(termSheetSignature(raw));
      }
      try {
        LocalDate iss = BondValidator.parseFlexibleDate(raw.issueDate());
        LocalDate mat = BondValidator.parseFlexibleDate(raw.maturityDate());
        ValueParser.ParsedNumber face = ValueParser.parseNumber(raw.faceValue(), false);
        ValueParser.ParsedNumber coup = ValueParser.parseNumber(raw.couponRate(), true);
        int freq = Integer.parseInt(raw.frequency().trim());
        Optional<DayCount> dc = DayCountRegistry.find(raw.dayCount());
        if (face == null || coup == null || dc.isEmpty()) {
          return false;
        }
        return issueEpochDays[slot] == (int) iss.toEpochDay()
            && maturityEpochDays[slot] == (int) mat.toEpochDay()
            && Double.compare(faceValues[slot], face.value()) == 0
            && Double.compare(couponRates[slot], coup.value()) == 0
            && frequencies[slot] == freq
            && stringDict.get(dayCountIdx[slot]).equals(dc.get().id().name());
      } catch (RuntimeException ex) {
        return false;
      }
    }

    private short internString(String value) {
      String safe = value == null ? "" : value;
      Integer existing = stringInternMap.get(safe);
      if (existing != null) {
        return existing.shortValue();
      }
      int idx = stringDict.size();
      stringDict.add(safe);
      if (idx < Short.MAX_VALUE) {
        stringInternMap.put(safe, idx);
      }
      return (short) idx;
    }

    private static String nullIfEmpty(String s) {
      return (s == null || s.isEmpty()) ? null : s;
    }

    private void growCapacity(int newCap) {
      isinOffsets = Arrays.copyOf(isinOffsets, newCap + 1);
      issueEpochDays = Arrays.copyOf(issueEpochDays, newCap);
      maturityEpochDays = Arrays.copyOf(maturityEpochDays, newCap);
      faceValues = Arrays.copyOf(faceValues, newCap);
      couponRates = Arrays.copyOf(couponRates, newCap);
      frequencies = Arrays.copyOf(frequencies, newCap);
      sigHashes = Arrays.copyOf(sigHashes, newCap);
      couponTypeIdx = Arrays.copyOf(couponTypeIdx, newCap);
      dayCountIdx = Arrays.copyOf(dayCountIdx, newCap);
      rollIdx = Arrays.copyOf(rollIdx, newCap);
      calIdx = Arrays.copyOf(calIdx, newCap);
      stubIdx = Arrays.copyOf(stubIdx, newCap);
      currIdx = Arrays.copyOf(currIdx, newCap);
      discIdx = Arrays.copyOf(discIdx, newCap);
      spreadIdx = Arrays.copyOf(spreadIdx, newCap);
      state = Arrays.copyOf(state, newCap);
    }

    private void ensureIsinCapacity(int needed) {
      if (needed <= isinData.length) {
        return;
      }
      int nextCap = isinData.length;
      while (nextCap < needed) {
        nextCap *= 2;
      }
      isinData = Arrays.copyOf(isinData, nextCap);
    }

    private void rehash(int newLen) {
      int[] next = new int[newLen];
      Arrays.fill(next, -1);
      int mask = newLen - 1;
      for (int slot = 0; slot < size; slot++) {
        int off = isinOffsets[slot];
        int len = isinOffsets[slot + 1] - off;
        int pos = mixHashRange(isinData, off, len) & mask;
        while (next[pos] != -1) {
          pos = (pos + 1) & mask;
        }
        next[pos] = slot;
      }
      this.hashSlots = next;
    }

    private boolean equalsIsin(int slot, byte[] keyBytes) {
      int off = isinOffsets[slot];
      int len = isinOffsets[slot + 1] - off;
      return Arrays.equals(isinData, off, off + len, keyBytes, 0, keyBytes.length);
    }

    private String readIsin(int slot) {
      int off = isinOffsets[slot];
      int len = isinOffsets[slot + 1] - off;
      return new String(isinData, off, len, StandardCharsets.UTF_8);
    }

    private static int mixHash(byte[] b) {
      return mixHashRange(b, 0, b.length);
    }

    private static int mixHashRange(byte[] b, int off, int len) {
      int h = 0x811c9dc5;
      for (int i = 0; i < len; i++) {
        h ^= (b[off + i] & 0xff);
        h *= 0x01000193;
      }
      h ^= (h >>> 16);
      return h;
    }

    private static long fnv1a64(String s) {
      long h = 0xcbf29ce484222325L;
      for (int i = 0; i < s.length(); i++) {
        h ^= s.charAt(i);
        h *= 0x100000001b3L;
      }
      return h;
    }
  }
}
