package com.yubi.bondengine.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.yubi.bondengine.application.ScheduleCache;
import com.yubi.bondengine.domain.dates.HolidayCalendar;
import com.yubi.bondengine.domain.dates.RollConvention;
import com.yubi.bondengine.domain.daycount.DayCountId;
import com.yubi.bondengine.domain.model.Bond;
import com.yubi.bondengine.domain.model.CouponType;
import com.yubi.bondengine.domain.model.ErrorCode;
import com.yubi.bondengine.domain.model.StubType;
import com.yubi.bondengine.domain.schedule.ScheduleGenerator;
import com.yubi.bondengine.domain.schedule.ScheduleResult;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/** Unit tests for {@link ScheduleCache} decorator behavior and maturity checks. */
class ScheduleCacheTest {

  @Test
  void cachesSchedulesAndStillEnforcesMaturedCheck() {
    ScheduleCache cache = new ScheduleCache(new ScheduleGenerator(), 2);
    HolidayCalendar cal = HolidayCalendar.empty("NONE");

    Bond bond1 = sampleBond("INE001", LocalDate.of(2024, 1, 15), LocalDate.of(2027, 1, 15));
    Bond bond2 = sampleBond("INE002", LocalDate.of(2024, 2, 15), LocalDate.of(2028, 2, 15));
    Bond bond3 = sampleBond("INE003", LocalDate.of(2024, 3, 15), LocalDate.of(2029, 3, 15));

    assertInstanceOf(ScheduleResult.Ok.class, cache.generate(bond1, LocalDate.of(2025, 1, 1), cal));
    assertInstanceOf(ScheduleResult.Ok.class, cache.generate(bond1, LocalDate.of(2025, 6, 1), cal));
    assertEquals(1L, cache.misses());
    assertEquals(1L, cache.hits());

    // Cached bond must still return MATURED when settlementDate >= maturityDate.
    ScheduleResult matured = cache.generate(bond1, LocalDate.of(2027, 1, 15), cal);
    assertEquals(
        ErrorCode.MATURED, assertInstanceOf(ScheduleResult.Err.class, matured).errorCode());

    // Bounded capacity prevents cache size from exceeding maxEntries=2.
    cache.generate(bond2, LocalDate.of(2025, 1, 1), cal);
    cache.generate(bond3, LocalDate.of(2025, 1, 1), cal);
    assertEquals(2, cache.size());
  }

  private static Bond sampleBond(String isin, LocalDate issue, LocalDate maturity) {
    return Bond.builder()
        .isin(isin)
        .issueDate(issue)
        .maturityDate(maturity)
        .faceValue(1000.0)
        .couponType(CouponType.FIXED)
        .couponRate(0.08)
        .frequency(2)
        .dayCount(DayCountId.ACT_365_FIXED)
        .rollConvention(RollConvention.UNADJUSTED)
        .calendarId("NONE")
        .stubType(StubType.NONE)
        .build();
  }
}
