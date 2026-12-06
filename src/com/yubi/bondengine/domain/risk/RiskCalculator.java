package com.yubi.bondengine.domain.risk;

import com.yubi.bondengine.domain.daycount.DayCount;
import com.yubi.bondengine.domain.daycount.DayCountRegistry;
import com.yubi.bondengine.domain.model.Bond;
import com.yubi.bondengine.domain.model.CashFlow;
import java.time.LocalDate;
import java.util.List;

/**
 * Computes first-order and second-order interest-rate risk metrics for a bond given its cash-flow
 * schedule and yield to maturity.
 *
 * <p>Formulas:
 *
 * <ul>
 *   <li>Macaulay Duration = {@code sum(t_i * PV_i) / dirty}
 *   <li>Modified Duration = {@code Macaulay Duration / (1 + y / f)}
 *   <li>Convexity = {@code P''(y) / dirty = (1 / (1 + y/f)^2) * sum(t_i * (t_i + 1/f) * PV_i) /
 *       dirty}
 *   <li>DV01 = {@code modifiedDuration * dirty * 0.0001}
 * </ul>
 */
public final class RiskCalculator {

  private static final double BASIS_POINT = 0.0001;

  private RiskCalculator() {}

  /** Immutable bundle of computed risk metrics per 100 of face value. */
  public record RiskMetrics(double modifiedDuration, double convexity, double dv01) {}

  /** Computes risk metrics from primitive cash-flow arrays {@code amounts} and {@code times}. */
  public static RiskMetrics compute(
      double[] amounts, double[] times, int frequency, double yield, double dirty) {
    if (dirty <= 0.0 || amounts.length == 0) {
      return new RiskMetrics(0.0, 0.0, 0.0);
    }
    double periodBase = 1.0 + (yield / frequency);
    double weightedTimeSum = 0.0;
    double secondDerivSum = 0.0;
    double invFreq = 1.0 / frequency;

    for (int i = 0; i < amounts.length; i++) {
      double t = times[i];
      double df = (yield == 0.0) ? 1.0 : StrictMath.pow(periodBase, -frequency * t);
      double pv = amounts[i] * df;
      weightedTimeSum += t * pv;
      secondDerivSum += t * (t + invFreq) * pv;
    }

    double macaulayDuration = weightedTimeSum / dirty;
    double modifiedDuration = macaulayDuration / periodBase;
    double convexity = (secondDerivSum / (periodBase * periodBase)) / dirty;
    double dv01 = modifiedDuration * dirty * BASIS_POINT;
    return new RiskMetrics(modifiedDuration, convexity, dv01);
  }

  /**
   * Computes risk metrics from pre-accumulated {@code weightedTimeSum = sum(t_i * PV_i)} and {@code
   * secondDerivSum = sum(t_i * (t_i + 1/f) * PV_i)} in a single pass.
   */
  public static RiskMetrics fromAccumulators(
      double dirty, double weightedTimeSum, double secondDerivSum, double periodBase) {
    if (dirty <= 0.0) {
      return new RiskMetrics(0.0, 0.0, 0.0);
    }
    double modifiedDuration = (weightedTimeSum / dirty) / periodBase;
    double convexity = (secondDerivSum / (periodBase * periodBase)) / dirty;
    double dv01 = modifiedDuration * dirty * BASIS_POINT;
    return new RiskMetrics(modifiedDuration, convexity, dv01);
  }

  /** Convenience overload computing risk metrics directly from a schedule. */
  public static RiskMetrics compute(
      Bond bond, List<CashFlow> schedule, LocalDate settlementDate, double yield, double dirty) {
    DayCount dayCount = DayCountRegistry.forId(bond.dayCount());
    int count = 0;
    for (int i = 0; i < schedule.size(); i++) {
      if (schedule.get(i).paymentDate().isAfter(settlementDate)) {
        count++;
      }
    }
    double[] amounts = new double[count];
    double[] times = new double[count];
    int idx = 0;
    for (int i = 0; i < schedule.size(); i++) {
      CashFlow cf = schedule.get(i);
      if (cf.paymentDate().isAfter(settlementDate)) {
        amounts[idx] = cf.amount();
        times[idx] = dayCount.yearFraction(settlementDate, cf.paymentDate());
        idx++;
      }
    }
    return compute(amounts, times, bond.frequency(), yield, dirty);
  }
}
