package com.yubi.bondengine.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yubi.bondengine.domain.dates.HolidayCalendar;
import com.yubi.bondengine.domain.dates.RollConvention;
import com.yubi.bondengine.domain.daycount.DayCountId;
import com.yubi.bondengine.domain.model.Bond;
import com.yubi.bondengine.domain.model.CashFlow;
import com.yubi.bondengine.domain.model.CouponType;
import com.yubi.bondengine.domain.model.ErrorCode;
import com.yubi.bondengine.domain.model.StubType;
import com.yubi.bondengine.domain.schedule.ScheduleGenerator;
import com.yubi.bondengine.domain.schedule.ScheduleResult;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Unit tests for {@link ScheduleGenerator} with hand-calculated cash-flow values. */
class ScheduleGeneratorTest {

  private static final double EPS = 1e-12;
  private final ScheduleGenerator generator = new ScheduleGenerator();
  private final HolidayCalendar emptyCal = HolidayCalendar.empty("NONE");

  @Test
  void regularSemiAnnualBondProducesIdenticalCouponsAndFinalPrincipal() {
    Bond bond =
        baseBond(LocalDate.of(2023, 1, 15), LocalDate.of(2025, 1, 15))
            .couponRate(0.08)
            .frequency(2)
            .dayCount(DayCountId.ACT_365_FIXED)
            .build();

    ScheduleResult result = generator.generate(bond, LocalDate.of(2023, 6, 1), emptyCal);
    List<CashFlow> flows = assertInstanceOf(ScheduleResult.Ok.class, result).cashFlows();

    assertEquals(4, flows.size());
    // Regular coupon = 100 * 0.08 / 2 = 4.0 on every period even across leap Feb 2024.
    assertEquals(4.0, flows.get(0).amount(), EPS);
    assertEquals(4.0, flows.get(1).amount(), EPS);
    assertEquals(4.0, flows.get(2).amount(), EPS);
    assertEquals(104.0, flows.get(3).amount(), EPS);
    for (CashFlow cf : flows) {
      assertFalse(cf.isStub());
    }
  }

  @Test
  void shortFrontStubAndNoneIrregularFirstPeriodMatchHandCalculatedProration() {
    Bond shortFront =
        baseBond(LocalDate.of(2024, 5, 1), LocalDate.of(2025, 7, 15))
            .couponRate(0.08)
            .frequency(2)
            .dayCount(DayCountId.ACT_365_FIXED)
            .stubType(StubType.SHORT_FRONT)
            .build();
    Bond noneStub =
        baseBond(LocalDate.of(2024, 5, 1), LocalDate.of(2025, 7, 15))
            .couponRate(0.08)
            .frequency(2)
            .dayCount(DayCountId.ACT_365_FIXED)
            .stubType(StubType.NONE)
            .build();

    LocalDate settle = LocalDate.of(2024, 5, 2);
    List<CashFlow> flows =
        assertInstanceOf(ScheduleResult.Ok.class, generator.generate(shortFront, settle, emptyCal))
            .cashFlows();
    List<CashFlow> noneFlows =
        assertInstanceOf(ScheduleResult.Ok.class, generator.generate(noneStub, settle, emptyCal))
            .cashFlows();

    assertEquals(flows, noneFlows);
    assertEquals(3, flows.size());

    // Stub 2024-05-01 to 2024-07-15: May(31-1=30) + Jun(30) + Jul(15) = 75 days.
    // Coupon = 100 * 0.08 * (75 / 365) = 600 / 365 = 1.643835616438356...
    assertTrue(flows.get(0).isStub());
    assertEquals(LocalDate.of(2024, 7, 15), flows.get(0).unadjustedEnd());
    assertEquals(600.0 / 365.0, flows.get(0).amount(), EPS);
    assertEquals(4.0, flows.get(1).amount(), EPS);
    assertEquals(104.0, flows.get(2).amount(), EPS);
  }

