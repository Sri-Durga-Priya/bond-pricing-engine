package com.yubi.bondengine.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yubi.bondengine.adapters.out.csv.CsvCurveLoader;
import com.yubi.bondengine.adapters.out.memory.InMemoryHolidayCalendarRepository;
import com.yubi.bondengine.adapters.out.memory.InMemorySpreadCurveRepository;
import com.yubi.bondengine.adapters.out.memory.InMemoryYieldCurveRepository;
import com.yubi.bondengine.application.PricingService;
import com.yubi.bondengine.domain.curve.CompoundingConvention;
import com.yubi.bondengine.domain.curve.LinearInterpolator;
import com.yubi.bondengine.domain.curve.LogDiscountInterpolator;
import com.yubi.bondengine.domain.curve.SpreadCurve;
import com.yubi.bondengine.domain.curve.YieldCurve;
import com.yubi.bondengine.domain.dates.HolidayCalendar;
import com.yubi.bondengine.domain.dates.RollConvention;
import com.yubi.bondengine.domain.daycount.DayCountId;
import com.yubi.bondengine.domain.model.Bond;
import com.yubi.bondengine.domain.model.CouponType;
import com.yubi.bondengine.domain.model.ErrorCode;
import com.yubi.bondengine.domain.model.PriceResult;
import com.yubi.bondengine.domain.model.StubType;
import com.yubi.bondengine.domain.pricing.Pricer;
import com.yubi.bondengine.domain.validation.BondValidator;
import com.yubi.bondengine.domain.validation.RawBondInput;
import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Unit tests for Phase 10 yield curves, spread curves, interpolators, and curve pricing. */
class CurvePricingTest {

  private static final double EPS = 1e-11;

  @Test
  void interpolatorsHandleInteriorAndFlatExtrapolation() {
    double[] tenors = {0.5, 1.0, 2.0};
    double[] rates = {0.06, 0.07, 0.08};

    LinearInterpolator linear = new LinearInterpolator();
    assertEquals(0.06, linear.interpolate(tenors, rates, 0.10), EPS); // flat left
    assertEquals(0.075, linear.interpolate(tenors, rates, 1.50), EPS); // linear mid
    assertEquals(0.08, linear.interpolate(tenors, rates, 15.0), EPS); // flat right

    LogDiscountInterpolator logDf = new LogDiscountInterpolator();
    assertEquals(0.06, logDf.interpolate(tenors, rates, 0.10), EPS); // flat left
    assertEquals(0.08, logDf.interpolate(tenors, rates, 15.0), EPS); // flat right
    // At t=1.5: lnDF(1.0) = -0.07, lnDF(2.0) = -0.16 -> midpoint lnDF = -0.115 -> r = 0.115/1.5.
    assertEquals(0.115 / 1.5, logDf.interpolate(tenors, rates, 1.50), EPS);
  }

  @Test
  void validatesNodesCompoundingConversionAndConsistency() {
    LinearInterpolator linear = new LinearInterpolator();

    // Reject unsorted, duplicate, negative tenor, zero/negative DF, and inconsistent pair.
    assertInvalid(
        YieldCurve.of(
            "U",
            new double[] {1.0, 0.5},
            new double[] {0.06, 0.07},
            null,
            CompoundingConvention.CONTINUOUS,
            linear));
    assertInvalid(
        YieldCurve.of(
            "D",
            new double[] {1.0, 1.0},
            new double[] {0.06, 0.07},
            null,
            CompoundingConvention.CONTINUOUS,
            linear));
    assertInvalid(
        YieldCurve.of(
            "N",
            new double[] {-0.5, 1.0},
            new double[] {0.06, 0.07},
            null,
            CompoundingConvention.CONTINUOUS,
            linear));
    assertInvalid(
        YieldCurve.of(
            "ZDF",
            new double[] {1.0},
            null,
            new double[] {0.0},
            CompoundingConvention.CONTINUOUS,
            linear));
    assertInvalid(
        YieldCurve.of(
            "Z0",
            new double[] {0.0, 1.0},
            null,
            new double[] {0.99, 0.93},
            CompoundingConvention.CONTINUOUS,
            linear));
    assertInvalid(
        YieldCurve.of(
            "INC",
            new double[] {1.0},
            new double[] {0.07},
            new double[] {0.90},
            CompoundingConvention.CONTINUOUS,
            linear));
    assertInvalid(
        SpreadCurve.of("SDUP", new double[] {1.0, 1.0}, new double[] {0.01, 0.02}, linear));

    // Annual rate 0.08 with consistent DF = 1/1.08 converts to continuous ln(1.08) and keeps
    // metadata.
    double annualRate = 0.08;
    double annualDf = 1.0 / 1.08;
    YieldCurve.Result okRes =
        YieldCurve.of(
            "ANN",
            new double[] {0.0, 1.0},
            new double[] {annualRate, annualRate},
            new double[] {1.0, annualDf},
            CompoundingConvention.ANNUAL,
            linear);
    YieldCurve curve = assertInstanceOf(YieldCurve.Result.Ok.class, okRes).curve();
    assertEquals(CompoundingConvention.ANNUAL, curve.sourceCompounding());
    assertEquals(StrictMath.log(1.08), curve.zeroRate(1.0), EPS);
    assertEquals(annualDf, curve.discountFactor(1.0), EPS);
    assertEquals(1.0, curve.discountFactor(0.0), EPS);
  }

