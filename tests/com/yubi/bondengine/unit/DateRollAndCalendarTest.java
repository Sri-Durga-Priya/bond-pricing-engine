package com.yubi.bondengine.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yubi.bondengine.adapters.out.csv.CsvHolidayCalendarLoader;
import com.yubi.bondengine.adapters.out.memory.InMemoryHolidayCalendarRepository;
import com.yubi.bondengine.domain.dates.DateRoll;
import com.yubi.bondengine.domain.dates.HolidayCalendar;
import com.yubi.bondengine.domain.dates.RollConvention;
import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Unit tests for month-add EOM arithmetic, {@link RollConvention}, and CSV calendar loading. */
class DateRollAndCalendarTest {

  @Test
  void monthAddHandlesEndOfMonthAndFebruaryEdgeCases() {
    // 31 Jan + 1M: clamps to Feb 28 (non-leap) and Feb 29 (leap).
    assertEquals(
        LocalDate.of(2023, 2, 28), DateRoll.addMonthsWithEom(LocalDate.of(2023, 1, 31), 1));
    assertEquals(
        LocalDate.of(2024, 2, 29), DateRoll.addMonthsWithEom(LocalDate.of(2024, 1, 31), 1));

    // 30 Aug + 6M ending in Feb: day 30 is not Aug EOM (Aug has 31), clamps to 29/28.
    assertEquals(
        LocalDate.of(2024, 2, 29), DateRoll.addMonthsWithEom(LocalDate.of(2023, 8, 30), 6));
    assertEquals(
        LocalDate.of(2025, 2, 28), DateRoll.addMonthsWithEom(LocalDate.of(2024, 8, 30), 6));

    // 29 Feb + 12M -> 28 Feb next year; +48M -> 29 Feb next leap year.
    assertEquals(
        LocalDate.of(2025, 2, 28), DateRoll.addMonthsWithEom(LocalDate.of(2024, 2, 29), 12));
    assertEquals(
        LocalDate.of(2028, 2, 29), DateRoll.addMonthsWithEom(LocalDate.of(2024, 2, 29), 48));

    // Backward semi-annual generation from 28 Feb 2025 maturity (anchor is Feb EOM).
    LocalDate maturity = LocalDate.of(2025, 2, 28);
    List<LocalDate> backward =
        List.of(
            DateRoll.addMonthsWithEom(maturity, -6),
            DateRoll.addMonthsWithEom(maturity, -12),
            DateRoll.addMonthsWithEom(maturity, -18),
            DateRoll.addMonthsWithEom(maturity, -24));
    assertEquals(
        List.of(
            LocalDate.of(2024, 8, 31),
            LocalDate.of(2024, 2, 29),
            LocalDate.of(2023, 8, 31),
            LocalDate.of(2023, 2, 28)),
        backward);
  }

  @Test
  void weekdayHolidayRollsUnderFollowingModifiedFollowingAndPreceding() {
    // 2026-01-30 is Friday; mark Friday 2026-01-30 as a weekday holiday.
    // FOLLOWING crosses month boundary to Mon 2026-02-02, so MODIFIED_FOLLOWING rolls to Thu 29.
    HolidayCalendar cal =
        new HolidayCalendar(
            "TEST",
            Set.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY),
            Set.of(LocalDate.of(2026, 1, 30)));

    LocalDate friJan30 = LocalDate.of(2026, 1, 30);
    assertEquals(LocalDate.of(2026, 2, 2), RollConvention.FOLLOWING.adjust(friJan30, cal));
    assertEquals(
        LocalDate.of(2026, 1, 29), RollConvention.MODIFIED_FOLLOWING.adjust(friJan30, cal));
    assertEquals(LocalDate.of(2026, 1, 29), RollConvention.PRECEDING.adjust(friJan30, cal));

