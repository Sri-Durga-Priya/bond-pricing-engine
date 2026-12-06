package com.yubi.bondengine.domain.validation;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoField;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parses bond numbers, percent suffixes, missing placeholders, and non-ambiguous dates. */
public final class ValueParser {

  private static final BigDecimal ONE_HUNDRED = BigDecimal.valueOf(100);

  private static final DateTimeFormatter DD_MMM_YYYY =
      new DateTimeFormatterBuilder()
          .parseCaseInsensitive()
          .appendPattern("d-MMM-uuuu")
          .toFormatter(Locale.ENGLISH)
          .withResolverStyle(ResolverStyle.STRICT);

  private static final DateTimeFormatter DD_MMM_YY =
      new DateTimeFormatterBuilder()
          .parseCaseInsensitive()
          .appendPattern("d-MMM-")
          .appendValueReduced(ChronoField.YEAR, 2, 2, 2000)
          .toFormatter(Locale.ENGLISH)
          .withResolverStyle(ResolverStyle.STRICT);

  private static final Pattern NUMERIC_DATE =
      Pattern.compile("^(\\d{1,2})([/-])(\\d{1,2})\\2(\\d{4})$");

  private static final Pattern VALID_NUMBER_GROUPING =
      Pattern.compile(
          "^[+-]?(?:\\d+(?:\\.\\d+)?|(?:\\d{1,3}(?:,\\d{3})+|\\d{1,2}(?:,\\d{2})*,\\d{3})(?:\\.\\d+)?)(?:[eE][+-]?\\d+)?$");

  private ValueParser() {}

  /** Parsed numeric token preserving whether an explicit {@code %} suffix appeared in the cell. */
  public record ParsedNumber(double value, BigDecimal decimalValue, boolean hasPercentSuffix) {}

  /**
   * Returns {@code true} when {@code raw} is {@code null}, whitespace, {@code "-"}, {@code "NA"},
   * or {@code "N/A"} (case-insensitive).
   */
  public static boolean isMissingToken(String raw) {
    if (raw == null) {
      return true;
    }
    String t = raw.trim();
    return t.isEmpty() || "-".equals(t) || "NA".equalsIgnoreCase(t) || "N/A".equalsIgnoreCase(t);
  }

  /**
   * Parses plain, comma-grouped (Western or Indian {@code 1,00,000}), and optional trailing {@code
   * %} numeric strings, returning {@code null} on malformed inputs.
   */
  public static ParsedNumber parseNumber(String raw, boolean allowPercentSuffix) {
    if (isMissingToken(raw)) {
      return null;
    }
    String s = raw.trim();
    boolean hasPercent = false;
    if (s.endsWith("%")) {
      if (!allowPercentSuffix) {
        return null;
      }
      hasPercent = true;
      s = s.substring(0, s.length() - 1).trim();
      if (s.isEmpty() || s.indexOf('%') >= 0) {
        return null;
      }
    } else if (s.indexOf('%') >= 0) {
      return null;
    }

    if (!VALID_NUMBER_GROUPING.matcher(s).matches()) {
      return null;
    }
    String clean = s.indexOf(',') >= 0 ? s.replace(",", "") : s;
    try {
      BigDecimal bd = new BigDecimal(clean);
      BigDecimal scaled = hasPercent ? bd.divide(ONE_HUNDRED) : bd;
      double d = scaled.doubleValue();
      if (!Double.isFinite(d)) {
        return null;
      }
      return new ParsedNumber(d, scaled, hasPercent);
    } catch (NumberFormatException | ArithmeticException ex) {
      return null;
    }
  }

  /**
   * Parses {@code yyyy-MM-dd}, {@code dd-MMM-yyyy} (optionally {@code dd-MMM-yy}), {@code
   * dd/MM/yyyy}, and {@code dd-MM-yyyy}. Rejects ambiguous {@code dd/MM} vs {@code MM/dd} dates
   * explicitly rather than guessing.
   */
  public static LocalDate parseDate(String raw, boolean allowTwoDigitMMMYear) {
    if (isMissingToken(raw)) {
      throw new DateTimeParseException("blank date", raw == null ? "" : raw.trim(), 0);
    }
    String trimmed = raw.trim();
    try {
      return LocalDate.parse(trimmed);
    } catch (DateTimeParseException ignored) {
      // Try named-month formats next.
    }
    try {
      return LocalDate.parse(trimmed, DD_MMM_YYYY);
    } catch (DateTimeParseException ignored) {
      // Try 2-digit named-month or numeric dd/MM formats next.
    }
    if (allowTwoDigitMMMYear) {
      try {
        return LocalDate.parse(trimmed, DD_MMM_YY);
      } catch (DateTimeParseException ignored) {
        // Fall through to numeric dd/MM/yyyy or dd-MM-yyyy.
      }
    }

    Matcher m = NUMERIC_DATE.matcher(trimmed);
    if (!m.matches()) {
      throw new DateTimeParseException("Invalid date format: " + snippet(trimmed), trimmed, 0);
    }
    int first = Integer.parseInt(m.group(1));
    int second = Integer.parseInt(m.group(3));
    int year = Integer.parseInt(m.group(4));
    if (first >= 1 && first <= 12 && second >= 1 && second <= 12 && first != second) {
      throw new DateTimeParseException(
          "Ambiguous numeric date '"
              + snippet(trimmed)
              + "' (could be dd/MM or MM/dd); use yyyy-MM-dd or dd-MMM-yyyy",
          trimmed,
          0);
    }
    if (first <= 12 && second > 12) {
      throw new DateTimeParseException(
          "Invalid dd/MM date '"
              + snippet(trimmed)
              + "' (month > 12; MM/dd/yyyy is not accepted silently)",
          trimmed,
          0);
    }
    try {
      return LocalDate.of(year, second, first);
    } catch (DateTimeException ex) {
      throw new DateTimeParseException(
          "Invalid calendar date '" + snippet(trimmed) + "': " + ex.getMessage(), trimmed, 0, ex);
    }
  }

  /** Truncates overly long raw cell snippets in error diagnostics. */
  public static String snippet(String raw) {
    if (raw == null) {
      return "";
    }
    String t = raw.trim();
    return t.length() <= 120 ? t : t.substring(0, 120) + "...";
  }
}