  @Test
  void flatCurvePricingMatchesEquivalentYieldAndSpreadRaisesImpliedYtm() throws IOException {
    // Semi-annual yield y=0.08 -> equivalent continuous rate r = 2 * ln(1 + 0.08/2).
    double semiYield = 0.08;
    double contZero = 2.0 * StrictMath.log(1.0 + semiYield / 2.0);
    YieldCurve flatCurve =
        assertInstanceOf(
                YieldCurve.Result.Ok.class,
                YieldCurve.of(
                    "FLAT",
                    new double[] {0.5, 5.0},
                    new double[] {contZero, contZero},
                    null,
                    CompoundingConvention.CONTINUOUS,
                    new LinearInterpolator()))
            .curve();

    Bond bond =
        Bond.builder()
            .isin("INE001A01036")
            .issueDate(LocalDate.of(2024, 1, 15))
            .maturityDate(LocalDate.of(2028, 1, 15))
            .faceValue(1000.0)
            .couponType(CouponType.FIXED)
            .couponRate(0.0825)
            .frequency(2)
            .dayCount(DayCountId.ACT_365_FIXED)
            .rollConvention(RollConvention.UNADJUSTED)
            .calendarId("NONE")
            .stubType(StubType.NONE)
            .discountCurveId("FLAT")
            .build();

    Pricer pricer = new Pricer();
    HolidayCalendar cal = HolidayCalendar.empty("NONE");
    LocalDate settle = LocalDate.of(2025, 4, 15);

    PriceResult.Ok fromYield =
        assertInstanceOf(PriceResult.Ok.class, pricer.priceFromYield(bond, settle, cal, semiYield));
    PriceResult.Ok fromCurve =
        assertInstanceOf(
            PriceResult.Ok.class, pricer.priceFromCurve(bond, settle, cal, flatCurve, null));

    assertEquals(fromYield.dirty(), fromCurve.dirty(), 1e-10);
    assertEquals(fromYield.clean(), fromCurve.clean(), 1e-10);
    assertEquals(semiYield, fromCurve.ytm(), 1e-10);
    assertEquals(fromYield.modifiedDuration(), fromCurve.modifiedDuration(), 1e-10);

    // Load sample curves and confirm bps -> decimal conversion + spread lowers price.
    CsvCurveLoader loader = new CsvCurveLoader();
    Map<String, YieldCurve> yieldCurves =
        loader.loadYieldCurves(Path.of("data", "sample", "yield_curve.csv"));
    Map<String, SpreadCurve> spreadCurves =
        loader.loadSpreadCurves(Path.of("data", "sample", "credit_spreads.csv"));

    SpreadCurve aaa = spreadCurves.get("SPREAD_AAA");
    assertEquals(0.0045, aaa.spread(0.5), EPS); // 45 bps -> 0.0045 decimal
    YieldCurve gsec = yieldCurves.get("INR_GSEC");

    PriceResult.Ok riskFree =
        assertInstanceOf(
            PriceResult.Ok.class, pricer.priceFromCurve(bond, settle, cal, gsec, null));
    PriceResult.Ok creditPriced =
        assertInstanceOf(PriceResult.Ok.class, pricer.priceFromCurve(bond, settle, cal, gsec, aaa));
    assertTrue(creditPriced.clean() < riskFree.clean());
    assertTrue(creditPriced.ytm() > riskFree.ytm());
  }

