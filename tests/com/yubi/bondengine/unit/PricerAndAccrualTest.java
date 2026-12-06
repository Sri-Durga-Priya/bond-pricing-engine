package com.yubi.bondengine.unit;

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
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Hand-calculated unit tests for {@link Pricer} and {@code Accrual}. */
class PricerAndAccrualTest {

  private static final double EPS = 1e-12;
  private final Pricer pricer = new Pricer();
  private final HolidayCalendar emptyCal = HolidayCalendar.empty("NONE");

  @Test
  void textbookSampleThreeYearBondPricesAt949243Per100() {
    // Sample check: face 1000, coupon 8%, semi-annual, 3 years left on coupon date, yield 10%.
    // 6 periods of 4.0 + 100 at maturity; per-period discount base = 1 + 0.10/2 = 1.05.
    // PV = 4 * (1 - 1.05^-6)/0.05 + 100 * 1.05^-6 = 20.302768269069823 + 74.62153966366272
    //    = 94.92430793273255 per 100 face (949.2431 for face=1000).
    Bond bond =
        standardBond(LocalDate.of(2024, 1, 15), LocalDate.of(2027, 1, 15))
            .faceValue(1000.0)
            .couponRate(0.08)
            .frequency(2)
            .dayCount(DayCountId.THIRTY_360_US)
            .build();

    PriceResult result = pricer.priceFromYield(bond, LocalDate.of(2024, 1, 15), emptyCal, 0.10);
    PriceResult.Ok ok = assertInstanceOf(PriceResult.Ok.class, result);

    double expected =
        4.0 * (1.0 - StrictMath.pow(1.05, -6.0)) / 0.05 + 100.0 * StrictMath.pow(1.05, -6.0);
    assertEquals(0.0, ok.accrued(), EPS);
    assertEquals(expected, ok.dirty(), 1e-11);
    assertEquals(expected, ok.clean(), 1e-11);
    assertEquals(94.924308, ok.clean(), 1e-6);
    assertEquals(949.243079, ok.clean() * (bond.faceValue() / 100.0), 1e-6);
  }

  @Test
  void couponEqualsYieldOnCouponDatePricesAtExactPar() {
    Bond bond =
        standardBond(LocalDate.of(2024, 1, 15), LocalDate.of(2026, 1, 15))
            .couponRate(0.08)
            .frequency(2)
            .dayCount(DayCountId.THIRTY_360_US)
            .build();

    PriceResult.Ok ok =
        assertInstanceOf(
            PriceResult.Ok.class,
            pricer.priceFromYield(bond, LocalDate.of(2024, 1, 15), emptyCal, 0.08));
    assertEquals(0.0, ok.accrued(), EPS);
    assertEquals(100.0, ok.dirty(), 1e-11);
    assertEquals(100.0, ok.clean(), 1e-11);
  }

  @Test
  void zeroYieldUsesExplicitDfOneBranch() {
    // 3-year semi-annual 8% bond at 0% yield: DF = 1.0 -> 6*4.0 + 100.0 = 124.0.
    Bond bond =
        standardBond(LocalDate.of(2024, 1, 15), LocalDate.of(2027, 1, 15))
            .couponRate(0.08)
            .frequency(2)
            .dayCount(DayCountId.ACT_365_FIXED)
            .build();

    PriceResult.Ok ok =
        assertInstanceOf(
            PriceResult.Ok.class,
            pricer.priceFromYield(bond, LocalDate.of(2024, 1, 15), emptyCal, 0.0));
    assertEquals(124.0, ok.dirty(), EPS);
    assertEquals(124.0, ok.clean(), EPS);
    assertEquals(0.0, ok.accrued(), EPS);
  }

  @Test
  void negativeYieldPricesAbovePar() {
    // 1-year semi-annual 4% bond, 30/360 US, y = -2% -> period base = 0.99.
    // CF1 = 2.0 at t=0.5 -> 2.0 / 0.99; CF2 = 102.0 at t=1.0 -> 102.0 / 0.99^2.
    // Sum = 103.98 / 0.9801 = 106.09121518212428.
    Bond bond =
        standardBond(LocalDate.of(2024, 1, 15), LocalDate.of(2025, 1, 15))
            .couponRate(0.04)
            .frequency(2)
            .dayCount(DayCountId.THIRTY_360_US)
            .build();

    PriceResult.Ok ok =
        assertInstanceOf(
            PriceResult.Ok.class,
            pricer.priceFromYield(bond, LocalDate.of(2024, 1, 15), emptyCal, -0.02));
    double expected = 103.98 / 0.9801;
    assertEquals(expected, ok.dirty(), 1e-11);
    assertEquals(expected, ok.clean(), 1e-11);
    assertTrue(ok.clean() > 100.0);
  }

