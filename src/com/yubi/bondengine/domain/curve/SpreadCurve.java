package com.yubi.bondengine.domain.curve;

import com.yubi.bondengine.domain.model.ErrorCode;

/**
 * Immutable decimal credit-spread curve over strictly increasing tenors, using flat extrapolation
 * before the first pillar and beyond the last pillar.
 */
public final class SpreadCurve {

  private final String spreadCurveId;
  private final double[] tenors;
  private final double[] decimalSpreads;
  private final Interpolator interpolator;

  private SpreadCurve(
      String spreadCurveId, double[] tenors, double[] decimalSpreads, Interpolator interpolator) {
    this.spreadCurveId = spreadCurveId;
    this.tenors = tenors;
    this.decimalSpreads = decimalSpreads;
    this.interpolator = interpolator;
  }

  /** Sealed factory outcome ensuring bad spread curves return {@link ErrorCode#INVALID_CURVE}. */
  public sealed interface Result permits Result.Ok, Result.Err {
    record Ok(SpreadCurve curve) implements Result {}

    record Err(ErrorCode errorCode, String detail) implements Result {}
  }

  /** Validates and constructs a {@link SpreadCurve} storing spreads in decimal (0.01 = 100 bps). */
  public static Result of(
      String spreadCurveId, double[] tenors, double[] decimalSpreads, Interpolator interpolator) {
    if (spreadCurveId == null || spreadCurveId.isBlank()) {
      return err("spreadCurveId must not be blank");
    }
    if (tenors == null
        || decimalSpreads == null
        || tenors.length == 0
        || tenors.length != decimalSpreads.length
        || interpolator == null) {
      return err("spread curve requires matching non-empty tenors, spreads, and interpolator");
    }
    double[] copyTenors = new double[tenors.length];
    double[] copySpreads = new double[decimalSpreads.length];
    for (int i = 0; i < tenors.length; i++) {
      double t = tenors[i];
      double s = decimalSpreads[i];
      if (!Double.isFinite(t) || t < 0.0) {
        return err("negative or non-finite tenor at index " + i + ": " + t);
      }
      if (i > 0 && t <= tenors[i - 1]) {
        return err("unsorted or duplicate tenor at index " + i + ": " + t);
      }
      if (!Double.isFinite(s)) {
        return err("non-finite spread at index " + i + ": " + s);
      }
      copyTenors[i] = t;
      copySpreads[i] = s;
    }
    return new Result.Ok(new SpreadCurve(spreadCurveId, copyTenors, copySpreads, interpolator));
  }

  public String spreadCurveId() {
    return spreadCurveId;
  }

  public double[] tenors() {
    return tenors.clone();
  }

  public double[] decimalSpreads() {
    return decimalSpreads.clone();
  }

  /** Returns the interpolated (or flat-extrapolated) decimal spread at {@code tenorYears}. */
  public double spread(double tenorYears) {
    return interpolator.interpolate(tenors, decimalSpreads, tenorYears);
  }

  private static Result.Err err(String detail) {
    return new Result.Err(ErrorCode.INVALID_CURVE, detail);
  }
}
