package com.yubi.bondengine.domain.daycount;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * Actual/Actual ISDA (ISDA 2006 4.16(b)).
 *
 * <p>Rule implemented: split the interval {@code [start, end)} at January 1 calendar-year
 * boundaries. Days falling inside a leap year are divided by {@code 366.0}; days falling inside a
 * non-leap year are divided by {@code 365.0}, and the per-year fractions are summed.
 */
public final class ActActIsda implements DayCount {

  @Override
  public DayCountId id() {
    return DayCountId.ACT_ACT_ISDA;
  }

  @Override
  public double yearFraction(LocalDate start, LocalDate end) {
    if (start.equals(end)) {
      return 0.0;
    }
    if (end.isBefore(start)) {
      return -computeForward(end, start);
    }
    return computeForward(start, end);
  }

  private static double computeForward(LocalDate start, LocalDate end) {
    int startYear = start.getYear();
    int endYear = end.getYear();

    if (startYear == endYear) {
      return ChronoUnit.DAYS.between(start, end) / yearBasis(start);
    }

    double total = 0.0;
    LocalDate cursor = start;
    for (int year = startYear; year <= endYear; year++) {
      LocalDate nextBoundary = LocalDate.of(year + 1, 1, 1);
      LocalDate segmentEnd = end.isBefore(nextBoundary) ? end : nextBoundary;
      if (cursor.isBefore(segmentEnd)) {
        long days = ChronoUnit.DAYS.between(cursor, segmentEnd);
        total += days / yearBasis(cursor);
      }
      cursor = nextBoundary;
    }
    return total;
  }

  private static double yearBasis(LocalDate dateInYear) {
    return dateInYear.isLeapYear() ? 366.0 : 365.0;
  }
}
