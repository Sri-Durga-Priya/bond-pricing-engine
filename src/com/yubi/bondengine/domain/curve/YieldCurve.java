package com.yubi.bondengine.domain.curve;

import com.yubi.bondengine.domain.model.ErrorCode;

/**
 * Immutable continuous-compounded zero yield curve with strict node validation and flat
 * extrapolation beyond the last pillar.
 *
 * <p>Preserves {@link CompoundingConvention} metadata for the source quotes and validates any
 * supplied {@code (zero_rate, discount_factor)} pairs within {@link #CONSISTENCY_TOLERANCE}.
 */
public final class YieldCurve {

  /** Maximum permitted discrepancy between supplied discount factor and rate-implied DF. */
  public static final double CONSISTENCY_TOLERANCE = 1e-6;

  private final String curveId;
  private final double[] tenors;
  private final double[] continuousZeroRates;
  private final Interpolator interpolator;
  private final CompoundingConvention sourceCompounding;

  private YieldCurve(
      String curveId,
      double[] tenors,
      double[] continuousZeroRates,
      Interpolator interpolator,
      CompoundingConvention sourceCompounding) {
    this.curveId = curveId;
    this.tenors = tenors;
    this.continuousZeroRates = continuousZeroRates;
    this.interpolator = interpolator;
    this.sourceCompounding = sourceCompounding;
  }

  /** Sealed factory outcome ensuring bad curve inputs return {@link ErrorCode#INVALID_CURVE}. */
  public sealed interface Result permits Result.Ok, Result.Err {
    record Ok(YieldCurve curve) implements Result {}

    record Err(ErrorCode errorCode, String detail) implements Result {}
  }

  /**
   * Validates and constructs a {@link YieldCurve} from node arrays. Either {@code externalRates} or
   * {@code discountFactors} (or both, using {@link Double#NaN} for omitted cells) may be supplied
   * per node; when both are present, consistency is checked against {@link #CONSISTENCY_TOLERANCE}.
   */
  public static Result of(
      String curveId,
      double[] tenors,
      double[] externalRates,
      double[] discountFactors,
      CompoundingConvention sourceCompounding,
      Interpolator interpolator) {
    if (curveId == null || curveId.isBlank()) {
      return err("curveId must not be blank");
    }
    if (tenors == null || tenors.length == 0 || interpolator == null || sourceCompounding == null) {
      return err("curve requires non-empty tenors, compounding, and interpolator");
    }
    int n = tenors.length;
    if ((externalRates != null && externalRates.length != n)
        || (discountFactors != null && discountFactors.length != n)) {
      return err("curve arrays must have equal length");
    }

    double[] copyTenors = new double[n];
    double[] zeroRates = new double[n];
    for (int i = 0; i < n; i++) {
      double t = tenors[i];
      if (!Double.isFinite(t) || t < 0.0) {
        return err("negative or non-finite tenor at index " + i + ": " + t);
      }
      if (i > 0 && t <= tenors[i - 1]) {
        return err("unsorted or duplicate tenor at index " + i + ": " + t);
      }
      copyTenors[i] = t;

      double r = externalRates != null ? externalRates[i] : Double.NaN;
      double df = discountFactors != null ? discountFactors[i] : Double.NaN;
      boolean hasRate = Double.isFinite(r);
      boolean hasDf = Double.isFinite(df);
      if (!hasRate && !hasDf) {
        return err("node " + i + " must supply zero_rate or discount_factor");
      }
      if (hasRate && (sourceCompounding != CompoundingConvention.CONTINUOUS)) {
        double base = sourceCompounding == CompoundingConvention.ANNUAL ? 1.0 + r : 1.0 + r / 2.0;
        if (base <= 0.0) {
          return err("invalid compounding base at index " + i + ": rate=" + r);
        }
      }
      if (hasDf && df <= 0.0) {
        return err("discount_factor must be positive at index " + i + ": " + df);
      }
      if (hasRate && hasDf) {
        double expectedDf = sourceCompounding.discountFactorFromExternalRate(r, t);
        if (StrictMath.abs(df - expectedDf) > CONSISTENCY_TOLERANCE) {
          return err(
              "inconsistent zero_rate and discount_factor at t="
                  + t
                  + ": df="
                  + df
                  + " expected="
                  + expectedDf);
        }
      } else if (hasDf && t == 0.0 && StrictMath.abs(df - 1.0) > CONSISTENCY_TOLERANCE) {
        return err("discount_factor at tenor 0 must be 1.0, got " + df);
      }

      if (hasRate) {
        zeroRates[i] = sourceCompounding.toContinuousZero(r, t);
      } else {
        zeroRates[i] = (t == 0.0) ? Double.NaN : (-StrictMath.log(df) / t);
      }
    }

    // If t=0 supplied only DF=1.0 without zero_rate, set zero_rate[0] to next pillar (or 0.0).
    if (Double.isNaN(zeroRates[0])) {
      zeroRates[0] = (n > 1) ? zeroRates[1] : 0.0;
    }
    return new Result.Ok(
        new YieldCurve(curveId, copyTenors, zeroRates, interpolator, sourceCompounding));
  }

  public String curveId() {
    return curveId;
  }

  public CompoundingConvention sourceCompounding() {
    return sourceCompounding;
  }

  public double[] tenors() {
    return tenors.clone();
  }

  public double[] continuousZeroRates() {
    return continuousZeroRates.clone();
  }

  /** Returns the interpolated (or flat-extrapolated) continuous zero rate at {@code tenorYears}. */
  public double zeroRate(double tenorYears) {
    return interpolator.interpolate(tenors, continuousZeroRates, tenorYears);
  }

  /** Returns the continuous-compounded discount factor {@code exp(-r(t) * t)}. */
  public double discountFactor(double tenorYears) {
    if (tenorYears <= 0.0) {
      return 1.0;
    }
    double r = zeroRate(tenorYears);
    return StrictMath.exp(-r * tenorYears);
  }

  private static Result.Err err(String detail) {
    return new Result.Err(ErrorCode.INVALID_CURVE, detail);
  }
}
