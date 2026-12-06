package com.yubi.bondengine.domain.solver;

/**
 * Bracketed Brent root-finder (Van Wijngaarden-Dekker-Brent) used as a guaranteed-bounded fallback
 * when Newton-Raphson fails to converge.
 */
public final class BrentSolver {

  private static final double MACHINE_EPS = 2.220446049250313e-16;

  private BrentSolver() {}

  /** Functional objective {@code f(x)} for scalar root finding. */
  @FunctionalInterface
  public interface Objective {
    double evaluate(double x);
  }

  /**
   * Finds a root of {@code f(x) = 0} inside {@code [lower, upper]} within {@code tolerance} and
   * {@code maxIterations}. Returns {@link Double#NaN} if the root is not bracketed or the limit is
   * reached.
   */
  public static double solve(
      Objective fn, double lower, double upper, double tolerance, int maxIterations) {
    double a = lower;
    double b = upper;
    double fa = fn.evaluate(a);
    double fb = fn.evaluate(b);

    if (!Double.isFinite(fa) || !Double.isFinite(fb)) {
      return Double.NaN;
    }
    if (StrictMath.abs(fa) <= tolerance) {
      return a;
    }
    if (StrictMath.abs(fb) <= tolerance) {
      return b;
    }
    if (fa * fb > 0.0) {
      return Double.NaN;
    }

    double c = a;
    double fc = fa;
    double d = b - a;
    double e = d;

    for (int iter = 0; iter < maxIterations; iter++) {
      if ((fb > 0.0 && fc > 0.0) || (fb < 0.0 && fc < 0.0)) {
        c = a;
        fc = fa;
        d = b - a;
        e = d;
      }
      if (StrictMath.abs(fc) < StrictMath.abs(fb)) {
        a = b;
        b = c;
        c = a;
        fa = fb;
        fb = fc;
        fc = fa;
      }

      double tol1 = 2.0 * MACHINE_EPS * StrictMath.abs(b) + 0.5 * tolerance;
      double xm = 0.5 * (c - b);
      if (StrictMath.abs(xm) <= tol1 || fb == 0.0) {
        return b;
      }

      if (StrictMath.abs(e) >= tol1 && StrictMath.abs(fa) > StrictMath.abs(fb)) {
        double p;
        double q;
        double s = fb / fa;
        if (a == c) {
          p = 2.0 * xm * s;
          q = 1.0 - s;
        } else {
          q = fa / fc;
          double r = fb / fc;
          p = s * (2.0 * xm * q * (q - r) - (b - a) * (r - 1.0));
          q = (q - 1.0) * (r - 1.0) * (s - 1.0);
        }
        if (p > 0.0) {
          q = -q;
        }
        p = StrictMath.abs(p);
        double min1 = 3.0 * xm * q - StrictMath.abs(tol1 * q);
        double min2 = StrictMath.abs(e * q);
        if (2.0 * p < StrictMath.min(min1, min2)) {
          e = d;
          d = p / q;
        } else {
          d = xm;
          e = d;
        }
      } else {
        d = xm;
        e = d;
      }

      a = b;
      fa = fb;
      b += (StrictMath.abs(d) > tol1) ? d : StrictMath.copySign(tol1, xm);
      fb = fn.evaluate(b);
      if (!Double.isFinite(fb)) {
        return Double.NaN;
      }
    }
    return Double.NaN;
  }
}