  @Test
  void longFrontStubMergesPartialFirstPeriodWithFirstFullPeriod() {
    Bond bond =
        baseBond(LocalDate.of(2024, 5, 1), LocalDate.of(2025, 7, 15))
            .couponRate(0.08)
            .frequency(2)
            .dayCount(DayCountId.ACT_365_FIXED)
            .stubType(StubType.LONG_FRONT)
            .build();

    List<CashFlow> flows =
        assertInstanceOf(
                ScheduleResult.Ok.class,
                generator.generate(bond, LocalDate.of(2024, 5, 2), emptyCal))
            .cashFlows();

    assertEquals(2, flows.size());
    // Merged first period 2024-05-01 to 2025-01-15:
    // May(30)+Jun(30)+Jul(31)+Aug(31)+Sep(30)+Oct(31)+Nov(30)+Dec(31)+Jan(15) = 259 days.
    // Coupon = 100 * 0.08 * (259 / 365) = 2072 / 365 = 5.676712328767123...
    assertTrue(flows.get(0).isStub());
    assertEquals(LocalDate.of(2024, 5, 1), flows.get(0).unadjustedStart());
    assertEquals(LocalDate.of(2025, 1, 15), flows.get(0).unadjustedEnd());
    assertEquals(2072.0 / 365.0, flows.get(0).amount(), EPS);
    assertFalse(flows.get(1).isStub());
    assertEquals(104.0, flows.get(1).amount(), EPS);
  }

  @Test
  void shortBackStubGeneratesForwardAndProratesFinalCoupon() {
    Bond bond =
        baseBond(LocalDate.of(2024, 1, 15), LocalDate.of(2025, 3, 15))
            .couponRate(0.08)
            .frequency(2)
            .dayCount(DayCountId.ACT_365_FIXED)
            .stubType(StubType.SHORT_BACK)
            .build();

    List<CashFlow> flows =
        assertInstanceOf(
                ScheduleResult.Ok.class,
                generator.generate(bond, LocalDate.of(2024, 1, 16), emptyCal))
            .cashFlows();

    assertEquals(3, flows.size());
    assertEquals(4.0, flows.get(0).amount(), EPS);
    assertEquals(4.0, flows.get(1).amount(), EPS);
    // Back stub 2025-01-15 to 2025-03-15: Jan(31-15=16) + Feb(28) + Mar(15) = 59 days.
    // Final cash flow = 100 + 100 * 0.08 * (59 / 365) = 100 + 472 / 365.
    assertTrue(flows.get(2).isStub());
    assertEquals(100.0 + (472.0 / 365.0), flows.get(2).amount(), EPS);
  }

  @Test
  void holidayRollingMovesPaymentDateOnlyNotAmountOrUnadjustedDates() {
    HolidayCalendar mumbai =
        new HolidayCalendar(
            "IN_MUMBAI",
            Set.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY),
            Set.of(LocalDate.of(2026, 8, 17))); // Monday holiday

    // 2026-08-15 is Saturday -> FOLLOWING rolls paymentDate to Tuesday 2026-08-18.
    // Stub 2026-05-01 to 2026-08-15: May(30)+Jun(30)+Jul(31)+Aug(15) = 106 days (NOT 109).
    Bond bond =
        baseBond(LocalDate.of(2026, 5, 1), LocalDate.of(2026, 8, 15))
            .couponRate(0.08)
            .frequency(2)
            .dayCount(DayCountId.ACT_365_FIXED)
            .rollConvention(RollConvention.FOLLOWING)
            .stubType(StubType.SHORT_FRONT)
            .build();

    List<CashFlow> flows =
        assertInstanceOf(
                ScheduleResult.Ok.class, generator.generate(bond, LocalDate.of(2026, 5, 2), mumbai))
            .cashFlows();

