package com.yubi.bondengine.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.yubi.bondengine.domain.daycount.Act360;
import com.yubi.bondengine.domain.daycount.Act365Fixed;
import com.yubi.bondengine.domain.daycount.ActActIsda;
import com.yubi.bondengine.domain.daycount.DayCount;
import com.yubi.bondengine.domain.daycount.Thirty360Us;
import com.yubi.bondengine.domain.daycount.ThirtyE360;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/** Hand-calculated unit tests for every Phase 1 {@link DayCount} strategy. */
class DayCountTest {

  private static final double EPS = 1e-12;

  @Test
  void act365FixedUsesFixed365DenominatorEvenInLeapYear() {
    DayCount dc = new Act365Fixed();

    // 2023-01-01 to 2023-07-01: Jan(31)+Feb(28)+Mar(31)+Apr(30)+May(31)+Jun(30) = 181 days.
    assertEquals(
        181.0 / 365.0, dc.yearFraction(LocalDate.of(2023, 1, 1), LocalDate.of(2023, 7, 1)), EPS);

    // 2024-01-01 to 2024-07-01: Jan(31)+Feb(29)+Mar(31)+Apr(30)+May(31)+Jun(30) = 182 days / 365.
    assertEquals(
        182.0 / 365.0, dc.yearFraction(LocalDate.of(2024, 1, 1), LocalDate.of(2024, 7, 1)), EPS);

    // 2024-02-28 to 2024-03-01: Feb 28->29 (1) + Feb 29->Mar 1 (1) = 2 days / 365.
    assertEquals(
        2.0 / 365.0, dc.yearFraction(LocalDate.of(2024, 2, 28), LocalDate.of(2024, 3, 1)), EPS);

    // Equal dates = 0.0; reversed dates negate cleanly without throwing.
    assertEquals(0.0, dc.yearFraction(LocalDate.of(2024, 5, 1), LocalDate.of(2024, 5, 1)), EPS);
    assertEquals(
        -181.0 / 365.0, dc.yearFraction(LocalDate.of(2023, 7, 1), LocalDate.of(2023, 1, 1)), EPS);
  }

  @Test
  void act360ComputesActualDaysOver360() {
    DayCount dc = new Act360();

    // 2023-01-01 to 2023-07-01: 181 days / 360.
    assertEquals(
        181.0 / 360.0, dc.yearFraction(LocalDate.of(2023, 1, 1), LocalDate.of(2023, 7, 1)), EPS);

    // 2024-01-01 to 2024-04-01: Jan(31)+Feb(29)+Mar(31) = 91 days / 360.
    assertEquals(
        91.0 / 360.0, dc.yearFraction(LocalDate.of(2024, 1, 1), LocalDate.of(2024, 4, 1)), EPS);
  }

  @Test
  void thirty360UsHandlesDay31AndFebEndOfMonthRules() {
    DayCount dc = new Thirty360Us();

    // 2023-01-15 to 2023-07-15: (0*360 + 6*30 + 0) / 360 = 180 / 360 = 0.5.
    assertEquals(0.5, dc.yearFraction(LocalDate.of(2023, 1, 15), LocalDate.of(2023, 7, 15)), EPS);

    // 2023-01-31 to 2023-03-31: d1=31->30, d2=31->30 -> (0 + 2*30 + 0) / 360 = 60 / 360.
    assertEquals(
        60.0 / 360.0, dc.yearFraction(LocalDate.of(2023, 1, 31), LocalDate.of(2023, 3, 31)), EPS);

    // 2023-04-30 to 2023-05-31: d1=30, d2=31->30 -> (0 + 1*30 + 0) / 360 = 30 / 360.
    assertEquals(
        30.0 / 360.0, dc.yearFraction(LocalDate.of(2023, 4, 30), LocalDate.of(2023, 5, 31)), EPS);

    // 2023-03-29 to 2023-05-31: d1=29 (<30), so d2 stays 31! -> (2*30 + 31 - 29) / 360 = 62 / 360.
    assertEquals(
        62.0 / 360.0, dc.yearFraction(LocalDate.of(2023, 3, 29), LocalDate.of(2023, 5, 31)), EPS);

    // 2023-02-28 to 2024-02-29: both are last day of Feb -> d1=30, d2=30 -> 360 / 360 = 1.0.
    assertEquals(1.0, dc.yearFraction(LocalDate.of(2023, 2, 28), LocalDate.of(2024, 2, 29)), EPS);

    // 2023-02-28 to 2023-03-31: start is last day of Feb -> d1=30, then d2=31->30 -> 30 / 360.
    assertEquals(
        30.0 / 360.0, dc.yearFraction(LocalDate.of(2023, 2, 28), LocalDate.of(2023, 3, 31)), EPS);

    // 2024-02-29 to 2024-03-15: start is last day of Feb -> d1=30, d2=15 -> (30 + 15 - 30) / 360 =
    // 15 / 360.
    assertEquals(
        15.0 / 360.0, dc.yearFraction(LocalDate.of(2024, 2, 29), LocalDate.of(2024, 3, 15)), EPS);
  }

