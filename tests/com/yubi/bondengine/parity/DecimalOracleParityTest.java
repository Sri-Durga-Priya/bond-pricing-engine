package com.yubi.bondengine.parity;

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
import com.yubi.bondengine.reference.DecimalOracle;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Verifies IEEE-754 {@code double} {@link Pricer} agrees with 34-digit {@link DecimalOracle} across
 * 10,000 random bonds within {@code 1e-9}.
 */
class DecimalOracleParityTest {

  private static final double TOLERANCE = 1e-9;

  @Test
  void doublePricerMatchesBigDecimalOracleAcrossTenThousandRandomBonds() {
    Random rng = new Random(20261205L);
    Pricer pricer = new Pricer();
    HolidayCalendar calendar =
        new HolidayCalendar(
            "IN_MUMBAI",
            Set.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY),
            Set.of(
                LocalDate.of(2025, 4, 18),
                LocalDate.of(2025, 10, 2),
                LocalDate.of(2026, 1, 26),
                LocalDate.of(2026, 4, 3)));

    DayCountId[] dayCounts = DayCountId.values();
    RollConvention[] rolls = RollConvention.values();
    StubType[] stubs = StubType.values();
    int[] freqs = {1, 2, 4, 12};

    for (int i = 0; i < 10_000; i++) {
      int issueYear = 2020 + rng.nextInt(5);
      int issueMonth = 1 + rng.nextInt(12);
      int issueDay = 1 + rng.nextInt(LocalDate.of(issueYear, issueMonth, 1).lengthOfMonth());
      LocalDate issue = LocalDate.of(issueYear, issueMonth, issueDay);

      int tenorMonths = 6 + rng.nextInt(15 * 12);
      LocalDate maturity = issue.plusMonths(tenorMonths);

      long totalDays = java.time.temporal.ChronoUnit.DAYS.between(issue, maturity);
      long settleOffset = rng.nextInt((int) StrictMath.max(1, totalDays - 1));
      LocalDate settle = issue.plusDays(settleOffset);

      CouponType couponType = rng.nextInt(10) == 0 ? CouponType.ZERO_COUPON : CouponType.FIXED;
      double couponRate =
          couponType == CouponType.ZERO_COUPON ? 0.0 : (rng.nextInt(1500) / 10_000.0);
      int freq = freqs[rng.nextInt(freqs.length)];
      DayCountId dc = dayCounts[rng.nextInt(dayCounts.length)];
      RollConvention roll = rolls[rng.nextInt(rolls.length)];
      StubType stub = stubs[rng.nextInt(stubs.length)];
      double yield = -0.05 + (rng.nextDouble() * 0.30); // [-5%, +25%]

      Bond bond =
          Bond.builder()
              .isin("RAND" + i)
              .issueDate(issue)
              .maturityDate(maturity)
              .faceValue(1000.0)
              .couponType(couponType)
              .couponRate(couponRate)
              .frequency(freq)
              .dayCount(dc)
              .rollConvention(roll)
              .calendarId("IN_MUMBAI")
              .stubType(stub)
              .build();

      PriceResult actualRes = pricer.priceFromYield(bond, settle, calendar, yield);
      PriceResult oracleRes = DecimalOracle.priceFromYield(bond, settle, calendar, yield);

      if (actualRes instanceof PriceResult.Err actualErr) {
        PriceResult.Err oracleErr = assertInstanceOf(PriceResult.Err.class, oracleRes);
        assertEquals(oracleErr.errorCode(), actualErr.errorCode());
        continue;
      }

      PriceResult.Ok actual = assertInstanceOf(PriceResult.Ok.class, actualRes);
      PriceResult.Ok oracle = assertInstanceOf(PriceResult.Ok.class, oracleRes);

      assertEquals(oracle.dirty(), actual.dirty(), TOLERANCE, "dirty mismatch at i=" + i);
      assertEquals(oracle.accrued(), actual.accrued(), TOLERANCE, "accrued mismatch at i=" + i);
      assertEquals(oracle.clean(), actual.clean(), TOLERANCE, "clean mismatch at i=" + i);
      assertEquals(
          oracle.modifiedDuration(),
          actual.modifiedDuration(),
          TOLERANCE,
          "modDur mismatch at i=" + i);
      assertEquals(
          oracle.convexity(), actual.convexity(), TOLERANCE, "convexity mismatch at i=" + i);
      assertEquals(oracle.dv01(), actual.dv01(), TOLERANCE, "dv01 mismatch at i=" + i);
    }
  }
}
