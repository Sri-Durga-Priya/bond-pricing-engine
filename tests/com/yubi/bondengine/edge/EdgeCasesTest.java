package com.yubi.bondengine.edge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yubi.bondengine.domain.dates.HolidayCalendar;
import com.yubi.bondengine.domain.dates.RollConvention;
import com.yubi.bondengine.domain.daycount.DayCountId;
import com.yubi.bondengine.domain.model.Bond;
import com.yubi.bondengine.domain.model.CouponType;
import com.yubi.bondengine.domain.model.ErrorCode;
import com.yubi.bondengine.domain.model.PriceResult;
import com.yubi.bondengine.domain.model.StubType;
import com.yubi.bondengine.domain.pricing.Pricer;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/**
 * Edge-condition tests required by Section 7 (leap day, month-end, 0/negative yield, 100Y bond).
 */
class EdgeCasesTest {

  private final Pricer pricer = new Pricer();
  private final HolidayCalendar emptyCal = HolidayCalendar.empty("NONE");

  @Test
  void leapDayIssueMaturityAndSettlementWorkAcrossActActIsda() {
    Bond leapBond =
        Bond.builder()
            .isin("LEAP29")
            .issueDate(LocalDate.of(2024, 2, 29))
            .maturityDate(LocalDate.of(2028, 2, 29))
            .faceValue(1000.0)
            .couponType(CouponType.FIXED)
            .couponRate(0.08)
            .frequency(2)
            .dayCount(DayCountId.ACT_ACT_ISDA)
            .rollConvention(RollConvention.UNADJUSTED)
            .calendarId("NONE")
            .stubType(StubType.NONE)
            .build();

    // Settlement exactly on leap coupon date 2024-02-29 -> accrued == 0.
    PriceResult.Ok onIssue =
        assertInstanceOf(
            PriceResult.Ok.class,
            pricer.priceFromYield(leapBond, LocalDate.of(2024, 2, 29), emptyCal, 0.08));
    assertEquals(0.0, onIssue.accrued(), 1e-12);

    // Settlement on 2024-08-31 (month-end coupon date) -> accrued == 0.
    PriceResult.Ok onAug31 =
        assertInstanceOf(
            PriceResult.Ok.class,
            pricer.priceFromYield(leapBond, LocalDate.of(2024, 8, 31), emptyCal, 0.08));
    assertEquals(0.0, onAug31.accrued(), 1e-12);
  }

  @Test
  void hundredYearBondPricesAndRoundTripsAccurately() {
    Bond century =
        Bond.builder()
            .isin("CENTURY100")
            .issueDate(LocalDate.of(2025, 1, 15))
            .maturityDate(LocalDate.of(2125, 1, 15))
            .faceValue(1000.0)
            .couponType(CouponType.FIXED)
            .couponRate(0.075)
            .frequency(4)
            .dayCount(DayCountId.ACT_365_FIXED)
            .rollConvention(RollConvention.UNADJUSTED)
            .calendarId("NONE")
            .stubType(StubType.NONE)
            .build();

    LocalDate settle = LocalDate.of(2026, 2, 10);
    PriceResult.Ok priced =
        assertInstanceOf(
            PriceResult.Ok.class, pricer.priceFromYield(century, settle, emptyCal, 0.0825));
    PriceResult.Ok solved =
        assertInstanceOf(
            PriceResult.Ok.class,
            pricer.priceFromCleanPrice(century, settle, emptyCal, priced.clean()));
    assertEquals(0.0825, solved.ytm(), 1e-10);
    assertTrue(priced.modifiedDuration() > 10.0);
  }

  @Test
  void maturedZeroAndNegativeYieldEdgeCases() {
    Bond bond =
        Bond.builder()
            .isin("EDGE1")
            .issueDate(LocalDate.of(2024, 1, 31))
            .maturityDate(LocalDate.of(2026, 2, 28))
            .faceValue(1000.0)
            .couponType(CouponType.FIXED)
            .couponRate(0.06)
            .frequency(2)
            .dayCount(DayCountId.THIRTY_360_US)
            .rollConvention(RollConvention.UNADJUSTED)
            .calendarId("NONE")
            .stubType(StubType.SHORT_FRONT)
            .build();

    PriceResult matured = pricer.priceFromYield(bond, LocalDate.of(2026, 2, 28), emptyCal, 0.05);
    assertEquals(ErrorCode.MATURED, assertInstanceOf(PriceResult.Err.class, matured).errorCode());

    PriceResult.Ok zeroY =
        assertInstanceOf(
            PriceResult.Ok.class,
            pricer.priceFromYield(bond, LocalDate.of(2025, 1, 15), emptyCal, 0.0));
    PriceResult.Ok negY =
        assertInstanceOf(
            PriceResult.Ok.class,
            pricer.priceFromYield(bond, LocalDate.of(2025, 1, 15), emptyCal, -0.05));
    assertTrue(negY.dirty() > zeroY.dirty());
  }
}
