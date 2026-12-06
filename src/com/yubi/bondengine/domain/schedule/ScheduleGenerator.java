package com.yubi.bondengine.domain.schedule;

import com.yubi.bondengine.domain.dates.DateRoll;
import com.yubi.bondengine.domain.dates.HolidayCalendar;
import com.yubi.bondengine.domain.daycount.DayCount;
import com.yubi.bondengine.domain.daycount.DayCountRegistry;
import com.yubi.bondengine.domain.model.Bond;
import com.yubi.bondengine.domain.model.CashFlow;
import com.yubi.bondengine.domain.model.CouponType;
import com.yubi.bondengine.domain.model.ErrorCode;
import com.yubi.bondengine.domain.model.StubType;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Generates deterministic bond cash-flow schedules per 100 face value.
 *
 * <p>Regular coupon periods are identified strictly by nominal {@code 12 / frequency} month
 * arithmetic (never by comparing day counts), paying {@code 100 * couponRate / frequency}.
 * Irregular stub periods are prorated using unadjusted start/end dates and the bond's day-count
 * convention. Holiday rolling moves only {@code paymentDate}, leaving accrual bounds and coupon
 * amounts unchanged.
 */
public final class ScheduleGenerator implements ScheduleProvider {

  private static final double PAR = 100.0;

  /**
   * Builds the full schedule from {@code bond.issueDate()} to {@code bond.maturityDate()} relative
   * to {@code settlementDate}. Never throws; invalid inputs return {@link ScheduleResult.Err}.
   */
  @Override
  public ScheduleResult generate(Bond bond, LocalDate settlementDate, HolidayCalendar calendar) {
    ScheduleResult validationError = validateInputs(bond, settlementDate, calendar);
    if (validationError != null) {
      return validationError;
    }

    if (bond.couponType() == CouponType.ZERO_COUPON) {
      LocalDate paymentDate = DateRoll.adjust(bond.maturityDate(), bond.rollConvention(), calendar);
      CashFlow redemption =
          new CashFlow(bond.issueDate(), bond.maturityDate(), paymentDate, PAR, false);
      return new ScheduleResult.Ok(List.of(redemption));
    }

    int stepMonths = 12 / bond.frequency();
    List<CashFlow> flows =
        bond.stubType() == StubType.SHORT_BACK
            ? buildForwardShortBack(bond, stepMonths, calendar)
            : buildBackward(bond, stepMonths, calendar);
    return new ScheduleResult.Ok(List.copyOf(flows));
  }

  private static ScheduleResult validateInputs(
      Bond bond, LocalDate settlementDate, HolidayCalendar calendar) {
    if (bond == null || settlementDate == null) {
      return new ScheduleResult.Err(ErrorCode.MISSING_FIELD, "bond and settle required");
    }
    if (calendar == null) {
      return new ScheduleResult.Err(ErrorCode.UNKNOWN_CALENDAR, "calendar is null");
    }
    if (bond.issueDate() == null || bond.maturityDate() == null) {
      return new ScheduleResult.Err(ErrorCode.MISSING_FIELD, "issue and maturity required");
    }
    if (!bond.maturityDate().isAfter(bond.issueDate())) {
      return new ScheduleResult.Err(
          ErrorCode.MATURITY_BEFORE_ISSUE,
          "maturity " + bond.maturityDate() + " <= issue " + bond.issueDate());
    }
    if (!bond.maturityDate().isAfter(settlementDate)) {
      return new ScheduleResult.Err(
          ErrorCode.MATURED, "maturity " + bond.maturityDate() + " <= settle " + settlementDate);
    }
    if (bond.faceValue() <= 0.0) {
      return new ScheduleResult.Err(ErrorCode.NEGATIVE_FACE, "faceValue must be positive");
    }
    if (bond.couponRate() < 0.0) {
      return new ScheduleResult.Err(ErrorCode.NEGATIVE_COUPON, "couponRate < 0");
    }
    if (!isSupportedFrequency(bond.frequency())) {
      return new ScheduleResult.Err(
          ErrorCode.UNKNOWN_FREQUENCY, "unsupported frequency: " + bond.frequency());
    }
    if (bond.couponType() == null
        || bond.dayCount() == null
        || bond.rollConvention() == null
        || bond.stubType() == null) {
      return new ScheduleResult.Err(ErrorCode.MISSING_FIELD, "missing bond convention");
    }
    return null;
  }

  private static boolean isSupportedFrequency(int frequency) {
    return frequency == 1 || frequency == 2 || frequency == 4 || frequency == 12;
  }

  private static List<CashFlow> buildBackward(Bond bond, int stepMonths, HolidayCalendar calendar) {
    LocalDate issue = bond.issueDate();
    LocalDate maturity = bond.maturityDate();

    // Step strictly from maturity anchor (-k * stepMonths) so EOM never drifts down.
    List<LocalDate> endDates = new ArrayList<>();
    endDates.add(maturity);
    int step = 1;
    LocalDate reached = DateRoll.addMonthsWithEom(maturity, -step * stepMonths);
    while (reached.isAfter(issue)) {
      endDates.add(reached);
      step++;
      reached = DateRoll.addMonthsWithEom(maturity, -step * stepMonths);
    }

    boolean exactMatch = reached.equals(issue);
    // StubType.NONE with an irregular first period is treated as SHORT_FRONT per spec.
    if (!exactMatch && bond.stubType() == StubType.LONG_FRONT && endDates.size() >= 2) {
      // Merge partial front interval with the first full period into one long front stub.
      endDates.remove(endDates.size() - 1);
    }
    Collections.reverse(endDates);

    int stubIndex = exactMatch ? -1 : 0;
    return buildCashFlows(bond, endDates, stubIndex, calendar);
  }

  private static List<CashFlow> buildForwardShortBack(
      Bond bond, int stepMonths, HolidayCalendar calendar) {
    LocalDate issue = bond.issueDate();
    LocalDate maturity = bond.maturityDate();

    List<LocalDate> endDates = new ArrayList<>();
    int step = 1;
    LocalDate reached = DateRoll.addMonthsWithEom(issue, step * stepMonths);
    while (reached.isBefore(maturity)) {
      endDates.add(reached);
      step++;
      reached = DateRoll.addMonthsWithEom(issue, step * stepMonths);
    }

    boolean exactMatch = reached.equals(maturity);
    endDates.add(maturity);

    int stubIndex = exactMatch ? -1 : endDates.size() - 1;
    return buildCashFlows(bond, endDates, stubIndex, calendar);
  }

  private static List<CashFlow> buildCashFlows(
      Bond bond, List<LocalDate> endDates, int stubIndex, HolidayCalendar calendar) {
    DayCount dayCount = DayCountRegistry.forId(bond.dayCount());
    double regularCoupon = PAR * bond.couponRate() / bond.frequency();

    List<CashFlow> flows = new ArrayList<>(endDates.size());
    LocalDate periodStart = bond.issueDate();
    for (int i = 0; i < endDates.size(); i++) {
      LocalDate periodEnd = endDates.get(i);
      boolean isStub = (i == stubIndex);
      double coupon =
          isStub
              ? PAR * bond.couponRate() * dayCount.yearFraction(periodStart, periodEnd)
              : regularCoupon;
      double amount = (i == endDates.size() - 1) ? coupon + PAR : coupon;
      LocalDate payDate = DateRoll.adjust(periodEnd, bond.rollConvention(), calendar);
      flows.add(new CashFlow(periodStart, periodEnd, payDate, amount, isStub));
      periodStart = periodEnd;
    }
    return flows;
  }
}
