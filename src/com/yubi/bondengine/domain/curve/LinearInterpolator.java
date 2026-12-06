package com.yubi.bondengine.domain.curve;

/**
 * Piecewise linear interpolator over curve pillars, with flat extrapolation before the first pillar
 * and beyond the last pillar.
 */
public final class LinearInterpolator implements Interpolator {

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
        double weight = (targetTenor - t0) / (t1 - t0);
        return values[i] + weight * (values[i + 1] - values[i]);
      }
    }
    return values[n - 1];
  }
}
