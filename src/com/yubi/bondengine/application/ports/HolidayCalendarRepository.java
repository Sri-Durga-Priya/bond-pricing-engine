package com.yubi.bondengine.application.ports;

import com.yubi.bondengine.domain.dates.HolidayCalendar;
import java.util.Optional;

/** Output port for looking up business calendars by identifier. */
public interface HolidayCalendarRepository {

  /** Returns the calendar for {@code calendarId}, or empty if unknown. */
  Optional<HolidayCalendar> findById(String calendarId);
}
