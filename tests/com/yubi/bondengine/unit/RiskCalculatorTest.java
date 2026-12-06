package com.yubi.bondengine.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.yubi.bondengine.domain.dates.HolidayCalendar;
import com.yubi.bondengine.domain.dates.RollConvention;
import com.yubi.bondengine.domain.daycount.DayCountId;
import com.yubi.bondengine.domain.model.Bond;
import com.yubi.bondengine.domain.model.CouponType;
import com.yubi.bondengine.domain.model.PriceResult;
import com.yubi.bondengine.domain.model.StubType;
import com.yubi.bondengine.domain.pricing.Pricer;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@code RiskCalculator} comparing analytic metrics with hand math and finite
 * differences.
 */
class RiskCalculatorTest {

  private static final double EPS = 1e-11;
  private final Pricer pricer = new Pricer();
  private final HolidayCalendar emptyCal = HolidayCalendar.empty("NONE");

  @Test
  void zeroCouponBondMatchesClosedFormDurationConvexityAndDv01() {
    // 3-year zero-coupon, f=2, 30/360 US, y=10%:
    // Macaulay = 3.0, Modified = 3.0 / 1.05 = 2.857142857142857
    // Convexity = t*(t + 1/f) / (1 + y/f)^2 = 3.0 * 3.5 / 1.05^2 = 10.5 / 1.1025 =
    // 9.523809523809524
    // dirty = 100 / 1.05^6; DV01 = modDur * dirty * 0.0001
    Bond zcb =
        baseBond(LocalDate.of(2024, 1, 15), LocalDate.of(2027, 1, 15))
            .couponType(CouponType.ZERO_COUPON)
            .couponRate(0.0)
            .frequency(2)
            .dayCount(DayCountId.THIRTY_360_US)
            .build();

    PriceResult.Ok ok =
        assertInstanceOf(
            PriceResult.Ok.class,
            pricer.priceFromYield(zcb, LocalDate.of(2024, 1, 15), emptyCal, 0.10));

    double expectedModDur = 3.0 / 1.05;
    double expectedConvexity = 10.5 / (1.05 * 1.05);
    double expectedDv01 = expectedModDur * ok.dirty() * 0.0001;

    assertEquals(expectedModDur, ok.modifiedDuration(), EPS);
    assertEquals(expectedConvexity, ok.convexity(), EPS);
    assertEquals(expectedDv01, ok.dv01(), EPS);
  }

  @Test
  void analyticDurationAndConvexityMatchCentralFiniteDifferences() {
    Bond bond =
        baseBond(LocalDate.of(2024, 1, 15), LocalDate.of(2029, 1, 15))
            .couponRate(0.0825)
            .frequency(2)
            .dayCount(DayCountId.ACT_365_FIXED)
            .build();

    LocalDate settle = LocalDate.of(2024, 4, 15);
    double y = 0.0915;
    // Optimal IEEE-754 double step sizes: O(eps^(1/3)) ~ 1e-5 for 1st deriv,
    // O(eps^(1/4)) ~ 1e-4 for 2nd deriv (avoids catastrophic cancellation in P(y+h)-2P+P(y-h)).
    double h1 = 1e-5;
    double h2 = 1e-4;

    PriceResult.Ok base =
        assertInstanceOf(PriceResult.Ok.class, pricer.priceFromYield(bond, settle, emptyCal, y));
    PriceResult.Ok up1 =
        assertInstanceOf(
            PriceResult.Ok.class, pricer.priceFromYield(bond, settle, emptyCal, y + h1));
    PriceResult.Ok down1 =
        assertInstanceOf(
            PriceResult.Ok.class, pricer.priceFromYield(bond, settle, emptyCal, y - h1));
    PriceResult.Ok up2 =
        assertInstanceOf(
            PriceResult.Ok.class, pricer.priceFromYield(bond, settle, emptyCal, y + h2));
    PriceResult.Ok down2 =
        assertInstanceOf(
            PriceResult.Ok.class, pricer.priceFromYield(bond, settle, emptyCal, y - h2));

    double fdModDur = -(up1.dirty() - down1.dirty()) / (2.0 * h1 * base.dirty());
    double fdConvexity =
        (up2.dirty() - 2.0 * base.dirty() + down2.dirty()) / (h2 * h2 * base.dirty());

    assertEquals(fdModDur, base.modifiedDuration(), 1e-7);
    assertEquals(fdConvexity, base.convexity(), 1e-6);
    assertEquals(base.modifiedDuration() * base.dirty() * 0.0001, base.dv01(), EPS);
  }

  private static Bond.Builder baseBond(LocalDate issue, LocalDate maturity) {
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
