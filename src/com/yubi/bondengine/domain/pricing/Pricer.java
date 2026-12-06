package com.yubi.bondengine.domain.pricing;

import com.yubi.bondengine.domain.curve.SpreadCurve;
import com.yubi.bondengine.domain.curve.YieldCurve;
import com.yubi.bondengine.domain.dates.HolidayCalendar;
import com.yubi.bondengine.domain.daycount.DayCount;
import com.yubi.bondengine.domain.daycount.DayCountRegistry;
import com.yubi.bondengine.domain.model.Bond;
import com.yubi.bondengine.domain.model.CashFlow;
import com.yubi.bondengine.domain.model.ErrorCode;
import com.yubi.bondengine.domain.model.PriceResult;
import com.yubi.bondengine.domain.risk.RiskCalculator;
import com.yubi.bondengine.domain.risk.RiskCalculator.RiskMetrics;
import com.yubi.bondengine.domain.schedule.ScheduleGenerator;
import com.yubi.bondengine.domain.schedule.ScheduleProvider;
import com.yubi.bondengine.domain.schedule.ScheduleResult;
import com.yubi.bondengine.domain.solver.YieldSolver;
import java.time.LocalDate;
import java.util.List;

/**
 * Pure deterministic bond pricer supporting both yield-to-price and price-to-yield valuation.
 *
 * <p>Uses {@link StrictMath#pow} for cross-platform bit-reproducibility, adjusted {@code
 * paymentDate} for discounting year fractions {@code t_i}, and unadjusted coupon boundaries for
 * accrued interest. Extracts primitive arrays once per bond to avoid allocations in hot loops.
 */
public final class Pricer {

  private final ScheduleProvider scheduleGenerator;

  public Pricer() {
    this(new ScheduleGenerator());
  }

  public Pricer(ScheduleProvider scheduleGenerator) {
    this.scheduleGenerator = scheduleGenerator;
  }

  /** Prices {@code bond} from annual {@code yield} (never throws). */
  public PriceResult priceFromYield(
      Bond bond, LocalDate settlementDate, HolidayCalendar calendar, double yield) {
    if (!Double.isFinite(yield)) {
      return new PriceResult.Err(ErrorCode.BAD_NUMBER, "yield must be finite");
    }
    ScheduleResult scheduleResult = scheduleGenerator.generate(bond, settlementDate, calendar);
    if (scheduleResult instanceof ScheduleResult.Err err) {
      return new PriceResult.Err(err.errorCode(), err.detail());
    }
    List<CashFlow> schedule = ((ScheduleResult.Ok) scheduleResult).cashFlows();
    return priceSchedule(bond, schedule, settlementDate, yield);
  }

  /** Solves yield to maturity and risk metrics from a clean market price (per 100 face). */
  public PriceResult priceFromCleanPrice(
      Bond bond, LocalDate settlementDate, HolidayCalendar calendar, double cleanPrice) {
    if (!Double.isFinite(cleanPrice)) {
      return new PriceResult.Err(ErrorCode.BAD_NUMBER, "clean price must be finite");
    }
    ScheduleResult scheduleResult = scheduleGenerator.generate(bond, settlementDate, calendar);
    if (scheduleResult instanceof ScheduleResult.Err err) {
      return new PriceResult.Err(err.errorCode(), err.detail());
    }
    List<CashFlow> schedule = ((ScheduleResult.Ok) scheduleResult).cashFlows();
    double accrued = Accrual.compute(bond, schedule, settlementDate);
    return solveFromTargetDirty(bond, schedule, settlementDate, cleanPrice + accrued, accrued);
  }

  /** Solves yield to maturity and risk metrics from a dirty market price (per 100 face). */
  public PriceResult priceFromDirtyPrice(
      Bond bond, LocalDate settlementDate, HolidayCalendar calendar, double dirtyPrice) {
    if (!Double.isFinite(dirtyPrice)) {
      return new PriceResult.Err(ErrorCode.BAD_NUMBER, "dirty price must be finite");
    }
    ScheduleResult scheduleResult = scheduleGenerator.generate(bond, settlementDate, calendar);
    if (scheduleResult instanceof ScheduleResult.Err err) {
      return new PriceResult.Err(err.errorCode(), err.detail());
    }
    List<CashFlow> schedule = ((ScheduleResult.Ok) scheduleResult).cashFlows();
    double accrued = Accrual.compute(bond, schedule, settlementDate);
    return solveFromTargetDirty(bond, schedule, settlementDate, dirtyPrice, accrued);
  }