    assertEquals(1, flows.size());
    CashFlow cf = flows.get(0);
    assertEquals(LocalDate.of(2026, 8, 15), cf.unadjustedEnd());
    assertEquals(LocalDate.of(2026, 8, 18), cf.paymentDate());
    // Amount uses unadjusted end (106 days), not adjusted paymentDate: 100 + 100*0.08*(106/365).
    assertEquals(100.0 + (848.0 / 365.0), cf.amount(), EPS);
  }

  @Test
  void backwardGenerationFromFeb28AndFeb29MaturitiesPreservesEndOfMonth() {
    Bond feb28Bond =
        baseBond(LocalDate.of(2023, 2, 28), LocalDate.of(2025, 2, 28))
            .couponRate(0.06)
            .frequency(2)
            .build();
    List<CashFlow> feb28Flows =
        assertInstanceOf(
                ScheduleResult.Ok.class,
                generator.generate(feb28Bond, LocalDate.of(2023, 3, 1), emptyCal))
            .cashFlows();

    assertEquals(
        List.of(
            LocalDate.of(2023, 8, 31),
            LocalDate.of(2024, 2, 29),
            LocalDate.of(2024, 8, 31),
            LocalDate.of(2025, 2, 28)),
        feb28Flows.stream().map(CashFlow::unadjustedEnd).toList());
    assertEquals(3.0, feb28Flows.get(0).amount(), EPS);
    assertEquals(103.0, feb28Flows.get(3).amount(), EPS);

    Bond feb29Bond =
        baseBond(LocalDate.of(2022, 2, 28), LocalDate.of(2024, 2, 29))
            .couponRate(0.06)
            .frequency(2)
            .build();
    List<CashFlow> feb29Flows =
        assertInstanceOf(
                ScheduleResult.Ok.class,
                generator.generate(feb29Bond, LocalDate.of(2022, 3, 1), emptyCal))
            .cashFlows();

    assertEquals(
        List.of(
            LocalDate.of(2022, 8, 31),
            LocalDate.of(2023, 2, 28),
            LocalDate.of(2023, 8, 31),
            LocalDate.of(2024, 2, 29)),
        feb29Flows.stream().map(CashFlow::unadjustedEnd).toList());
    assertEquals(3.0, feb29Flows.get(0).amount(), EPS);
    assertEquals(103.0, feb29Flows.get(3).amount(), EPS);
  }

  @Test
  void zeroCouponProducesSinglePrincipalCashFlow() {
    Bond zcb =
        baseBond(LocalDate.of(2024, 1, 15), LocalDate.of(2029, 1, 15))
            .couponType(CouponType.ZERO_COUPON)
            .couponRate(0.0)
            .build();

    List<CashFlow> flows =
        assertInstanceOf(
                ScheduleResult.Ok.class,
                generator.generate(zcb, LocalDate.of(2024, 6, 1), emptyCal))
            .cashFlows();

    assertEquals(1, flows.size());
    assertEquals(100.0, flows.get(0).amount(), EPS);
    assertEquals(LocalDate.of(2029, 1, 15), flows.get(0).paymentDate());
  }

  @Test
  void maturedBondReturnsMaturedErrorAndHundredYearBondGenerates400Flows() {
    Bond bond =
        baseBond(LocalDate.of(2020, 1, 15), LocalDate.of(2025, 1, 15)).couponRate(0.07).build();

    ScheduleResult onMaturity = generator.generate(bond, LocalDate.of(2025, 1, 15), emptyCal);
    assertEquals(
        ErrorCode.MATURED, assertInstanceOf(ScheduleResult.Err.class, onMaturity).errorCode());

    ScheduleResult afterMaturity = generator.generate(bond, LocalDate.of(2025, 1, 16), emptyCal);
    assertEquals(
        ErrorCode.MATURED, assertInstanceOf(ScheduleResult.Err.class, afterMaturity).errorCode());

    Bond century =
        baseBond(LocalDate.of(2025, 1, 15), LocalDate.of(2125, 1, 15))
            .couponRate(0.08)
            .frequency(4)
            .build();
    List<CashFlow> centuryFlows =
        assertInstanceOf(
                ScheduleResult.Ok.class,
                generator.generate(century, LocalDate.of(2025, 1, 16), emptyCal))
            .cashFlows();
    assertEquals(400, centuryFlows.size());
    assertEquals(2.0, centuryFlows.get(0).amount(), EPS);
    assertEquals(102.0, centuryFlows.get(399).amount(), EPS);
  }

  private static Bond.Builder baseBond(LocalDate issue, LocalDate maturity) {
    return Bond.builder()
        .isin("INE001A01036")
        .issueDate(issue)
        .maturityDate(maturity)
        .faceValue(1000.0)
        .couponType(CouponType.FIXED)
        .dayCount(DayCountId.ACT_365_FIXED)
        .rollConvention(RollConvention.UNADJUSTED)
        .calendarId("NONE")
        .stubType(StubType.NONE);
  }
}
