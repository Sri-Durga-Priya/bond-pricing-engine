package com.yubi.bondengine.domain.daycount;

import java.time.LocalDate;

/**
 * 30E/360 (Eurobond Basis, ISDA 2006 4.16(g)).
 *
 * <p>Rule implemented:
 *
 * <ol>
 *   <li>If {@code d1 == 31}, set {@code d1 = 30}.
 *   <li>If {@code d2 == 31}, set {@code d2 = 30}.
 *   <li>No special February end-of-month adjustment is applied.
 *   <li>Year fraction = {@code ((y2 - y1) * 360 + (m2 - m1) * 30 + (d2 - d1)) / 360.0}.
 * </ol>
 */
public final class ThirtyE360 implements DayCount {

  @Override
  public DayCountId id() {
    return DayCountId.THIRTY_E_360;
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
    int d1 = start.getDayOfMonth() == 31 ? 30 : start.getDayOfMonth();
    int m1 = start.getMonthValue();
    int y1 = start.getYear();

    int d2 = end.getDayOfMonth() == 31 ? 30 : end.getDayOfMonth();
    int m2 = end.getMonthValue();
    int y2 = end.getYear();

    long days = (long) (y2 - y1) * 360L + (long) (m2 - m1) * 30L + (d2 - d1);
    return days / 360.0;
  }
}
