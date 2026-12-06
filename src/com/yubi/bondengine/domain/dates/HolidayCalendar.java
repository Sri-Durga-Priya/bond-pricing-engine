package com.yubi.bondengine.domain.dates;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Set;

/**
 * Pure immutable business calendar holding non-working weekends, verified holiday dates, and the
 * set of calendar years with verified holiday coverage.
 *
 * <p>Weekend days are supplied by calendar data/configuration rather than hardcoded in roll logic.
 * Dates outside {@link #coveredYears()} are not treated as errors; rolling falls back cleanly to
 * weekend-only checks.
 */
public final class HolidayCalendar {

  private final String calendarId;
  private final Set<DayOfWeek> weekendDays;
  private final Set<LocalDate> holidays;
  private final Set<Integer> coveredYears;

  /** Creates a calendar whose covered years are inferred from the supplied holiday dates. */
  public HolidayCalendar(String calendarId, Set<DayOfWeek> weekendDays, Set<LocalDate> holidays) {
    this(calendarId, weekendDays, holidays, deriveYears(holidays));
  }

  /** Creates an immutable calendar with explicit weekend days, holidays, and covered years. */
  public HolidayCalendar(
      String calendarId,
      Set<DayOfWeek> weekendDays,
      Set<LocalDate> holidays,
      Set<Integer> coveredYears) {
    if (calendarId == null || calendarId.isBlank()) {
      throw new IllegalArgumentException("calendarId must not be blank");
    }
    this.calendarId = calendarId;
    this.weekendDays =
        weekendDays == null || weekendDays.isEmpty()
            ? Set.of()
            : Set.copyOf(EnumSet.copyOf(weekendDays));
    this.holidays = holidays == null ? Set.of() : Set.copyOf(holidays);
    this.coveredYears = coveredYears == null ? Set.of() : Set.copyOf(coveredYears);
  }

  /** Returns a calendar with no weekends, no holidays, and no covered years. */
  public static HolidayCalendar empty(String calendarId) {
    return new HolidayCalendar(calendarId, Set.of(), Set.of(), Set.of());
  }

  public String calendarId() {
    return calendarId;
  }

  public Set<DayOfWeek> weekendDays() {
    return weekendDays;
  }

  public Set<LocalDate> holidays() {
    return holidays;
  }

  /** Returns the unmodifiable set of years that have verified holiday data in this calendar. */
  public Set<Integer> coveredYears() {
    return coveredYears;
  }

  /** Returns {@code true} when {@code date} falls inside a covered holiday year. */
  public boolean isCovered(LocalDate date) {
    return date != null && coveredYears.contains(date.getYear());
  }

  public boolean isWeekend(LocalDate date) {
    return weekendDays.contains(date.getDayOfWeek());
  }

  public boolean isHoliday(LocalDate date) {
    return holidays.contains(date);
  }

  public boolean isBusinessDay(LocalDate date) {
    return !isWeekend(date) && !isHoliday(date);
  }

  private static Set<Integer> deriveYears(Set<LocalDate> holidays) {
    if (holidays == null || holidays.isEmpty()) {
      return Set.of();
    }
    Set<Integer> years = new HashSet<>();
    for (LocalDate holiday : holidays) {
      years.add(holiday.getYear());
    }
    return years;
  }
}