  @Test
  void midPeriodSettlementComputesAccruedAndDirtyCleanSplit() {
    // issue=2024-01-15, maturity=2025-01-15, f=2, coupon=8%, ACT/365 Fixed.
    // settle=2024-04-15: days from 2024-01-15 = 16(Jan)+29(Feb 2024)+31(Mar)+15(Apr) = 91 days.
    // accrued = 100 * 0.08 * (91/365) = 728/365.
    // Future CF1 (2024-07-15): 91 days from settle -> t1 = 91/365.
    // Future CF2 (2025-01-15): 91 + 184 = 275 days from settle -> t2 = 275/365.
    Bond bond =
        standardBond(LocalDate.of(2024, 1, 15), LocalDate.of(2025, 1, 15))
            .couponRate(0.08)
            .frequency(2)
            .dayCount(DayCountId.ACT_365_FIXED)
            .build();

    PriceResult.Ok ok =
        assertInstanceOf(
            PriceResult.Ok.class,
            pricer.priceFromYield(bond, LocalDate.of(2024, 4, 15), emptyCal, 0.10));

    double expectedAccrued = 728.0 / 365.0;
    double expectedDirty =
        4.0 * StrictMath.pow(1.05, -2.0 * (91.0 / 365.0))
            + 104.0 * StrictMath.pow(1.05, -2.0 * (275.0 / 365.0));
    assertEquals(expectedAccrued, ok.accrued(), EPS);
    assertEquals(expectedDirty, ok.dirty(), EPS);
    assertEquals(expectedDirty - expectedAccrued, ok.clean(), EPS);
  }

  @Test
  void zeroCouponMatchesClosedFormWithZeroAccrued() {
    Bond zcb =
        standardBond(LocalDate.of(2024, 1, 15), LocalDate.of(2027, 1, 15))
            .couponType(CouponType.ZERO_COUPON)
            .couponRate(0.0)
            .frequency(2)
            .dayCount(DayCountId.THIRTY_360_US)
            .build();

    PriceResult.Ok ok =
        assertInstanceOf(
            PriceResult.Ok.class,
            pricer.priceFromYield(zcb, LocalDate.of(2024, 1, 15), emptyCal, 0.10));
    double expected = 100.0 / StrictMath.pow(1.05, 6.0);
    assertEquals(0.0, ok.accrued(), EPS);
    assertEquals(expected, ok.dirty(), EPS);
    assertEquals(expected, ok.clean(), EPS);
  }

  @Test
  void adjustedPaymentDatesUsedForDiscountingWhileUnadjustedUsedForAccrued() {
    HolidayCalendar mumbai =
        new HolidayCalendar(
            "IN_MUMBAI",
            Set.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY),
            Set.of(LocalDate.of(2026, 8, 17)));
    // Unadjusted dates: 2026-02-15 -> 2026-08-15 (Saturday).
    // FOLLOWING rolls paymentDate to Tuesday 2026-08-18.
    // Settle = 2026-05-15:
    //   Accrued uses unadjusted 2026-02-15 -> 2026-05-15: 13(Feb)+31(Mar)+30(Apr)+15(May) = 89d.
    //   Discount t_1 uses paymentDate 2026-08-18: 16(May)+30(Jun)+31(Jul)+18(Aug) = 95d.
    Bond bond =
        standardBond(LocalDate.of(2026, 2, 15), LocalDate.of(2026, 8, 15))
            .couponRate(0.08)
            .frequency(2)
            .dayCount(DayCountId.ACT_365_FIXED)
            .rollConvention(RollConvention.FOLLOWING)
            .build();

    PriceResult.Ok ok =
        assertInstanceOf(
            PriceResult.Ok.class,
            pricer.priceFromYield(bond, LocalDate.of(2026, 5, 15), mumbai, 0.10));

    assertEquals(100.0 * 0.08 * (89.0 / 365.0), ok.accrued(), EPS);
    double expectedDirty = 104.0 * StrictMath.pow(1.05, -2.0 * (95.0 / 365.0));
    assertEquals(expectedDirty, ok.dirty(), EPS);
    assertEquals(expectedDirty - ok.accrued(), ok.clean(), EPS);
  }

  @Test
  void rejectsInvalidYieldAndMaturedBondWithoutThrowing() {
    Bond bond =
        standardBond(LocalDate.of(2024, 1, 15), LocalDate.of(2025, 1, 15))
            .couponRate(0.08)
            .frequency(2)
            .build();

    PriceResult nanYield =
        pricer.priceFromYield(bond, LocalDate.of(2024, 6, 1), emptyCal, Double.NaN);
    assertEquals(
        ErrorCode.BAD_NUMBER, assertInstanceOf(PriceResult.Err.class, nanYield).errorCode());

    PriceResult badBase = pricer.priceFromYield(bond, LocalDate.of(2024, 6, 1), emptyCal, -2.0);
    assertEquals(
        ErrorCode.BAD_NUMBER, assertInstanceOf(PriceResult.Err.class, badBase).errorCode());

    PriceResult matured = pricer.priceFromYield(bond, LocalDate.of(2025, 1, 15), emptyCal, 0.08);
    assertEquals(ErrorCode.MATURED, assertInstanceOf(PriceResult.Err.class, matured).errorCode());
  }

  private static Bond.Builder standardBond(LocalDate issue, LocalDate maturity) {
    return Bond.builder()
        .isin("INE001A01036")
        .issueDate(issue)
        .maturityDate(maturity)
        .faceValue(1000.0)
        .couponType(CouponType.FIXED)
        .rollConvention(RollConvention.UNADJUSTED)
        .calendarId("NONE")
        .stubType(StubType.NONE);
  }
}
