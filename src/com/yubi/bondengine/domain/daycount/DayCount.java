package com.yubi.bondengine.domain.daycount;

import java.time.LocalDate;

/**
 * Strategy interface for computing year fractions between two dates.
 *
 * <p>Strategy pattern: isolates each market day-count formula behind one pure, stateless contract
 * so pricing and schedule logic remain independent of convention details.
 */
public interface DayCount {

  /** Returns the canonical identifier for this day-count convention. */
  DayCountId id();

  /**
   * Computes the year fraction from {@code start} (inclusive) to {@code end} (exclusive).
   *
   * <p>Returns {@code 0.0} when dates are equal and {@code -yearFraction(end, start)} when {@code
   * end} precedes {@code start}, keeping the contract pure and exception-free.
   */
  double yearFraction(LocalDate start, LocalDate end);
}
