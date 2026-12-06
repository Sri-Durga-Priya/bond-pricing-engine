package com.yubi.bondengine.domain.dates;

import java.time.LocalDate;

/** Pure date-arithmetic utilities for month stepping with end-of-month preservation and rolling. */
public final class DateRoll {

  private DateRoll() {}

  /** Returns {@code true} if {@code date} is the last calendar day of its month. */
  public static boolean isEndOfMonth(LocalDate date) {
    return date.getDayOfMonth() == date.lengthOfMonth();
  }

  /**
   * Adds {@code months} (positive or negative) to {@code anchor}.
   *
   * <p>When {@code preserveEndOfMonth} is {@code true} and {@code anchor} is on the last day of its
   * month (such as 28 Feb in a non-leap year or 31 Aug), the target date is pinned to the last day
   * of the target month rather than drifting down on subsequent steps.
   */
  public static LocalDate addMonths(LocalDate anchor, int months, boolean preserveEndOfMonth) {
    LocalDate shifted = anchor.plusMonths(months);
    if (preserveEndOfMonth && isEndOfMonth(anchor)) {
      return shifted.withDayOfMonth(shifted.lengthOfMonth());
    }
    return shifted;
  }

  /** Convenience overload that preserves end-of-month when stepping from a month-end anchor. */
  public static LocalDate addMonthsWithEom(LocalDate anchor, int months) {
    return addMonths(anchor, months, true);
  }

  /** Adjusts {@code date} using {@code convention} and {@code calendar}. */
  public static LocalDate adjust(
      LocalDate date, RollConvention convention, HolidayCalendar calendar) {
    return convention.adjust(date, calendar);
  }
}
