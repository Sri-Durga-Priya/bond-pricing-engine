package com.yubi.bondengine.invariants;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yubi.bondengine.domain.dates.HolidayCalendar;
import com.yubi.bondengine.domain.dates.RollConvention;
import com.yubi.bondengine.domain.daycount.DayCountId;
import com.yubi.bondengine.domain.daycount.DayCountRegistry;
import com.yubi.bondengine.domain.model.Bond;
import com.yubi.bondengine.domain.model.CouponType;
import com.yubi.bondengine.domain.model.PriceResult;
import com.yubi.bondengine.domain.model.StubType;
import com.yubi.bondengine.domain.pricing.Pricer;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Proves core financial sanity invariants from Section 5 of the project brief. */
class BondInvariantsTest {

  private final Pricer pricer = new Pricer();
  private final HolidayCalendar emptyCal = HolidayCalendar.empty("NONE");

  @Test
  void priceIsStrictlyMonotonicDecreasingInYield() {
    Bond bond =
        standardBond(LocalDate.of(2023, 1, 15), LocalDate.of(2030, 1, 15))
            .couponRate(0.0825)
            .frequency(2)
            .dayCount(DayCountId.ACT_365_FIXED)
            .build();
    LocalDate settle = LocalDate.of(2025, 4, 10);

    double[] yields = {-0.05, 0.0, 0.04, 0.0825, 0.15, 0.40};
    double prevDirty = Double.POSITIVE_INFINITY;
    for (double y : yields) {
      PriceResult.Ok ok =
          assertInstanceOf(PriceResult.Ok.class, pricer.priceFromYield(bond, settle, emptyCal, y));
      assertTrue(ok.dirty() < prevDirty, "Expected dirty price to decrease as yield rises");
      assertTrue(ok.modifiedDuration() > 0.0);
      assertTrue(ok.convexity() > 0.0);
      prevDirty = ok.dirty();
    }
  }

  @Test
  void roundTripPriceYieldPriceMatchesWithinTolerance1eMinus10() {
    List<Bond> bonds =
        List.of(
            standardBond(LocalDate.of(2023, 2, 28), LocalDate.of(2028, 2, 29))
                .couponRate(0.075)
                .frequency(2)
                .dayCount(DayCountId.ACT_365_FIXED)
                .build(),
            standardBond(LocalDate.of(2024, 1, 15), LocalDate.of(2029, 1, 15))
                .couponRate(0.09)
                .frequency(4)
                .dayCount(DayCountId.ACT_ACT_ISDA)
                .build(),
            standardBond(LocalDate.of(2024, 1, 15), LocalDate.of(2124, 1, 15))
                .couponRate(0.065)
                .frequency(2)
                .dayCount(DayCountId.THIRTY_360_US)
                .build(),
            standardBond(LocalDate.of(2024, 1, 15), LocalDate.of(2031, 1, 15))
                .couponType(CouponType.ZERO_COUPON)
                .couponRate(0.0)
                .frequency(2)
                .dayCount(DayCountId.ACT_365_FIXED)
                .build());

    double[] testYields = {-0.03, 0.0, 0.045, 0.085, 0.25};
    LocalDate settle = LocalDate.of(2025, 6, 18);

    for (Bond bond : bonds) {
      for (double y : testYields) {
        PriceResult.Ok priced =
            assertInstanceOf(
                PriceResult.Ok.class, pricer.priceFromYield(bond, settle, emptyCal, y));
        PriceResult.Ok solved =
            assertInstanceOf(
                PriceResult.Ok.class,
                pricer.priceFromCleanPrice(bond, settle, emptyCal, priced.clean()));
        PriceResult.Ok repriced =
            assertInstanceOf(
                PriceResult.Ok.class, pricer.priceFromYield(bond, settle, emptyCal, solved.ytm()));

        assertEquals(y, solved.ytm(), 1e-10);
        assertEquals(priced.clean(), repriced.clean(), 1e-10);
        assertEquals(priced.dirty(), repriced.dirty(), 1e-10);
        assertEquals(priced.dirty(), priced.clean() + priced.accrued(), 1e-12);
      }
    }
  }

  @Test
  void accruedNeverExceedsOneRegularCouponOnStandardBonds() {
    // Use 30/360 US and ACT/365 Fixed across every month of a semi-annual period.
    Bond bond30 =
        standardBond(LocalDate.of(2024, 1, 15), LocalDate.of(2027, 1, 15))
            .couponRate(0.08)
            .frequency(2)
            .dayCount(DayCountId.THIRTY_360_US)
            .build();
    double oneCoupon = 100.0 * bond30.couponRate() / bond30.frequency();

    LocalDate cursor = LocalDate.of(2024, 1, 15);
    LocalDate end = LocalDate.of(2024, 7, 15);
    while (cursor.isBefore(end)) {
      PriceResult.Ok ok =
          assertInstanceOf(
              PriceResult.Ok.class, pricer.priceFromYield(bond30, cursor, emptyCal, 0.08));
      assertTrue(ok.accrued() >= 0.0);
      assertTrue(ok.accrued() <= oneCoupon + 1e-12, "Accrued exceeded one coupon on " + cursor);
      cursor = cursor.plusDays(1);
    }
  }

  @Test
  void zeroCouponAlwaysMatchesClosedFormAndParBondStaysNearPar() {
    Bond zcb =
        standardBond(LocalDate.of(2024, 3, 1), LocalDate.of(2029, 9, 1))
            .couponType(CouponType.ZERO_COUPON)
            .couponRate(0.0)
            .frequency(2)
            .dayCount(DayCountId.ACT_ACT_ISDA)
            .build();
    LocalDate settle = LocalDate.of(2025, 5, 12);
    double t = DayCountRegistry.forId(zcb.dayCount()).yearFraction(settle, zcb.maturityDate());
    for (double y : new double[] {-0.02, 0.0, 0.075, 0.14}) {
      PriceResult.Ok ok =
          assertInstanceOf(PriceResult.Ok.class, pricer.priceFromYield(zcb, settle, emptyCal, y));
      double closedForm = (y == 0.0) ? 100.0 : 100.0 / StrictMath.pow(1.0 + y / 2.0, 2.0 * t);
      assertEquals(closedForm, ok.dirty(), 1e-12);
      assertEquals(0.0, ok.accrued(), 1e-12);
    }

    // Coupon == yield on coupon date with 30/360 gives exact 100.0 par.
    Bond parBond =
        standardBond(LocalDate.of(2024, 1, 15), LocalDate.of(2034, 1, 15))
            .couponRate(0.0725)
            .frequency(2)
            .dayCount(DayCountId.THIRTY_360_US)
            .build();
    PriceResult.Ok par =
        assertInstanceOf(
            PriceResult.Ok.class,
            pricer.priceFromYield(parBond, LocalDate.of(2025, 7, 15), emptyCal, 0.0725));
    assertEquals(100.0, par.clean(), 1e-10);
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
