package com.yubi.bondengine.property;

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
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.DoubleRange;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.constraints.Scale;

/** Jqwik property-based tests proving universal pricing and yield-solver invariants. */
class BondPropertyTest {

  private final Pricer pricer = new Pricer();
  private final HolidayCalendar emptyCal = HolidayCalendar.empty("NONE");

  @Property(tries = 200)
  void higherYieldStrictlyLowersDirtyAndCleanPrice(
      @ForAll("frequencies") int frequency,
      @ForAll @DoubleRange(min = 0.0, max = 0.15) @Scale(4) double couponRate,
      @ForAll @IntRange(min = 2, max = 20) int years,
      @ForAll @DoubleRange(min = -0.10, max = 0.30) @Scale(4) double y1,
      @ForAll @DoubleRange(min = 0.0001, max = 0.20) @Scale(4) double deltaY,
      @ForAll("dayCounts") DayCountId dayCount) {
    Bond bond = buildBond(years, couponRate, frequency, dayCount, CouponType.FIXED);
    LocalDate settle = LocalDate.of(2024, 4, 15);
    double y2 = y1 + deltaY;

    PriceResult.Ok p1 =
        assertInstanceOf(PriceResult.Ok.class, pricer.priceFromYield(bond, settle, emptyCal, y1));
    PriceResult.Ok p2 =
        assertInstanceOf(PriceResult.Ok.class, pricer.priceFromYield(bond, settle, emptyCal, y2));

    assertTrue(p2.dirty() < p1.dirty());
    assertTrue(p2.clean() < p1.clean());
    assertEquals(p1.dirty(), p1.clean() + p1.accrued(), 1e-12);
    assertTrue(p1.accrued() >= 0.0);
  }

  @Property(tries = 200)
  void priceYieldRoundTripHoldsAcrossArbitraryBonds(
      @ForAll("frequencies") int frequency,
      @ForAll @DoubleRange(min = 0.0, max = 0.14) double couponRate,
      @ForAll @IntRange(min = 1, max = 25) int years,
      @ForAll @DoubleRange(min = -0.10, max = 0.40) double yield,
      @ForAll("dayCounts") DayCountId dayCount) {
    Bond bond = buildBond(years, couponRate, frequency, dayCount, CouponType.FIXED);
    LocalDate settle = LocalDate.of(2024, 3, 18);

    PriceResult.Ok priced =
        assertInstanceOf(
            PriceResult.Ok.class, pricer.priceFromYield(bond, settle, emptyCal, yield));
    PriceResult.Ok solved =
        assertInstanceOf(
            PriceResult.Ok.class,
            pricer.priceFromCleanPrice(bond, settle, emptyCal, priced.clean()));

    assertEquals(yield, solved.ytm(), 1e-9);
    assertEquals(priced.dirty(), solved.dirty(), 1e-9);
  }

  @Property(tries = 200)
  void zeroCouponMatchesClosedFormAcrossYieldsAndDayCounts(
      @ForAll("frequencies") int frequency,
      @ForAll @IntRange(min = 1, max = 30) int years,
      @ForAll @DoubleRange(min = -0.15, max = 0.35) double yield,
      @ForAll("dayCounts") DayCountId dayCount) {
    Bond zcb = buildBond(years, 0.0, frequency, dayCount, CouponType.ZERO_COUPON);
    LocalDate settle = LocalDate.of(2024, 5, 10);

    PriceResult.Ok ok =
        assertInstanceOf(PriceResult.Ok.class, pricer.priceFromYield(zcb, settle, emptyCal, yield));
    double t = DayCountRegistry.forId(dayCount).yearFraction(settle, zcb.maturityDate());
    double expected =
        (yield == 0.0) ? 100.0 : 100.0 / StrictMath.pow(1.0 + yield / frequency, frequency * t);
    assertEquals(expected, ok.dirty(), 1e-11);
    assertEquals(0.0, ok.accrued(), 1e-12);
  }

  @Provide
  Arbitrary<Integer> frequencies() {
    return Arbitraries.of(1, 2, 4, 12);
  }

  @Provide
  Arbitrary<DayCountId> dayCounts() {
    return Arbitraries.of(DayCountId.values());
  }

  private static Bond buildBond(
      int years, double couponRate, int frequency, DayCountId dayCount, CouponType couponType) {
    LocalDate issue = LocalDate.of(2024, 1, 15);
    return Bond.builder()
        .isin("PROP")
        .issueDate(issue)
        .maturityDate(issue.plusYears(years))
        .faceValue(1000.0)
        .couponType(couponType)
        .couponRate(couponRate)
        .frequency(frequency)
        .dayCount(dayCount)
        .rollConvention(RollConvention.UNADJUSTED)
        .calendarId("NONE")
        .stubType(StubType.NONE)
        .build();
  }
}
