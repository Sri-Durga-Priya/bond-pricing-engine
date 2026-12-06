package com.yubi.bondengine.domain.curve;

/**
 * Piecewise log-linear discount factor interpolator (linear in {@code ln(DF(t)) = -r(t) * t}),
 * yielding strictly positive discount factors and piecewise-constant forward rates.
 *
 * <p>Extrapolation policy: flat continuous zero rate before the first pillar and beyond the last
 * pillar.
 */
public final class LogDiscountInterpolator implements Interpolator {

  @Override
  public double interpolate(double[] tenors, double[] values, double targetTenor) {
    int n = tenors.length;
    if (targetTenor <= tenors[0]) {
      return values[0];
    }
    if (targetTenor >= tenors[n - 1]) {
      return values[n - 1];
    }
    for (int i = 0; i < n - 1; i++) {
      double t0 = tenors[i];
      double t1 = tenors[i + 1];
      if (targetTenor <= t1) {
        if (targetTenor == t0) {
          return values[i];
        }
        if (targetTenor == t1) {
          return values[i + 1];
        }
        if (targetTenor == 0.0) {
          return values[i];
        }
        double lnDf0 = -values[i] * t0;
        double lnDf1 = -values[i + 1] * t1;
        double weight = (targetTenor - t0) / (t1 - t0);
        double lnDf = lnDf0 + weight * (lnDf1 - lnDf0);
        return -lnDf / targetTenor;
      }
    }
    return values[n - 1];
  }
}