    // Mid-month weekday holiday (Tue 2026-03-03 Holi): FOLLOWING -> Wed 04, MOD_FOL -> Wed 04,
    // PRECEDING -> Mon 02.
    HolidayCalendar midMonth =
        new HolidayCalendar(
            "TEST_MID",
            Set.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY),
            Set.of(LocalDate.of(2026, 3, 3)));
    LocalDate tueMar03 = LocalDate.of(2026, 3, 3);
    assertEquals(LocalDate.of(2026, 3, 4), RollConvention.FOLLOWING.adjust(tueMar03, midMonth));
    assertEquals(
        LocalDate.of(2026, 3, 4), RollConvention.MODIFIED_FOLLOWING.adjust(tueMar03, midMonth));
    assertEquals(LocalDate.of(2026, 3, 2), RollConvention.PRECEDING.adjust(tueMar03, midMonth));
  }

  @Test
  void holidayFallingOnWeekendCausesNoDoubleRoll() {
    // 2026-08-15 is Saturday. Even if also listed in holidays, FOLLOWING goes once to Mon 17.
    LocalDate satAug15 = LocalDate.of(2026, 8, 15);
    HolidayCalendar weekendOnly =
        new HolidayCalendar("WKND_ONLY", Set.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), Set.of());
    HolidayCalendar withSatHoliday =
        new HolidayCalendar("BOTH", Set.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), Set.of(satAug15));

    assertEquals(
        RollConvention.FOLLOWING.adjust(satAug15, weekendOnly),
        RollConvention.FOLLOWING.adjust(satAug15, withSatHoliday));
    assertEquals(
        LocalDate.of(2026, 8, 17), RollConvention.FOLLOWING.adjust(satAug15, withSatHoliday));
    assertEquals(
        LocalDate.of(2026, 8, 14), RollConvention.PRECEDING.adjust(satAug15, withSatHoliday));
  }

  @Test
  void holidayChainFridayPlusWeekendPlusMondayRollsToTuesday() {
    // Fri 2026-08-14 holiday + Sat 15 / Sun 16 weekend + Mon 2026-08-17 holiday -> Tue 18.
    HolidayCalendar cal =
        new HolidayCalendar(
            "CHAIN",
            Set.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY),
            Set.of(LocalDate.of(2026, 8, 14), LocalDate.of(2026, 8, 17)));

    LocalDate friAug14 = LocalDate.of(2026, 8, 14);
    assertEquals(LocalDate.of(2026, 8, 18), RollConvention.FOLLOWING.adjust(friAug14, cal));
    assertEquals(LocalDate.of(2026, 8, 13), RollConvention.PRECEDING.adjust(friAug14, cal));
  }

  @Test
  void uncoveredYearRollsOnWeekendsOnlyWithoutFailing() throws IOException {
    CsvHolidayCalendarLoader loader = new CsvHolidayCalendarLoader();
    HolidayCalendar mumbai =
        loader.load("IN_MUMBAI", Path.of("data", "sample", "holidays_IN_MUMBAI.csv"));

    assertEquals(Set.of(2024, 2025, 2026), mumbai.coveredYears());
    assertTrue(mumbai.isCovered(LocalDate.of(2026, 4, 3)));
    assertFalse(mumbai.isCovered(LocalDate.of(2028, 1, 26)));

    // 2028-01-29 is Saturday -> rolls via weekend check to Monday 2028-01-31.
    assertEquals(
        LocalDate.of(2028, 1, 31),
        RollConvention.FOLLOWING.adjust(LocalDate.of(2028, 1, 29), mumbai));
    // 2028-01-26 is Wednesday in an uncovered year -> treated as business day (weekends only).
    assertTrue(mumbai.isBusinessDay(LocalDate.of(2028, 1, 26)));
  }

  @Test
  void customWeekendDaysComeFromCalendarConfigNotHardcodedInRollLogic() {
    HolidayCalendar custom =
        new HolidayCalendar(
            "CUSTOM_FRI_SAT", Set.of(DayOfWeek.FRIDAY, DayOfWeek.SATURDAY), Set.of());

    LocalDate friday = LocalDate.of(2026, 8, 14);
    assertEquals(LocalDate.of(2026, 8, 16), RollConvention.FOLLOWING.adjust(friday, custom));
    assertTrue(custom.isBusinessDay(LocalDate.of(2026, 8, 16)));
    assertFalse(custom.isBusinessDay(friday));
  }

  @Test
  void csvLoaderToleratesDuplicatesDefaultsWeekendsAndReportsLineNumbers() throws IOException {
    CsvHolidayCalendarLoader loader = new CsvHolidayCalendarLoader();

    // Duplicate holiday and omitted WEEKEND rows -> defaults to SATURDAY + SUNDAY.
    String dupAndDefaultCsv =
        "record_type,value,description\n"
            + "HOLIDAY,2026-01-26,Republic Day\n"
            + "HOLIDAY,2026-01-26,Republic Day Duplicate\n";
    HolidayCalendar parsed = loader.parse("TEST", new StringReader(dupAndDefaultCsv));
    assertEquals(Set.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), parsed.weekendDays());
    assertEquals(Set.of(LocalDate.of(2026, 1, 26)), parsed.holidays());

    // Malformed date on line 3 reports line number.
    String badDateCsv =
        "record_type,value,description\n"
            + "HOLIDAY,2026-01-26,Republic Day\n"
            + "HOLIDAY,2026-02-30,Bad Date\n";
    IllegalArgumentException badDateEx =
        assertThrows(
            IllegalArgumentException.class,
            () -> loader.parse("TEST", new StringReader(badDateCsv)));
    assertTrue(badDateEx.getMessage().contains("Line 3"));

    // Unknown record_type on line 2 is rejected with line number.
    String unknownTypeCsv = "record_type,value,description\nSPECIAL,2026-01-26,Unknown Type\n";
    IllegalArgumentException unknownEx =
        assertThrows(
            IllegalArgumentException.class,
            () -> loader.parse("TEST", new StringReader(unknownTypeCsv)));
    assertTrue(unknownEx.getMessage().contains("Line 2"));
  }

  @Test
  void loadsMumbaiCalendarFromSampleCsvIntoRepository() throws IOException {
    CsvHolidayCalendarLoader loader = new CsvHolidayCalendarLoader();
    HolidayCalendar mumbai =
        loader.load("IN_MUMBAI", Path.of("data", "sample", "holidays_IN_MUMBAI.csv"));

    InMemoryHolidayCalendarRepository repo = new InMemoryHolidayCalendarRepository();
    repo.save(mumbai);

    HolidayCalendar loaded = repo.findById("IN_MUMBAI").orElseThrow();
    assertEquals(Set.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), loaded.weekendDays());
    assertEquals(Set.of(2024, 2025, 2026), loaded.coveredYears());
    assertFalse(loaded.isBusinessDay(LocalDate.of(2026, 1, 26))); // Republic Day
    assertFalse(loaded.isBusinessDay(LocalDate.of(2026, 8, 15))); // Weekend Saturday
    assertFalse(loaded.isBusinessDay(LocalDate.of(2026, 10, 2))); // Gandhi Jayanti
    assertTrue(loaded.isBusinessDay(LocalDate.of(2026, 10, 5))); // Regular Monday
    assertTrue(repo.findById("UNKNOWN_CAL").isEmpty());
  }
}
