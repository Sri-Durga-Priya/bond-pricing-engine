package com.yubi.bondengine.domain.daycount;

import java.time.LocalDate;

/**
 * 30/360 US (ISDA 2006 4.16(f) / SIA Bond Basis with February end-of-month rule).
 *
 * <p>Rule implemented:
 *
 * <ol>
 *   <li>If both {@code start} and {@code end} are the last day of February, set {@code d2 = 30}.
 *   <li>If {@code start} is the last day of February, set {@code d1 = 30}.
 *   <li>If {@code d2 == 31} and ({@code d1 == 30} or {@code d1 == 31}), set {@code d2 = 30}.
 *   <li>If {@code d1 == 31}, set {@code d1 = 30}.
 *   <li>Year fraction = {@code ((y2 - y1) * 360 + (m2 - m1) * 30 + (d2 - d1)) / 360.0}.
 * </ol>
 */
public final class Thirty360Us implements DayCount {

  @Override
  public DayCountId id() {
    return DayCountId.THIRTY_360_US;
  }

  @Override
  public double yearFraction(LocalDate start, LocalDate end) {
    if (start.equals(end)) {
      return 0.0;
    }
    if (end.isBefore(start)) {
      return -computeForward(end, start);
    }
    return computeForward(start, end);
  }

  private static double computeForward(LocalDate start, LocalDate end) {
    int d1 = start.getDayOfMonth();
    int m1 = start.getMonthValue();
    int y1 = start.getYear();

    int d2 = end.getDayOfMonth();
    int m2 = end.getMonthValue();
    int y2 = end.getYear();

    boolean startLastFeb = (m1 == 2) && (d1 == start.lengthOfMonth());
    boolean endLastFeb = (m2 == 2) && (d2 == end.lengthOfMonth());

    // Apply ISDA 4.16(f) February EOM adjustments before day-31 clamping.
    if (startLastFeb && endLastFeb) {
      d2 = 30;
    }
    if (startLastFeb) {
      d1 = 30;
    }
    if (d2 == 31 && (d1 == 30 || d1 == 31)) {
      d2 = 30;
    }
    if (d1 == 31) {
      d1 = 30;
    }

    long days = (long) (y2 - y1) * 360L + (long) (m2 - m1) * 30L + (d2 - d1);
    return days / 360.0;
  }
}