  /**
   * Prices {@code bond} by discounting each future cash flow with continuous zero rates from {@code
   * discountCurve} plus optional decimal credit spreads from {@code spreadCurve}, then solving
   * implied yield to maturity and risk sensitivities.
   */
  public PriceResult priceFromCurve(
      Bond bond,
      LocalDate settlementDate,
      HolidayCalendar calendar,
      YieldCurve discountCurve,
      SpreadCurve spreadCurve) {
    if (discountCurve == null) {
      return new PriceResult.Err(ErrorCode.INVALID_CURVE, "discountCurve is required");
    }
    ScheduleResult scheduleResult = scheduleGenerator.generate(bond, settlementDate, calendar);
    if (scheduleResult instanceof ScheduleResult.Err err) {
      return new PriceResult.Err(err.errorCode(), err.detail());
    }
    List<CashFlow> schedule = ((ScheduleResult.Ok) scheduleResult).cashFlows();
    DayCount dayCount = DayCountRegistry.forId(bond.dayCount());
    FutureFlows future = extractFutureFlows(schedule, settlementDate, dayCount);
    if (future.amounts.length == 0) {
      return new PriceResult.Err(ErrorCode.MATURED, "no cash flows after settle");
    }

    double dirty = 0.0;
    for (int i = 0; i < future.amounts.length; i++) {
      double t = future.times[i];
      double rate = discountCurve.zeroRate(t);
      if (spreadCurve != null) {
        rate += spreadCurve.spread(t);
      }
      dirty += future.amounts[i] * StrictMath.exp(-rate * t);
    }
    double accrued = Accrual.compute(bond, schedule, settlementDate);
    return solveFromTargetDirty(bond, schedule, settlementDate, dirty, accrued);
  }

  /** Prices an already-generated {@code schedule} at {@code settlementDate} for {@code yield}. */
  public PriceResult priceSchedule(
      Bond bond, List<CashFlow> schedule, LocalDate settlementDate, double yield) {
    if (!Double.isFinite(yield)) {
      return new PriceResult.Err(ErrorCode.BAD_NUMBER, "yield must be finite");
    }
    int f = bond.frequency();
    double periodBase = 1.0 + (yield / f);
    if (periodBase <= 0.0) {
      return new PriceResult.Err(ErrorCode.BAD_NUMBER, "1 + y/f must be positive; yield=" + yield);
    }

    DayCount dayCount = DayCountRegistry.forId(bond.dayCount());
    FutureFlows future = extractFutureFlows(schedule, settlementDate, dayCount);
    if (future.amounts.length == 0) {
      return new PriceResult.Err(ErrorCode.MATURED, "no cash flows after settle");
    }

    double dirty = 0.0;
    double weightedTimeSum = 0.0;
    double secondDerivSum = 0.0;
    double invFreq = 1.0 / f;
    for (int i = 0; i < future.amounts.length; i++) {
      double t = future.times[i];
      // Explicit zero-yield branch avoids pow() and guarantees exact DF = 1.0.
      double df = (yield == 0.0) ? 1.0 : StrictMath.pow(periodBase, -f * t);
      double pv = future.amounts[i] * df;
      dirty += pv;
      weightedTimeSum += t * pv;
      secondDerivSum += t * (t + invFreq) * pv;
    }

    double accrued = Accrual.compute(bond, schedule, settlementDate);
    double clean = dirty - accrued;
    RiskMetrics risk =
        RiskCalculator.fromAccumulators(dirty, weightedTimeSum, secondDerivSum, periodBase);
    return new PriceResult.Ok(
        clean, dirty, accrued, yield, risk.modifiedDuration(), risk.convexity(), risk.dv01());
  }

  private PriceResult solveFromTargetDirty(
      Bond bond,
      List<CashFlow> schedule,
      LocalDate settlementDate,
      double targetDirty,
      double accrued) {
    DayCount dayCount = DayCountRegistry.forId(bond.dayCount());
    FutureFlows future = extractFutureFlows(schedule, settlementDate, dayCount);
    if (future.amounts.length == 0) {
      return new PriceResult.Err(ErrorCode.MATURED, "no cash flows after settle");
    }
    double initialGuess = bond.couponRate() > 0.0 ? bond.couponRate() : 0.08;
    YieldSolver.Result solved =
        YieldSolver.solve(
            future.amounts, future.times, bond.frequency(), targetDirty, initialGuess);
    if (solved instanceof YieldSolver.Result.Err err) {
      return new PriceResult.Err(err.errorCode(), err.detail());
    }
    double ytm = ((YieldSolver.Result.Ok) solved).yield();
    double clean = targetDirty - accrued;
    RiskMetrics risk =
        RiskCalculator.compute(future.amounts, future.times, bond.frequency(), ytm, targetDirty);
    return new PriceResult.Ok(
        clean, targetDirty, accrued, ytm, risk.modifiedDuration(), risk.convexity(), risk.dv01());
  }

  /** Computes dirty price from pre-extracted primitive cash-flow arrays. */
  public static double dirtyPrice(
      double[] amounts, double[] times, int frequency, double yield, double periodBase) {
    double dirty = 0.0;
    for (int i = 0; i < amounts.length; i++) {
      // Explicit zero-yield branch avoids pow() and guarantees exact DF = 1.0.
      double df = (yield == 0.0) ? 1.0 : StrictMath.pow(periodBase, -frequency * times[i]);
      dirty += amounts[i] * df;
    }
    return dirty;
  }

  private static FutureFlows extractFutureFlows(
      List<CashFlow> schedule, LocalDate settlementDate, DayCount dayCount) {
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
    return new FutureFlows(amounts, times);
  }

  private record FutureFlows(double[] amounts, double[] times) {}
}
