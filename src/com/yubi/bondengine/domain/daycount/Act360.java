package com.yubi.bondengine.domain.daycount;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * Actual/360 day-count convention.
 *
 * <p>Rule implemented: {@code actualDays / 360.0}.
 */
public final class Act360 implements DayCount {

  @Override
  public DayCountId id() {
    return DayCountId.ACT_360;
  }

  @Override
  public double yearFraction(LocalDate start, LocalDate end) {
    if (start.equals(end)) {
      return 0.0;
    }
    long days = ChronoUnit.DAYS.between(start, end);
    return days / 360.0;
  }
}
