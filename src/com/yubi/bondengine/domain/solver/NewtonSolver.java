package com.yubi.bondengine.domain.solver;

/**
 * Safeguarded Newton-Raphson solver for {@code dirty(y) - targetDirty = 0} using the exact analytic
 * derivative {@code d(dirty)/dy}.
 */
public final class NewtonSolver {

  private NewtonSolver() {}

  /**
   * Attempts to find a root within {@code tolerance} in at most {@code maxIterations} starting from
   * {@code initialGuess}. Returns {@link Double#NaN} if the derivative vanishes, the iterate leaves
   * {@code [minYield, maxYield]}, or convergence is not reached (triggering Brent fallback).
   */
  public static double solve(
      double[] amounts,
      double[] times,
      int frequency,
      double targetDirty,
      double initialGuess,
      double minYield,
      double maxYield,
      double tolerance,
      int maxIterations) {
    double y = initialGuess;
    for (int iter = 0; iter < maxIterations; iter++) {
      double periodBase = 1.0 + (y / frequency);
      if (periodBase <= 0.0 || !Double.isFinite(y)) {
        return Double.NaN;
      }
      double price = 0.0;
      double weightedTimeSum = 0.0;
      for (int i = 0; i < amounts.length; i++) {
        double t = times[i];
        double df = (y == 0.0) ? 1.0 : StrictMath.pow(periodBase, -frequency * t);
        double pv = amounts[i] * df;
        price += pv;
        weightedTimeSum += t * pv;
      }
      double error = price - targetDirty;
      if (StrictMath.abs(error) <= tolerance) {
        return y;
      }
      // Analytic derivative: dP/dy = -(1 / (1 + y/f)) * sum(t_i * PV_i).
      double derivative = -weightedTimeSum / periodBase;
      if (StrictMath.abs(derivative) < 1e-15) {
        return Double.NaN;
      }
      double nextY = y - (error / derivative);
      if (!Double.isFinite(nextY) || nextY < minYield || nextY > maxYield) {
        return Double.NaN;
      }
      if (StrictMath.abs(nextY - y) <= tolerance && StrictMath.abs(error) <= 1e-9) {
        return nextY;
      }
      y = nextY;
    }
    return Double.NaN;
  }
}
