package com.yubi.bondengine.adapters.in;

import com.yubi.bondengine.adapters.out.csv.ColumnMapper;
import com.yubi.bondengine.adapters.out.csv.CsvSupport;
import com.yubi.bondengine.adapters.out.csv.CsvSupport.PreparedCsv;
import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;

/**
 * Classifies uploaded or CLI-supplied CSV files from their normalized headers and streams row
 * counts without emitting per-row validation errors on non-master files.
 */
public final class CsvFileProfiler {

  /** Supported CSV classifications inferred strictly from normalized headers. */
  public enum FileKind {
    BOND_MASTER,
    MARKET_QUOTES,
    TRADE_REPORT,
    UNKNOWN
  }

  /** Immutable summary produced by profiling a CSV input. */
  public record FileProfile(
      FileKind kind,
      long dataRows,
      List<String> rawHeaders,
      List<String> normalizedHeaders,
      String summaryMessage) {}

  private final ColumnMapper columnMapper;

  public CsvFileProfiler() {
    this(new ColumnMapper());
  }

  public CsvFileProfiler(ColumnMapper columnMapper) {
    this.columnMapper = columnMapper;
  }

  /** Profiles a CSV file on disk in bounded memory by streaming rows. */
  public FileProfile profile(Path csvPath) throws IOException {
    try (PreparedCsv prepared = CsvSupport.open(csvPath)) {
      return profilePrepared(prepared);
    } catch (IllegalArgumentException | IllegalStateException ex) {
      return new FileProfile(FileKind.UNKNOWN, 0L, List.of(), List.of(), ex.getMessage());
    }
  }

  /** Profiles an in-memory CSV payload. */
  public FileProfile profileString(String csvContent) throws IOException {
    if (csvContent == null || CsvSupport.stripBom(csvContent).isBlank()) {
      return new FileProfile(
          FileKind.UNKNOWN,
          0L,
          List.of(),
          List.of(),
          "Unknown CSV file format with 0 rows; file is empty or missing headers.");
    }
    try (PreparedCsv prepared = CsvSupport.openString(csvContent)) {
      return profilePrepared(prepared);
    } catch (IllegalArgumentException | IllegalStateException ex) {
      return new FileProfile(FileKind.UNKNOWN, 0L, List.of(), List.of(), ex.getMessage());
    }
  }

  /** Profiles any CSV {@link Reader} by classifying headers and streaming row count. */
  public FileProfile profile(Reader reader) throws IOException {
    try (PreparedCsv prepared = CsvSupport.open(reader)) {
      return profilePrepared(prepared);
    } catch (IllegalArgumentException | IllegalStateException ex) {
      return new FileProfile(FileKind.UNKNOWN, 0L, List.of(), List.of(), ex.getMessage());
    }
  }

  private FileProfile profilePrepared(PreparedCsv prepared) throws IOException {
    try (CSVParser parser = prepared.format().parse(prepared.reader())) {
      List<String> rawHeaders = parser.getHeaderNames();
      if (rawHeaders == null || rawHeaders.isEmpty()) {
        return new FileProfile(
            FileKind.UNKNOWN,
            0L,
            List.of(),
            List.of(),
            "Unknown CSV file format with 0 rows; missing header row.");
      }

      Optional<String> headerError = CsvSupport.validateHeaders(rawHeaders);
      if (headerError.isPresent()) {
        return new FileProfile(
            FileKind.UNKNOWN, 0L, List.copyOf(rawHeaders), List.of(), headerError.get());
      }

      List<String> normalized = new ArrayList<>(rawHeaders.size());
      Set<String> canonicals = new HashSet<>();
      for (String header : rawHeaders) {
        normalized.add(ColumnMapper.normalizeHeader(header));
        String canonical = columnMapper.canonicalFieldForHeader(header);
        if (canonical != null) {
          canonicals.add(canonical);
        }
      }

      long rows = 0L;
      Iterator<CSVRecord> it = parser.iterator();
      while (it.hasNext()) {
        if (!CsvSupport.isEffectivelyBlankRecord(it.next())) {
          rows++;
        }
      }

      FileKind kind = classify(canonicals);
      String msg = formatSummaryMessage(kind, rows);
      return new FileProfile(kind, rows, List.copyOf(rawHeaders), List.copyOf(normalized), msg);
    } catch (UncheckedIOException | IllegalArgumentException | IllegalStateException ex) {
      return new FileProfile(
          FileKind.UNKNOWN,
          0L,
          List.of(),
          List.of(),
          "Unknown CSV file format with 0 rows; malformed CSV syntax.");
    }
  }

  private static FileKind classify(Set<String> canonicals) {
    boolean hasIsin = canonicals.contains("isin");
    if (!hasIsin) {
      return FileKind.UNKNOWN;
    }

    boolean hasTermDates =
        canonicals.contains("issue_date") || canonicals.contains("maturity_date");
    boolean hasTermMechanics =
        canonicals.contains("coupon_rate")
            || canonicals.contains("coupon_type")
            || canonicals.contains("day_count")
            || canonicals.contains("face_value");
    if (hasTermDates && hasTermMechanics) {
      return FileKind.BOND_MASTER;
    }

    boolean hasTradeIndicators =
        canonicals.contains(ColumnMapper.CANONICAL_VALUATION_DATE)
            || canonicals.contains(ColumnMapper.CANONICAL_LAST_TRADE_YIELD)
            || canonicals.contains(ColumnMapper.CANONICAL_LAST_TRADE_PRICE)
            || canonicals.contains(ColumnMapper.CANONICAL_TRADE_COUNT)
            || canonicals.contains(ColumnMapper.CANONICAL_TRADED_VALUE)
            || canonicals.contains(ColumnMapper.CANONICAL_SECURITY_DESCRIPTION)
            || (canonicals.contains("quote_value")
                && canonicals.contains(ColumnMapper.CANONICAL_CLEAN_PRICE));
    if (hasTradeIndicators) {
      return FileKind.TRADE_REPORT;
    }

    boolean hasQuoteIndicators =
        canonicals.contains("quote_value")
            || canonicals.contains("quote_type")
            || canonicals.contains(ColumnMapper.CANONICAL_CLEAN_PRICE);
    if (hasQuoteIndicators) {
      return FileKind.MARKET_QUOTES;
    }

    return FileKind.UNKNOWN;
  }

  private static String formatSummaryMessage(FileKind kind, long rows) {
    return switch (kind) {
      case BOND_MASTER -> "Bond master with " + rows + " rows.";
      case TRADE_REPORT ->
          "Trade report with " + rows + " rows; no term sheets. Upload a bond master to price.";
      case MARKET_QUOTES ->
          "Market quotes file with "
              + rows
              + " rows; no term sheets. Upload a bond master to join and price.";
      case UNKNOWN ->
          "Unknown CSV file format with "
              + rows
              + " rows; no recognized bond master or trade/quote headers.";
    };
  }
}
