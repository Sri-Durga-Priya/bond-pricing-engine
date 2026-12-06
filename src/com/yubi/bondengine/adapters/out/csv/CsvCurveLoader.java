package com.yubi.bondengine.adapters.out.csv;

import com.yubi.bondengine.domain.curve.CompoundingConvention;
import com.yubi.bondengine.domain.curve.Interpolator;
import com.yubi.bondengine.domain.curve.LinearInterpolator;
import com.yubi.bondengine.domain.curve.LogDiscountInterpolator;
import com.yubi.bondengine.domain.curve.SpreadCurve;
import com.yubi.bondengine.domain.curve.YieldCurve;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;

/**
 * CSV adapter loading {@link YieldCurve} and {@link SpreadCurve} tables, converting basis-point
 * spreads ({@code spread_bps}) into decimals at the input boundary.
 */
public final class CsvCurveLoader {

  private static final double BPS_TO_DECIMAL = 0.0001;
  private static final CSVFormat FORMAT =
      CSVFormat.DEFAULT
          .builder()
          .setHeader()
          .setSkipHeaderRecord(true)
          .setIgnoreEmptyLines(true)
          .setIgnoreSurroundingSpaces(true)
          .setTrim(true)
          .get();

  /** Loads and validates all yield curves grouped by {@code curve_id}. */
  public Map<String, YieldCurve> loadYieldCurves(Path csvPath) throws IOException {
    try (Reader reader = Files.newBufferedReader(csvPath, StandardCharsets.UTF_8)) {
      return parseYieldCurves(reader);
    }
  }

  /** Parses yield curves from an already-open {@link Reader}. */
  public Map<String, YieldCurve> parseYieldCurves(Reader reader) throws IOException {
    Map<String, List<YieldNode>> grouped = new LinkedHashMap<>();
    try (CSVParser parser = FORMAT.parse(reader)) {
      for (CSVRecord rec : parser) {
        String id = rec.get("curve_id");
        double tenor = Double.parseDouble(rec.get("tenor_years"));
        double zeroRate = parseOptionalDouble(rec, "zero_rate");
        double df = parseOptionalDouble(rec, "discount_factor");
        CompoundingConvention comp = parseCompounding(rec);
        Interpolator interp = parseInterpolator(rec);
        grouped
            .computeIfAbsent(id, k -> new ArrayList<>())
            .add(new YieldNode(tenor, zeroRate, df, comp, interp));
      }
    }
    Map<String, YieldCurve> result = new LinkedHashMap<>();
    for (Map.Entry<String, List<YieldNode>> entry : grouped.entrySet()) {
      List<YieldNode> nodes = entry.getValue();
      int n = nodes.size();
      double[] tenors = new double[n];
      double[] rates = new double[n];
      double[] dfs = new double[n];
      for (int i = 0; i < n; i++) {
        tenors[i] = nodes.get(i).tenor;
        rates[i] = nodes.get(i).zeroRate;
        dfs[i] = nodes.get(i).df;
      }
      YieldCurve.Result built =
          YieldCurve.of(
              entry.getKey(),
              tenors,
              rates,
              dfs,
              nodes.get(0).compounding,
              nodes.get(0).interpolator);
      if (built instanceof YieldCurve.Result.Err err) {
        throw new IllegalArgumentException(
            "Invalid curve '" + entry.getKey() + "': " + err.detail());
      }
      result.put(entry.getKey(), ((YieldCurve.Result.Ok) built).curve());
    }
    return result;
  }

  /** Loads and validates all credit spread curves grouped by {@code spread_curve_id}. */
  public Map<String, SpreadCurve> loadSpreadCurves(Path csvPath) throws IOException {
    try (Reader reader = Files.newBufferedReader(csvPath, StandardCharsets.UTF_8)) {
      return parseSpreadCurves(reader);
    }
  }

  /** Parses credit spread curves from an already-open {@link Reader}. */
  public Map<String, SpreadCurve> parseSpreadCurves(Reader reader) throws IOException {
    Map<String, List<SpreadNode>> grouped = new LinkedHashMap<>();
    try (CSVParser parser = FORMAT.parse(reader)) {
      for (CSVRecord rec : parser) {
        String id = rec.get("spread_curve_id");
        double tenor = Double.parseDouble(rec.get("tenor_years"));
        double spread = parseSpreadDecimal(rec);
        Interpolator interp = parseInterpolator(rec);
        grouped
            .computeIfAbsent(id, k -> new ArrayList<>())
            .add(new SpreadNode(tenor, spread, interp));
      }
    }
    Map<String, SpreadCurve> result = new LinkedHashMap<>();
    for (Map.Entry<String, List<SpreadNode>> entry : grouped.entrySet()) {
      List<SpreadNode> nodes = entry.getValue();
      int n = nodes.size();
      double[] tenors = new double[n];
      double[] spreads = new double[n];
      for (int i = 0; i < n; i++) {
        tenors[i] = nodes.get(i).tenor;
        spreads[i] = nodes.get(i).spread;
      }
      SpreadCurve.Result built =
          SpreadCurve.of(entry.getKey(), tenors, spreads, nodes.get(0).interpolator);
      if (built instanceof SpreadCurve.Result.Err err) {
        throw new IllegalArgumentException(
            "Invalid spread curve '" + entry.getKey() + "': " + err.detail());
      }
      result.put(entry.getKey(), ((SpreadCurve.Result.Ok) built).curve());
    }
    return result;
  }

  private static double parseSpreadDecimal(CSVRecord rec) {
    if (rec.isMapped("spread") && !rec.get("spread").isBlank()) {
      return Double.parseDouble(rec.get("spread"));
    }
    if (rec.isMapped("spread_bps") && !rec.get("spread_bps").isBlank()) {
      // Convert basis points to decimal strictly at the CSV input boundary.
      return Double.parseDouble(rec.get("spread_bps")) * BPS_TO_DECIMAL;
    }
    throw new IllegalArgumentException("Spread row missing 'spread' or 'spread_bps'");
  }

  private static double parseOptionalDouble(CSVRecord rec, String col) {
    if (!rec.isMapped(col)) {
      return Double.NaN;
    }
    String raw = rec.get(col);
    return (raw == null || raw.isBlank()) ? Double.NaN : Double.parseDouble(raw);
  }

  private static CompoundingConvention parseCompounding(CSVRecord rec) {
    if (!rec.isMapped("compounding") || rec.get("compounding").isBlank()) {
      return CompoundingConvention.CONTINUOUS;
    }
    return CompoundingConvention.valueOf(rec.get("compounding").toUpperCase(Locale.ROOT));
  }

  private static Interpolator parseInterpolator(CSVRecord rec) {
    if (!rec.isMapped("interpolator") || rec.get("interpolator").isBlank()) {
      return new LinearInterpolator();
    }
    String kind = rec.get("interpolator").toUpperCase(Locale.ROOT);
    return switch (kind) {
      case "LINEAR" -> new LinearInterpolator();
      case "LOG_DISCOUNT" -> new LogDiscountInterpolator();
      default -> throw new IllegalArgumentException("Unknown interpolator: " + kind);
    };
  }

  private record YieldNode(
      double tenor,
      double zeroRate,
      double df,
      CompoundingConvention compounding,
      Interpolator interpolator) {}

  private record SpreadNode(double tenor, double spread, Interpolator interpolator) {}
}
