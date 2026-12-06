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
import com.yubi.bondengine.domain.solver.BrentSolver;
import com.yubi.bondengine.domain.solver.YieldSolver;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/** Unit tests for {@link YieldSolver}, {@link BrentSolver}, and clean/dirty yield solving. */
class YieldSolverTest {

  private final Pricer pricer = new Pricer();
  private final HolidayCalendar emptyCal = HolidayCalendar.empty("NONE");

  @Test
  void solvesExactYieldForSampleThreeYearAndParBonds() {
    Bond sample =
        baseBond(LocalDate.of(2024, 1, 15), LocalDate.of(2027, 1, 15))
            .couponRate(0.08)
            .frequency(2)
            .dayCount(DayCountId.THIRTY_360_US)
            .build();

    // From Phase 3 hand calculation: 94.92430793273255 -> yield = 10% (0.10).
    double clean3y =
        4.0 * (1.0 - StrictMath.pow(1.05, -6.0)) / 0.05 + 100.0 * StrictMath.pow(1.05, -6.0);
    PriceResult.Ok solvedSample =
        assertInstanceOf(
            PriceResult.Ok.class,
            pricer.priceFromCleanPrice(sample, LocalDate.of(2024, 1, 15), emptyCal, clean3y));
    assertEquals(0.10, solvedSample.ytm(), 1e-11);

    // Par clean price on coupon date -> ytm == couponRate.
    PriceResult.Ok solvedPar =
        assertInstanceOf(
            PriceResult.Ok.class,
            pricer.priceFromCleanPrice(sample, LocalDate.of(2024, 1, 15), emptyCal, 100.0));
    assertEquals(0.08, solvedPar.ytm(), 1e-11);
  }

  @Test
  void solvesZeroAndNegativeYieldsCleanly() {
    Bond bond =
        baseBond(LocalDate.of(2024, 1, 15), LocalDate.of(2025, 1, 15))
            .couponRate(0.04)
            .frequency(2)
            .dayCount(DayCountId.THIRTY_360_US)
            .build();

    // Zero yield on 1-year 4% semi-annual -> clean = 104.0.
    PriceResult.Ok zeroSolved =
        assertInstanceOf(
            PriceResult.Ok.class,
            pricer.priceFromCleanPrice(bond, LocalDate.of(2024, 1, 15), emptyCal, 104.0));
    assertEquals(0.0, zeroSolved.ytm(), 1e-11);

    // Negative yield -2% -> clean = 103.98 / 0.9801 -> ytm = -0.02.
    PriceResult.Ok negSolved =
        assertInstanceOf(
            PriceResult.Ok.class,
            pricer.priceFromCleanPrice(bond, LocalDate.of(2024, 1, 15), emptyCal, 103.98 / 0.9801));
    assertEquals(-0.02, negSolved.ytm(), 1e-11);
  }

  @Test
  void brentFallbackSolvesMonotonicRootAndStopsAtNonConvergence() {
    // Standalone Brent test on a non-linear function x^3 - 2 = 0 in [1.0, 2.0].
    double cubeRoot2 = BrentSolver.solve(x -> x * x * x - 2.0, 1.0, 2.0, 1e-12, 100);
    assertEquals(StrictMath.cbrt(2.0), cubeRoot2, 1e-11);

    // YieldSolver returns NO_CONVERGENCE when price is impossible/unbracketed (e.g., <= 0 or
    // exceeds undiscounted cash flows at -50% yield).
    double[] amounts = new double[] {4.0, 104.0};
    double[] times = new double[] {0.5, 1.0};
    YieldSolver.Result negativePrice = YieldSolver.solve(amounts, times, 2, -5.0, 0.08);
    assertEquals(
        ErrorCode.NO_CONVERGENCE,
        assertInstanceOf(YieldSolver.Result.Err.class, negativePrice).errorCode());

    YieldSolver.Result absurdHighPrice = YieldSolver.solve(amounts, times, 2, 1000.0, 0.08);
    assertEquals(
        ErrorCode.NO_CONVERGENCE,
        assertInstanceOf(YieldSolver.Result.Err.class, absurdHighPrice).errorCode());

    // Extreme valid yield inside [-0.5, 5.0] converges even from bad initial guess.
    YieldSolver.Result extremeYield = YieldSolver.solve(amounts, times, 2, 18.0, 0.08);
    double y = assertInstanceOf(YieldSolver.Result.Ok.class, extremeYield).yield();
    assertTrue(y > 1.0 && y <= 5.0);
  }

  @Test
  void invalidPriceReturnsTypedErrorWithoutThrowing() {
    Bond bond =
        baseBond(LocalDate.of(2024, 1, 15), LocalDate.of(2026, 1, 15))
            .couponRate(0.08)
            .frequency(2)
            .build();

    PriceResult nanPrice =
        pricer.priceFromCleanPrice(bond, LocalDate.of(2024, 6, 1), emptyCal, Double.NaN);
    assertEquals(
        ErrorCode.BAD_NUMBER, assertInstanceOf(PriceResult.Err.class, nanPrice).errorCode());

    PriceResult impossible =
        pricer.priceFromDirtyPrice(bond, LocalDate.of(2024, 6, 1), emptyCal, 5000.0);
    assertEquals(
        ErrorCode.NO_CONVERGENCE, assertInstanceOf(PriceResult.Err.class, impossible).errorCode());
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
