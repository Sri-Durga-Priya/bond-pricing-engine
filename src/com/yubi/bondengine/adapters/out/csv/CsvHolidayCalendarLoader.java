package com.yubi.bondengine.adapters.out.csv;

import com.yubi.bondengine.domain.dates.HolidayCalendar;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;

/**
 * CSV adapter that loads a {@link HolidayCalendar} without leaking I/O into the domain layer.
 *
 * <p>Tolerates duplicate holiday dates, reports malformed rows with 1-based line numbers, rejects
 * unknown {@code record_type} values, and defaults weekends to {@code SATURDAY,SUNDAY} when no
 * {@code WEEKEND} rows are present.
 */
public final class CsvHolidayCalendarLoader {

  private static final CSVFormat FORMAT =
      CSVFormat.DEFAULT
          .builder()
          .setHeader()
          .setSkipHeaderRecord(true)
          .setIgnoreSurroundingSpaces(true)
          .setIgnoreEmptyLines(true)
          .setTrim(true)
          .get();

  /** Loads a calendar with {@code calendarId} from {@code csvPath}. */
  public HolidayCalendar load(String calendarId, Path csvPath) throws IOException {
    try (Reader reader = Files.newBufferedReader(csvPath, StandardCharsets.UTF_8)) {
      return parse(calendarId, reader);
    }
  }

  /** Parses a calendar from an already-open {@link Reader}. */
  public HolidayCalendar parse(String calendarId, Reader reader) throws IOException {
    Set<DayOfWeek> weekendDays = EnumSet.noneOf(DayOfWeek.class);
    Set<LocalDate> holidays = new HashSet<>();
    Set<Integer> coveredYears = new HashSet<>();

    try (CSVParser parser = FORMAT.parse(reader)) {
      for (CSVRecord record : parser) {
        long lineNo = parser.getCurrentLineNumber();
        parseRecord(record, lineNo, weekendDays, holidays, coveredYears);
      }
    }
    if (weekendDays.isEmpty()) {
      weekendDays = EnumSet.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY);
    }
    return new HolidayCalendar(calendarId, weekendDays, holidays, coveredYears);
  }

  private static void parseRecord(
      CSVRecord record,
      long lineNo,
      Set<DayOfWeek> weekendDays,
      Set<LocalDate> holidays,
      Set<Integer> coveredYears) {
    if (!record.isMapped("record_type") || !record.isMapped("value")) {
      throw new IllegalArgumentException(
          "Line " + lineNo + ": missing required columns 'record_type' and 'value'");
    }
    String type = record.get("record_type").toUpperCase(Locale.ROOT);
    String value = record.get("value");
    if (type.isEmpty() || value.isEmpty()) {
      throw new IllegalArgumentException("Line " + lineNo + ": blank record_type or value");
    }
    switch (type) {
      case "WEEKEND" -> weekendDays.add(parseDayOfWeek(value, lineNo));
      case "HOLIDAY" -> {
        LocalDate date = parseDate(value, lineNo);
        holidays.add(date);
        coveredYears.add(parseOptionalYear(record, lineNo, date.getYear()));
      }
      default ->
          throw new IllegalArgumentException(
              "Line " + lineNo + ": Unknown calendar record_type: " + type);
    }
  }

  private static DayOfWeek parseDayOfWeek(String value, long lineNo) {
    try {
      return DayOfWeek.valueOf(value.toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException ex) {
      throw new IllegalArgumentException(
          "Line " + lineNo + ": Invalid weekend day '" + value + "'", ex);
    }
  }

  private static LocalDate parseDate(String value, long lineNo) {
    try {
      return LocalDate.parse(value);
    } catch (DateTimeParseException ex) {
      throw new IllegalArgumentException(
          "Line " + lineNo + ": Invalid holiday date '" + value + "'", ex);
    }
  }

  private static int parseOptionalYear(CSVRecord record, long lineNo, int fallbackYear) {
    if (!record.isMapped("year")) {
      return fallbackYear;
    }
    String rawYear = record.get("year");
    if (rawYear == null || rawYear.isBlank()) {
      return fallbackYear;
    }
    try {
      return Integer.parseInt(rawYear);
    } catch (NumberFormatException ex) {
      throw new IllegalArgumentException("Line " + lineNo + ": Invalid year '" + rawYear + "'", ex);
    }
  }
}
