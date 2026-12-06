package com.yubi.bondengine.domain.daycount;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * Actual/365 Fixed day-count convention (standard for INR corporate bonds and NCDs).
 *
 * <p>Rule implemented: {@code actualDays / 365.0}, using a fixed 365-day denominator even across
 * leap years.
 */
public final class Act365Fixed implements DayCount {

  @Override
  public DayCountId id() {
    return DayCountId.ACT_365_FIXED;
  }

  @Override
  public double yearFraction(LocalDate start, LocalDate end) {
    if (start.equals(end)) {
      return 0.0;
    }
    // Anti-symmetric sign for reversed dates avoids throwing exceptions in pure math.
    long days = ChronoUnit.DAYS.between(start, end);
    return days / 365.0;
  }
}
