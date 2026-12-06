package com.yubi.bondengine.domain.curve;

/**
 * Compounding convention metadata for external zero-rate inputs.
 *
 * <p>Curves convert external rates into internal continuous zero rates on construction while
 * preserving this metadata for auditability and consistency checks.
 */
public enum CompoundingConvention {
  CONTINUOUS,
  ANNUAL,
  SEMI_ANNUAL;

  /** Converts an external rate at {@code tenorYears} into a continuous zero rate. */
  public double toContinuousZero(double rate, double tenorYears) {
    if (tenorYears <= 0.0) {
      return rate;
    }
    return switch (this) {
      case CONTINUOUS -> rate;
      case ANNUAL -> StrictMath.log(1.0 + rate);
      case SEMI_ANNUAL -> 2.0 * StrictMath.log(1.0 + rate / 2.0);
    };
  }

  /** Computes the implied discount factor from an external rate in this convention. */
  public double discountFactorFromExternalRate(double rate, double tenorYears) {
    if (tenorYears == 0.0) {
      return 1.0;
    }
    return switch (this) {
      case CONTINUOUS -> StrictMath.exp(-rate * tenorYears);
      case ANNUAL -> StrictMath.pow(1.0 + rate, -tenorYears);
      case SEMI_ANNUAL -> StrictMath.pow(1.0 + rate / 2.0, -2.0 * tenorYears);
    };
  }
}
