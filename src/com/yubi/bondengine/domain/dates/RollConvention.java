package com.yubi.bondengine.domain.dates;

import java.time.LocalDate;

/**
 * Strategy enum for adjusting non-business dates against a {@link HolidayCalendar}.
 *
 * <p>Strategy pattern: each enum constant encapsulates one standard market date-rolling rule
 * without hardcoding weekend days.
 */
public enum RollConvention {
  FOLLOWING {
    @Override
    public LocalDate adjust(LocalDate date, HolidayCalendar calendar) {
      return shiftUntilBusinessDay(date, calendar, 1);
    }
  },
  MODIFIED_FOLLOWING {
    @Override
    public LocalDate adjust(LocalDate date, HolidayCalendar calendar) {
      LocalDate forward = shiftUntilBusinessDay(date, calendar, 1);
      // Roll backward instead if moving forward crossed into the next calendar month.
      if (forward.getMonthValue() != date.getMonthValue()) {
        return shiftUntilBusinessDay(date, calendar, -1);
      }
      return forward;
    }
  },
  PRECEDING {
    @Override
    public LocalDate adjust(LocalDate date, HolidayCalendar calendar) {
      return shiftUntilBusinessDay(date, calendar, -1);
    }
  },
  UNADJUSTED {
    @Override
    public LocalDate adjust(LocalDate date, HolidayCalendar calendar) {
      return date;
    }
  };

  private static final int MAX_ROLL_DAYS = 31;

  /** Adjusts {@code date} according to this convention and {@code calendar}. */
  public abstract LocalDate adjust(LocalDate date, HolidayCalendar calendar);

  private static LocalDate shiftUntilBusinessDay(
      LocalDate date, HolidayCalendar calendar, int stepDays) {
    LocalDate cursor = date;
    for (int i = 0; i < MAX_ROLL_DAYS; i++) {
      if (calendar.isBusinessDay(cursor)) {
        return cursor;
      }
      cursor = cursor.plusDays(stepDays);
    }
    // Defensive bound so a calendar with all 7 weekdays marked off can never spin forever.
    return cursor;
  }
}
