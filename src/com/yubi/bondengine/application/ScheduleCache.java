package com.yubi.bondengine.application;

import com.yubi.bondengine.domain.dates.HolidayCalendar;
import com.yubi.bondengine.domain.dates.RollConvention;
import com.yubi.bondengine.domain.daycount.DayCountId;
import com.yubi.bondengine.domain.model.Bond;
import com.yubi.bondengine.domain.model.CashFlow;
import com.yubi.bondengine.domain.model.CouponType;
import com.yubi.bondengine.domain.model.ErrorCode;
import com.yubi.bondengine.domain.model.StubType;
import com.yubi.bondengine.domain.schedule.ScheduleProvider;
import com.yubi.bondengine.domain.schedule.ScheduleResult;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe Decorator/Cache wrapping a {@link ScheduleProvider}.
 *
 * <p>Decorator pattern: caches immutable cash-flow schedules keyed by schedule-defining term-sheet
 * attributes so identical bond structures reuse schedules across large batches without mutating or
 * leaking state. Bounded to {@code maxEntries} to keep memory strictly bounded on 1M-bond runs.
 */
public final class ScheduleCache implements ScheduleProvider {

  // 4,096 schedules (~10-15 MB worst-case even for monthly 15Y bonds) keeps heap bounded in 256 MB.
  public static final int DEFAULT_MAX_ENTRIES = 4_096;

  private final ScheduleProvider delegate;
  private final int maxEntries;
  private final ConcurrentHashMap<ScheduleKey, List<CashFlow>> cache = new ConcurrentHashMap<>();
  private final AtomicInteger approxSize = new AtomicInteger();
  private final AtomicLong hits = new AtomicLong();
  private final AtomicLong misses = new AtomicLong();

  public ScheduleCache(ScheduleProvider delegate) {
    this(delegate, DEFAULT_MAX_ENTRIES);
  }

  public ScheduleCache(ScheduleProvider delegate, int maxEntries) {
    this.delegate = delegate;
    this.maxEntries = Math.max(0, maxEntries);
  }

  @Override
  public ScheduleResult generate(Bond bond, LocalDate settlementDate, HolidayCalendar calendar) {
    if (bond == null || settlementDate == null || calendar == null) {
      return delegate.generate(bond, settlementDate, calendar);
    }
    // Always enforce maturity vs settlementDate before returning any cached schedule.
    if (bond.maturityDate() != null && !bond.maturityDate().isAfter(settlementDate)) {
      return new ScheduleResult.Err(
          ErrorCode.MATURED, "maturity " + bond.maturityDate() + " <= settle " + settlementDate);
    }

    ScheduleKey key = ScheduleKey.from(bond, calendar.calendarId());
    if (key == null) {
      return delegate.generate(bond, settlementDate, calendar);
    }

    List<CashFlow> cached = cache.get(key);
    if (cached != null) {
      hits.incrementAndGet();
      return new ScheduleResult.Ok(cached);
    }

    misses.incrementAndGet();
    ScheduleResult generated = delegate.generate(bond, settlementDate, calendar);
    if (generated instanceof ScheduleResult.Ok ok && approxSize.get() < maxEntries) {
      if (cache.putIfAbsent(key, ok.cashFlows()) == null) {
        approxSize.incrementAndGet();
      }
    }
    return generated;
  }

  public long hits() {
    return hits.get();
  }

  public long misses() {
    return misses.get();
  }

  public int size() {
    return cache.size();
  }

  private record ScheduleKey(
      LocalDate issueDate,
      LocalDate maturityDate,
      CouponType couponType,
      double couponRate,
      int frequency,
      DayCountId dayCount,
      RollConvention rollConvention,
      String calendarId,
      StubType stubType) {

    static ScheduleKey from(Bond b, String calId) {
      if (b.issueDate() == null
          || b.maturityDate() == null
          || b.couponType() == null
          || b.dayCount() == null
          || b.rollConvention() == null
          || b.stubType() == null) {
        return null;
      }
      return new ScheduleKey(
          b.issueDate(),
          b.maturityDate(),
          b.couponType(),
          b.couponRate(),
          b.frequency(),
          b.dayCount(),
          b.rollConvention(),
          calId,
          b.stubType());
    }
  }
}
