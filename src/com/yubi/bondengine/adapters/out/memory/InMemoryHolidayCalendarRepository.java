package com.yubi.bondengine.adapters.out.memory;

import com.yubi.bondengine.application.ports.HolidayCalendarRepository;
import com.yubi.bondengine.domain.dates.HolidayCalendar;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory repository storing {@link HolidayCalendar} instances keyed by calendar ID.
 *
 * <p>Repository pattern: isolates calendar lookup from CSV/file storage behind {@link
 * HolidayCalendarRepository}.
 */
public final class InMemoryHolidayCalendarRepository implements HolidayCalendarRepository {

  private final Map<String, HolidayCalendar> calendars = new ConcurrentHashMap<>();

  /** Registers or replaces a calendar by its {@code calendarId}. */
  public void save(HolidayCalendar calendar) {
    calendars.put(calendar.calendarId(), calendar);
  }

  @Override
  public Optional<HolidayCalendar> findById(String calendarId) {
    if (calendarId == null) {
      return Optional.empty();
    }
    return Optional.ofNullable(calendars.get(calendarId));
  }
}
