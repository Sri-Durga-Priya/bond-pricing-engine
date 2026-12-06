package com.yubi.bondengine.reference;

import com.yubi.bondengine.domain.dates.HolidayCalendar;
import com.yubi.bondengine.domain.daycount.DayCountId;
import com.yubi.bondengine.domain.model.Bond;
import com.yubi.bondengine.domain.model.CashFlow;
import com.yubi.bondengine.domain.model.CouponType;
import com.yubi.bondengine.domain.model.PriceResult;
import com.yubi.bondengine.domain.pricing.Accrual;
import com.yubi.bondengine.domain.schedule.ScheduleGenerator;
import com.yubi.bondengine.domain.schedule.ScheduleResult;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * Slow, high-precision {@link BigDecimal} reference pricer used exclusively in parity tests to
 * validate IEEE-754 {@code double} pricing math independently.
 *
 * <p>Uses 34-digit {@link MathContext#DECIMAL128} arithmetic and pure BigDecimal Taylor series for
 * {@code ln} and {@code exp} (never calling {@link StrictMath#pow}).
 */
public final class DecimalOracle {

  private static final MathContext MC = new MathContext(34, RoundingMode.HALF_EVEN);
  private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
  private static final BigDecimal ZERO = BigDecimal.ZERO;
  private static final BigDecimal ONE = BigDecimal.ONE;
  private static final BigDecimal TWO = BigDecimal.valueOf(2);

  private DecimalOracle() {}

  /**
   * Prices {@code bond} using {@link BigDecimal} arithmetic for comparison against {@code Pricer}.
   */
  public static PriceResult priceFromYield(
      Bond bond, LocalDate settle, HolidayCalendar calendar, double yield) {
    ScheduleResult schedRes = new ScheduleGenerator().generate(bond, settle, calendar);
    if (schedRes instanceof ScheduleResult.Err err) {
      return new PriceResult.Err(err.errorCode(), err.detail());
    }
    List<CashFlow> schedule = ((ScheduleResult.Ok) schedRes).cashFlows();

    BigDecimal y = BigDecimal.valueOf(yield);
    BigDecimal f = BigDecimal.valueOf(bond.frequency());
    BigDecimal periodBase = ONE.add(y.divide(f, MC), MC);
    if (periodBase.signum() <= 0) {
      return new PriceResult.Err(
          com.yubi.bondengine.domain.model.ErrorCode.BAD_NUMBER, "1+y/f <= 0");
    }
    BigDecimal lnPeriodBase = (yield == 0.0) ? ZERO : ln(periodBase);
    BigDecimal invFreq = ONE.divide(f, MC);

    BigDecimal dirty = ZERO;
    BigDecimal weightedTime = ZERO;
    BigDecimal secondDerivSum = ZERO;

    for (CashFlow cf : schedule) {
      if (!cf.paymentDate().isAfter(settle)) {
        continue;
      }
      BigDecimal amount = cashFlowAmount(bond, cf);
      BigDecimal t = yearFraction(bond.dayCount(), settle, cf.paymentDate());
      BigDecimal df =
          (yield == 0.0) ? ONE : exp(f.negate().multiply(t, MC).multiply(lnPeriodBase, MC));
      BigDecimal pv = amount.multiply(df, MC);
      dirty = dirty.add(pv, MC);
      weightedTime = weightedTime.add(t.multiply(pv, MC), MC);
      secondDerivSum = secondDerivSum.add(t.multiply(t.add(invFreq, MC), MC).multiply(pv, MC), MC);
    }

    BigDecimal accrued = computeAccrued(bond, schedule, settle);
    BigDecimal clean = dirty.subtract(accrued, MC);
    BigDecimal macDur = dirty.signum() == 0 ? ZERO : weightedTime.divide(dirty, MC);
    BigDecimal modDur = macDur.divide(periodBase, MC);
    BigDecimal convexity =
        dirty.signum() == 0
            ? ZERO
            : secondDerivSum.divide(periodBase.multiply(periodBase, MC), MC).divide(dirty, MC);
    BigDecimal dv01 = modDur.multiply(dirty, MC).multiply(new BigDecimal("0.0001"), MC);

    return new PriceResult.Ok(
        clean.doubleValue(),
        dirty.doubleValue(),
        accrued.doubleValue(),
        yield,
        modDur.doubleValue(),
        convexity.doubleValue(),
        dv01.doubleValue());
  }

  private static BigDecimal cashFlowAmount(Bond bond, CashFlow cf) {
    if (bond.couponType() == CouponType.ZERO_COUPON) {
      return HUNDRED;
    }
    BigDecimal couponRate = BigDecimal.valueOf(bond.couponRate());
    BigDecimal coupon;
    if (cf.isStub()) {
      BigDecimal dcf = yearFraction(bond.dayCount(), cf.unadjustedStart(), cf.unadjustedEnd());
      coupon = HUNDRED.multiply(couponRate, MC).multiply(dcf, MC);
    } else {
      coupon = HUNDRED.multiply(couponRate, MC).divide(BigDecimal.valueOf(bond.frequency()), MC);
    }
    boolean isFinal = cf.unadjustedEnd().equals(bond.maturityDate());
    return isFinal ? coupon.add(HUNDRED, MC) : coupon;
  }

  private static BigDecimal computeAccrued(Bond bond, List<CashFlow> schedule, LocalDate settle) {
    if (bond.couponType() == CouponType.ZERO_COUPON || !settle.isAfter(bond.issueDate())) {
      return ZERO;
    }
    LocalDate lastCoupon = Accrual.findLastUnadjustedCouponDate(schedule, settle);
    if (lastCoupon == null || lastCoupon.equals(settle)) {
      return ZERO;
    }
    BigDecimal dcf = yearFraction(bond.dayCount(), lastCoupon, settle);
    return HUNDRED.multiply(BigDecimal.valueOf(bond.couponRate()), MC).multiply(dcf, MC);
  }

  /** Independent BigDecimal day-count year fraction matching Phase 1 specifications. */
  public static BigDecimal yearFraction(DayCountId id, LocalDate start, LocalDate end) {
    if (start.equals(end)) {
      return ZERO;
    }
    if (end.isBefore(start)) {
      return yearFraction(id, end, start).negate();
    }
    return switch (id) {
      case ACT_365_FIXED ->
          BigDecimal.valueOf(ChronoUnit.DAYS.between(start, end))
              .divide(BigDecimal.valueOf(365), MC);
      case ACT_360 ->
          BigDecimal.valueOf(ChronoUnit.DAYS.between(start, end))
              .divide(BigDecimal.valueOf(360), MC);
      case THIRTY_360_US -> thirty360Us(start, end);
      case THIRTY_E_360 -> thirtyE360(start, end);
      case ACT_ACT_ISDA -> actActIsda(start, end);
    };
  }

  private static BigDecimal thirty360Us(LocalDate start, LocalDate end) {
    int d1 = start.getDayOfMonth();
    int m1 = start.getMonthValue();
    int y1 = start.getYear();
    int d2 = end.getDayOfMonth();
    int m2 = end.getMonthValue();
    int y2 = end.getYear();
    boolean startLastFeb = (m1 == 2) && (d1 == start.lengthOfMonth());
    boolean endLastFeb = (m2 == 2) && (d2 == end.lengthOfMonth());
    if (startLastFeb && endLastFeb) d2 = 30;
    if (startLastFeb) d1 = 30;
    if (d2 == 31 && (d1 == 30 || d1 == 31)) d2 = 30;
    if (d1 == 31) d1 = 30;
    long days = (long) (y2 - y1) * 360L + (long) (m2 - m1) * 30L + (d2 - d1);
    return BigDecimal.valueOf(days).divide(BigDecimal.valueOf(360), MC);
  }

  private static BigDecimal thirtyE360(LocalDate start, LocalDate end) {
    int d1 = start.getDayOfMonth() == 31 ? 30 : start.getDayOfMonth();
    int d2 = end.getDayOfMonth() == 31 ? 30 : end.getDayOfMonth();
    long days =
        (long) (end.getYear() - start.getYear()) * 360L
            + (long) (end.getMonthValue() - start.getMonthValue()) * 30L
            + (d2 - d1);
    return BigDecimal.valueOf(days).divide(BigDecimal.valueOf(360), MC);
  }

  private static BigDecimal actActIsda(LocalDate start, LocalDate end) {
    BigDecimal total = ZERO;
    LocalDate cursor = start;
    for (int year = start.getYear(); year <= end.getYear(); year++) {
      LocalDate nextJan1 = LocalDate.of(year + 1, 1, 1);
      LocalDate segEnd = end.isBefore(nextJan1) ? end : nextJan1;
      if (cursor.isBefore(segEnd)) {
        long days = ChronoUnit.DAYS.between(cursor, segEnd);
        BigDecimal denom = BigDecimal.valueOf(cursor.isLeapYear() ? 366 : 365);
        total = total.add(BigDecimal.valueOf(days).divide(denom, MC), MC);
      }
      cursor = nextJan1;
    }
    return total;
  }

  /** High-precision natural logarithm using range reduction into [0.75, 1.5] and atanh series. */
  private static BigDecimal ln(BigDecimal x) {
    BigDecimal half = new BigDecimal("0.5");
    BigDecimal low = new BigDecimal("0.75");
    BigDecimal high = new BigDecimal("1.5");
    int scalePow2 = 0;
    BigDecimal r = x;
    while (r.compareTo(high) > 0) {
      r = r.multiply(half, MC);
      scalePow2++;
    }
    while (r.compareTo(low) < 0) {
      r = r.multiply(TWO, MC);
      scalePow2--;
    }
    BigDecimal lnR = lnNearOne(r);
    if (scalePow2 == 0) {
      return lnR;
    }
    BigDecimal ln2 = lnNearOne(TWO);
    return lnR.add(BigDecimal.valueOf(scalePow2).multiply(ln2, MC), MC);
  }

  private static BigDecimal lnNearOne(BigDecimal x) {
    BigDecimal u = x.subtract(ONE, MC).divide(x.add(ONE, MC), MC);
    BigDecimal u2 = u.multiply(u, MC);
    BigDecimal term = u;
    BigDecimal sum = u;
    BigDecimal eps = new BigDecimal("1e-34");
    for (int k = 1; k < 200; k++) {
      term = term.multiply(u2, MC);
      BigDecimal add = term.divide(BigDecimal.valueOf(2L * k + 1L), MC);
      sum = sum.add(add, MC);
      if (add.abs().compareTo(eps) < 0) {
        break;
      }
    }
    return sum.multiply(TWO, MC);
  }

  /** High-precision exponential via argument halving and Taylor series. */
  private static BigDecimal exp(BigDecimal z) {
    int squarings = 0;
    BigDecimal r = z;
    BigDecimal limit = new BigDecimal("0.25");
    BigDecimal half = new BigDecimal("0.5");
    while (r.abs().compareTo(limit) > 0) {
      r = r.multiply(half, MC);
      squarings++;
    }
    BigDecimal term = ONE;
    BigDecimal sum = ONE;
    BigDecimal eps = new BigDecimal("1e-34");
    for (int k = 1; k < 100; k++) {
      term = term.multiply(r, MC).divide(BigDecimal.valueOf(k), MC);
      sum = sum.add(term, MC);
      if (term.abs().compareTo(eps) < 0) {
        break;
      }
    }
    for (int i = 0; i < squarings; i++) {
      sum = sum.multiply(sum, MC);
    }
    return sum;
  }
}