  @Test
  void pricingServiceRoutesCurveQuotesAndPreservesLegacyConstructors() throws IOException {
    InMemoryHolidayCalendarRepository calRepo = new InMemoryHolidayCalendarRepository();
    calRepo.save(HolidayCalendar.empty("IN_MUMBAI"));

    CsvCurveLoader loader = new CsvCurveLoader();
    InMemoryYieldCurveRepository yieldRepo = new InMemoryYieldCurveRepository();
    yieldRepo.saveAll(loader.loadYieldCurves(Path.of("data", "sample", "yield_curve.csv")));
    InMemorySpreadCurveRepository spreadRepo = new InMemorySpreadCurveRepository();
    spreadRepo.saveAll(loader.loadSpreadCurves(Path.of("data", "sample", "credit_spreads.csv")));

    PricingService service =
        new PricingService(calRepo, yieldRepo, spreadRepo, new BondValidator(), new Pricer());

    RawBondInput curveRow =
        new RawBondInput(
            "INE001A01036",
            "2024-01-15",
            "2029-01-15",
            "1000",
            "FIXED",
            "0.0825",
            "2",
            "ACT/365",
            "UNADJUSTED",
            "IN_MUMBAI",
            "NONE",
            "INR",
            "INR_GSEC",
            "SPREAD_AAA",
            "CURVE",
            "");
    PriceResult.Ok ok =
        assertInstanceOf(PriceResult.Ok.class, service.price(curveRow, LocalDate.of(2026, 3, 16)));
    assertTrue(ok.clean() > 90.0 && ok.ytm() > 0.07);

    // Missing or unknown curve returns INVALID_CURVE without throwing.
    RawBondInput unknownCurve =
        new RawBondInput(
            "INE001A01036",
            "2024-01-15",
            "2029-01-15",
            "1000",
            "FIXED",
            "0.0825",
            "2",
            "ACT/365",
            "UNADJUSTED",
            "IN_MUMBAI",
            "NONE",
            "INR",
            "NO_SUCH_CURVE",
            null,
            "CURVE",
            "");
    assertEquals(
        ErrorCode.INVALID_CURVE,
        assertInstanceOf(
                PriceResult.Err.class, service.price(unknownCurve, LocalDate.of(2026, 3, 16)))
            .errorCode());

    // Legacy 1-arg PricingService constructor still handles YIELD quotes identically.
    PricingService legacyService = new PricingService(calRepo);
    RawBondInput yieldRow =
        new RawBondInput(
            "INE001A01036",
            "2024-01-15",
            "2029-01-15",
            "1000",
            "FIXED",
            "0.0825",
            "2",
            "ACT/365",
            "UNADJUSTED",
            "IN_MUMBAI",
            "NONE",
            "INR",
            null,
            null,
            "YIELD",
            "0.085");
    assertInstanceOf(
        PriceResult.Ok.class, legacyService.price(yieldRow, LocalDate.of(2026, 3, 16)));
    assertEquals(
        ErrorCode.INVALID_CURVE,
        assertInstanceOf(
                PriceResult.Err.class, legacyService.price(curveRow, LocalDate.of(2026, 3, 16)))
            .errorCode());
  }

  private static void assertInvalid(YieldCurve.Result result) {
    assertEquals(
        ErrorCode.INVALID_CURVE, assertInstanceOf(YieldCurve.Result.Err.class, result).errorCode());
  }

  private static void assertInvalid(SpreadCurve.Result result) {
    assertEquals(
        ErrorCode.INVALID_CURVE,
        assertInstanceOf(SpreadCurve.Result.Err.class, result).errorCode());
  }
}
