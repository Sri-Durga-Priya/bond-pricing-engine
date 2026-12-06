package com.yubi.bondengine.domain.pricing;

import com.yubi.bondengine.domain.daycount.DayCount;
import com.yubi.bondengine.domain.daycount.DayCountRegistry;
import com.yubi.bondengine.domain.model.Bond;
import com.yubi.bondengine.domain.model.CashFlow;
import com.yubi.bondengine.domain.model.CouponType;
import java.time.LocalDate;
import java.util.List;

/**
 * Pure accrued-interest calculator using unadjusted coupon schedule boundaries.
 *
 * <p>Per convention, holiday rolling affects payment dates only; accrued interest is computed from
 * the unadjusted previous coupon date (or {@code issueDate}) to {@code settle}.
 */
public final class Accrual {

  private static final double PAR = 100.0;

  private Accrual() {}

  /**
   * Computes accrued interest per 100 of face value on {@code settle}. Returns {@code 0.0} for
   * zero-coupon bonds, settlement on or before {@code issueDate}, and settlement on any unadjusted
   * coupon date.
   */
  public static double compute(Bond bond, List<CashFlow> schedule, LocalDate settle) {
    if (bond.couponType() == CouponType.ZERO_COUPON) {
      return 0.0;
    }
    if (!settle.isAfter(bond.issueDate())) {
      return 0.0;
    }
    LocalDate lastCouponDate = findLastUnadjustedCouponDate(schedule, settle);
    if (lastCouponDate == null || lastCouponDate.equals(settle)) {
      return 0.0;
    }
    DayCount dayCount = DayCountRegistry.forId(bond.dayCount());
    return PAR * bond.couponRate() * dayCount.yearFraction(lastCouponDate, settle);
  }

  /**
   * Finds the unadjusted period start date containing {@code settle}, or {@code settle} if on a
   * boundary.
   */
  public static LocalDate findLastUnadjustedCouponDate(List<CashFlow> schedule, LocalDate settle) {
    for (int i = 0; i < schedule.size(); i++) {
      CashFlow cf = schedule.get(i);
      if (cf.unadjustedStart().equals(settle) || cf.unadjustedEnd().equals(settle)) {
        return settle;
      }
      if (settle.isAfter(cf.unadjustedStart()) && settle.isBefore(cf.unadjustedEnd())) {
        return cf.unadjustedStart();
      }
    }
    return null;
  }
}
