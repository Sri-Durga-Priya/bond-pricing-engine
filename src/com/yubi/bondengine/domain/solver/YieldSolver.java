package com.yubi.bondengine.domain.solver;

import com.yubi.bondengine.domain.model.ErrorCode;

/**
 * Solves for annual yield to maturity {@code y} such that {@code dirty(y) == targetDirty}.
 *
 * <p>Uses {@link NewtonSolver} with the exact analytic derivative first and falls back to {@link
 * BrentSolver} on the fixed bracket {@code [-0.5, 5.0]} (tolerance {@code 1e-12}, max {@code 100}
 * iterations). Never loops forever; returns a typed {@link Result.Err} on non-convergence.
 */
public final class YieldSolver {

  public static final double BRACKET_MIN = -0.5;
  public static final double BRACKET_MAX = 5.0;
  public static final double TOLERANCE = 1e-12;
  public static final int MAX_ITERATIONS = 100;

  private YieldSolver() {}

  /** Sealed yield-solver result avoiding exceptions on non-convergence. */
  public sealed interface Result permits Result.Ok, Result.Err {
    record Ok(double yield) implements Result {}

    record Err(ErrorCode errorCode, String detail) implements Result {}
  }

  /**
   * Solves {@code dirty(y) = targetDirty} for primitive cash-flow arrays {@code amounts} and {@code
   * times}.
   */
  public static Result solve(
      double[] amounts, double[] times, int frequency, double targetDirty, double initialGuess) {
    if (!Double.isFinite(targetDirty) || targetDirty <= 0.0 || amounts.length == 0) {
      return new Result.Err(ErrorCode.NO_CONVERGENCE, "invalid target dirty price: " + targetDirty);
    }

    double clampedGuess = StrictMath.max(BRACKET_MIN + 1e-6, StrictMath.min(2.0, initialGuess));
    double newtonYield =
        NewtonSolver.solve(
            amounts,
            times,
            frequency,
            targetDirty,
            clampedGuess,
            BRACKET_MIN,
            BRACKET_MAX,
            TOLERANCE,
            MAX_ITERATIONS);
    if (Double.isFinite(newtonYield)) {
      return new Result.Ok(newtonYield);
    }

    // Fall back to bracketed Brent when Newton stalls or leaves the safe domain.
    double brentYield =
        BrentSolver.solve(
            y -> evaluateDirty(amounts, times, frequency, y) - targetDirty,
            BRACKET_MIN,
            BRACKET_MAX,
            TOLERANCE,
            MAX_ITERATIONS);
    if (Double.isFinite(brentYield)) {
      return new Result.Ok(brentYield);
    }
    return new Result.Err(
        ErrorCode.NO_CONVERGENCE,
        "yield did not converge in [" + BRACKET_MIN + ", " + BRACKET_MAX + "]");
  }

  private static double evaluateDirty(
      double[] amounts, double[] times, int frequency, double yield) {
    double periodBase = 1.0 + (yield / frequency);
    if (periodBase <= 0.0) {
      return Double.NaN;
    }
    double dirty = 0.0;
    for (int i = 0; i < amounts.length; i++) {
      double df = (yield == 0.0) ? 1.0 : StrictMath.pow(periodBase, -frequency * times[i]);
      dirty += amounts[i] * df;
    }
    return dirty;
  }
}
