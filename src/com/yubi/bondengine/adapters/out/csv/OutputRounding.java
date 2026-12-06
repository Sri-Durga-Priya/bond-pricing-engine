package com.yubi.bondengine.adapters.out.csv;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Single output-only rounding policy constant for deterministic CSV/JSON serialization.
 *
 * <p>All pricing math runs in IEEE-754 {@code double}; rounding is applied strictly here at output
 * formatting time. Uses an allocation-free integer fast path when safely away from halfway ties and
 * falls back to {@link BigDecimal} near ties or huge magnitudes so output is byte-identical.
 */
public final class OutputRounding {

  public static final RoundingMode ROUNDING_MODE = RoundingMode.HALF_UP;
  public static final int PRICE_SCALE = 6;
  public static final int YIELD_SCALE = 8;
  public static final int RISK_SCALE = 6;

  private static final long POW10_6 = 1_000_000L;
  private static final long POW10_8 = 100_000_000L;

  private OutputRounding() {}

  /** Formats a price or risk metric to 6 decimals using {@link #ROUNDING_MODE}. */
  public static String formatPrice(double value) {
    return format(value, PRICE_SCALE);
  }

  /** Formats a yield value to 8 decimals using {@link #ROUNDING_MODE}. */
  public static String formatYield(double value) {
    return format(value, YIELD_SCALE);
  }

  /** Formats a risk metric (modified duration, convexity, DV01) to 6 decimals. */
  public static String formatRisk(double value) {
    return format(value, RISK_SCALE);
  }

  /** Appends a formatted price/risk value (scale 6) directly to {@code sb}. */
  public static void appendPrice(StringBuilder sb, double value) {
    appendFixed(sb, value, PRICE_SCALE, POW10_6);
  }

  /** Appends a formatted yield value (scale 8) directly to {@code sb}. */
  public static void appendYield(StringBuilder sb, double value) {
    appendFixed(sb, value, YIELD_SCALE, POW10_8);
  }

  /** Returns a human-readable identifier of the active rounding policy for run manifests. */
  public static String policySummary() {
    return ROUNDING_MODE.name() + " (prices=" + PRICE_SCALE + ", yields=" + YIELD_SCALE + ")";
  }

  private static String format(double value, int scale) {
    StringBuilder sb = new StringBuilder(24);
    long pow10 = (scale == YIELD_SCALE) ? POW10_8 : POW10_6;
    appendFixed(sb, value, scale, pow10);
    return sb.toString();
  }

  private static void appendFixed(StringBuilder sb, double value, int scale, long pow10) {
    if (!Double.isFinite(value)) {
      return;
    }
    double abs = StrictMath.abs(value);
    // Fast path when safely away from 0.5 tie boundary and within exact integer range.
    if (abs < 1_000_000.0) {
      double scaled = abs * pow10;
      double floor = StrictMath.floor(scaled);
      double frac = scaled - floor;
      if (StrictMath.abs(frac - 0.5) > 1e-4) {
        long rounded = (long) (scaled + 0.5);
        if (rounded == 0L) {
          appendZero(sb, scale);
          return;
        }
        if (value < 0.0) {
          sb.append('-');
        }
        long intPart = rounded / pow10;
        long fracPart = rounded % pow10;
        sb.append(intPart).append('.');
        appendZeroPadded(sb, fracPart, scale);
        return;
      }
    }
    sb.append(formatExactBigDecimal(value, scale));
  }

  static String formatExactBigDecimal(double value, int scale) {
    BigDecimal bd = BigDecimal.valueOf(value).setScale(scale, ROUNDING_MODE);
    if (bd.compareTo(BigDecimal.ZERO) == 0) {
      bd = BigDecimal.ZERO.setScale(scale, ROUNDING_MODE);
    }
    return bd.toPlainString();
  }

  private static void appendZero(StringBuilder sb, int scale) {
    sb.append("0.");
    for (int i = 0; i < scale; i++) {
      sb.append('0');
    }
  }

  private static void appendZeroPadded(StringBuilder sb, long value, int width) {
    int digits = 1;
    for (long t = value; t >= 10L; t /= 10L) {
      digits++;
    }
    for (int i = digits; i < width; i++) {
      sb.append('0');
    }
    sb.append(value);
  }
}
