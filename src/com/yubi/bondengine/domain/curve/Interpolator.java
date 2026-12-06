package com.yubi.bondengine.domain.curve;

/**
 * Strategy interface for curve interpolation along strictly increasing pillar tenors.
 *
 * <p>Strategy pattern: decouples curve interpolation mathematics (linear zero vs. log-discount)
 * from curve storage and pricing. Extrapolation policy: flat before the first pillar and flat
 * beyond the last pillar.
 */
public interface Interpolator {

  /**
   * Interpolates (or flat-extrapolates) a rate/spread value at {@code targetTenor} from sorted
   * {@code tenors} and {@code values}.
   */
  double interpolate(double[] tenors, double[] values, double targetTenor);
}