  @Test
  void thirtyE360ClampsAny31AndDoesNotUseFebEomRule() {
    DayCount dc = new ThirtyE360();

    // 2023-03-29 to 2023-05-31: d1=29, d2=31->30 -> (2*30 + 30 - 29) / 360 = 61 / 360.
    assertEquals(
        61.0 / 360.0, dc.yearFraction(LocalDate.of(2023, 3, 29), LocalDate.of(2023, 5, 31)), EPS);

    // 2023-02-28 to 2023-03-31: d1=28 (no Feb EOM rule), d2=30 -> (1*30 + 30 - 28) / 360 = 32 /
    // 360.
    assertEquals(
        32.0 / 360.0, dc.yearFraction(LocalDate.of(2023, 2, 28), LocalDate.of(2023, 3, 31)), EPS);

    // 2023-01-31 to 2023-07-31: d1=30, d2=30 -> 180 / 360 = 0.5.
    assertEquals(0.5, dc.yearFraction(LocalDate.of(2023, 1, 31), LocalDate.of(2023, 7, 31)), EPS);
  }

  @Test
  void actActIsdaSplitsByCalendarYearAndLeapDenominator() {
    DayCount dc = new ActActIsda();

    // Inside a non-leap year: 2023-01-15 to 2023-04-15 = (31-15)+28+31+15 = 90 days / 365.
    assertEquals(
        90.0 / 365.0, dc.yearFraction(LocalDate.of(2023, 1, 15), LocalDate.of(2023, 4, 15)), EPS);

    // Inside a leap year: 2024-01-15 to 2024-04-15 = (31-15)+29+31+15 = 91 days / 366.
    assertEquals(
        91.0 / 366.0, dc.yearFraction(LocalDate.of(2024, 1, 15), LocalDate.of(2024, 4, 15)), EPS);

    // Spanning two years (2023 non-leap -> 2024 leap): 2023-12-01 to 2024-03-01
    // 2023 segment [2023-12-01, 2024-01-01): 31 days / 365.
    // 2024 segment [2024-01-01, 2024-03-01): 31(Jan) + 29(Feb) = 60 days / 366.
    double expectedSpan = (31.0 / 365.0) + (60.0 / 366.0);
    assertEquals(
        expectedSpan, dc.yearFraction(LocalDate.of(2023, 12, 1), LocalDate.of(2024, 3, 1)), EPS);

    // Reversed spanning dates return negative sum.
    assertEquals(
        -expectedSpan, dc.yearFraction(LocalDate.of(2024, 3, 1), LocalDate.of(2023, 12, 1)), EPS);

    // Full leap year 2024-01-01 to 2025-01-01: 366 / 366 = 1.0.
    assertEquals(1.0, dc.yearFraction(LocalDate.of(2024, 1, 1), LocalDate.of(2025, 1, 1)), EPS);
  }
}
