package com.yubi.bondengine.application;

import com.yubi.bondengine.adapters.out.csv.ColumnMapper;
import com.yubi.bondengine.adapters.out.csv.ColumnMapper.QuoteUnit;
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
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.Reader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;

/**
 * Joins a {@code BOND_MASTER} CSV with a {@code TRADE_REPORT} or {@code MARKET_QUOTES} CSV by
 * normalized ISIN, converting percent yields at the adapter boundary, computing per-row {@code
 * tradeDate + lag} settlement dates, and emitting price-reconciliation buckets without tuning gaps.
 */
public final class JoinedBatchService {

  private static final BigDecimal ONE_HUNDRED = BigDecimal.valueOf(100);
  private static final CSVFormat CSV_FORMAT =
      CSVFormat.DEFAULT
          .builder()
          .setHeader()
          .setSkipHeaderRecord(true)
          .setIgnoreEmptyLines(true)
          .setIgnoreSurroundingSpaces(true)
          .setTrim(true)
          .get();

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

    MasterIndex masterIndex = indexBondMaster(config.bondMasterCsv(), mapper);
    String inputSha = RunManifestWriter.sha256(config.tradeOrQuoteCsv());

    long totalRows = 0L;
    long okCount = 0L;
    long errorCount = 0L;
    long within005 = 0L;
    long between005And05 = 0L;
    long above05 = 0L;
    boolean hasTradeDateCol = false;
    Map<ErrorCode, Long> errorBreakdown = new EnumMap<>(ErrorCode.class);
    Set<String> matchedMasterIsins = new HashSet<>();
    List<JoinedRow> previewRows = new ArrayList<>();

    Path parent = config.outputCsv().getParent();
    if (parent != null) {
      Files.createDirectories(parent);
    }

    try (Reader reader = Files.newBufferedReader(config.tradeOrQuoteCsv(), StandardCharsets.UTF_8);
        CSVParser parser = CSV_FORMAT.parse(reader);
        BufferedWriter writer =
            new BufferedWriter(
                Files.newBufferedWriter(config.outputCsv(), StandardCharsets.UTF_8), 65_536)) {
      writer.write(OUTPUT_HEADER);

      List<String> headers = parser.getHeaderNames();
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
                matchedMasterIsins,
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

    List<String> unquoted = new ArrayList<>();
    for (String validIsin : masterIndex.validIsins()) {
      if (!matchedMasterIsins.contains(validIsin)) {
        unquoted.add(validIsin);
      }
    }

    return new JoinReport(
        manifest,
        new PriceDiffSummary(within005, between005And05, above05),
        List.copyOf(unquoted),
        List.copyOf(masterIndex.conflictingIsins()),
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
      MasterIndex masterIndex,
      Set<String> matchedMasterIsins,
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
        rowValDate = BondValidator.parseFlexibleDate(rawTradeDate);
      } catch (DateTimeParseException ex) {
        return errRow(
            rowIndex,
            isin,
            rawTradeDate,
            "",
            "",
            ErrorCode.BAD_DATE,
            "invalid tradeDate: " + rawTradeDate,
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

    MasterEntry entry = masterIndex.entries().get(isin);
    if (entry == null) {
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
    if (entry.conflict()) {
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

    matchedMasterIsins.add(isin);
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

    String convertedQuote;
    try {
      BigDecimal parsed = new BigDecimal(rawQuote);
      double finiteCheck = parsed.doubleValue();
      if (!Double.isFinite(finiteCheck)) {
        return errRow(
            rowIndex,
            isin,
            rawTradeDate,
            valDateStr,
            settleDateStr,
            ErrorCode.BAD_NUMBER,
            "non-finite quote value: " + rawQuote,
            formattedReportedPrice);
      }
      convertedQuote =
          quoteUnit == QuoteUnit.PERCENT
              ? parsed.divide(ONE_HUNDRED).stripTrailingZeros().toPlainString()
              : parsed.toPlainString();
    } catch (NumberFormatException ex) {
      return errRow(
          rowIndex,
          isin,
          rawTradeDate,
          valDateStr,
          settleDateStr,
          ErrorCode.BAD_NUMBER,
          "non-numeric quote value: " + rawQuote,
          formattedReportedPrice);
    }

    RawBondInput master = entry.raw();
    RawBondInput joined =
        new RawBondInput(
            isin,
            master.issueDate(),
            master.maturityDate(),
            master.faceValue(),
            master.couponType(),
            master.couponRate(),
            master.frequency(),
            master.dayCount(),
            master.rollConvention(),
            master.calendarId(),
            master.stubType(),
            master.currency(),
            master.discountCurveId(),
            master.spreadCurveId(),
            quoteType.name(),
            convertedQuote);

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

  private static MasterIndex indexBondMaster(Path bondMasterCsv, ColumnMapper mapper)
      throws IOException {
    Map<String, MasterEntry> entries = new HashMap<>();
    Set<String> validIsins = new TreeSet<>();
    Set<String> conflictingIsins = new TreeSet<>();

    try (Reader reader = Files.newBufferedReader(bondMasterCsv, StandardCharsets.UTF_8);
        CSVParser parser = CSV_FORMAT.parse(reader)) {
      int[] indices = mapper.resolveHeaderIndices(parser.getHeaderNames());
      for (CSVRecord record : parser) {
        RawBondInput raw = ColumnMapper.mapRecord(record, indices);
        String isin = ColumnMapper.normalizeIsin(raw.isin());
        if (isin.isEmpty()) {
          continue;
        }
        String signature = termSheetSignature(raw);
        MasterEntry existing = entries.get(isin);
        if (existing == null) {
          entries.put(isin, new MasterEntry(raw, signature, false));
          validIsins.add(isin);
        } else if (!existing.conflict() && !existing.signature().equals(signature)) {
          entries.put(isin, new MasterEntry(existing.raw(), existing.signature(), true));
          validIsins.remove(isin);
          conflictingIsins.add(isin);
        }
      }
    }
    return new MasterIndex(entries, validIsins, conflictingIsins);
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
    if (raw == null || raw.trim().isEmpty()) {
      return "";
    }
    try {
      return new BigDecimal(raw.trim()).stripTrailingZeros().toPlainString();
    } catch (NumberFormatException ex) {
      return raw.trim();
    }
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
    if (raw == null) {
      return true;
    }
    String trimmed = raw.trim();
    return trimmed.isEmpty() || "-".equals(trimmed);
  }

  private static Double parseOptionalFiniteDouble(String raw) {
    if (isBlankOrDash(raw)) {
      return null;
    }
    try {
      double v = Double.parseDouble(raw);
      return Double.isFinite(v) ? v : null;
    } catch (NumberFormatException ex) {
      return null;
    }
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

  private record MasterEntry(RawBondInput raw, String signature, boolean conflict) {}

  private record MasterIndex(
      Map<String, MasterEntry> entries, Set<String> validIsins, Set<String> conflictingIsins) {}
}
