package com.yubi.bondengine.domain.schedule;

import com.yubi.bondengine.domain.dates.HolidayCalendar;
import com.yubi.bondengine.domain.model.Bond;
import java.time.LocalDate;

/** Contract for bond schedule generation, enabling decorator caching without changing callers. */
public interface ScheduleProvider {

  /** Generates or retrieves the cash-flow schedule for {@code bond} at {@code settlementDate}. */
  ScheduleResult generate(Bond bond, LocalDate settlementDate, HolidayCalendar calendar);
}
