package com.yubi.bondengine.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yubi.bondengine.adapters.out.memory.InMemoryHolidayCalendarRepository;
import com.yubi.bondengine.application.PricingService;
import com.yubi.bondengine.application.ports.HolidayCalendarRepository;
import com.yubi.bondengine.domain.dates.HolidayCalendar;
import com.yubi.bondengine.domain.model.ErrorCode;
import com.yubi.bondengine.domain.model.PriceResult;
import com.yubi.bondengine.domain.validation.RawBondInput;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Unit tests for {@link PricingService} facade covering yield, price, and exception safety. */
class PricingServiceTest {

  @Test
  void pricesYieldCleanPriceAndDirtyPriceConsistentlyWithSettlementLag() {
    InMemoryHolidayCalendarRepository repo = new InMemoryHolidayCalendarRepository();
    repo.save(
        new HolidayCalendar("IN_MUMBAI", Set.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), Set.of()));

    PricingService service = new PricingService(repo);
    LocalDate valDate = LocalDate.of(2025, 4, 14); // T+1 settle = 2025-04-15

    RawBondInput yieldRow = sampleRow("YIELD", "0.095");
    PriceResult.Ok fromYield =
        assertInstanceOf(PriceResult.Ok.class, service.price(yieldRow, valDate));

    RawBondInput cleanRow = sampleRow("CLEAN_PRICE", Double.toString(fromYield.clean()));
    PriceResult.Ok fromClean =
        assertInstanceOf(PriceResult.Ok.class, service.price(cleanRow, valDate));

    RawBondInput dirtyRow = sampleRow("DIRTY_PRICE", Double.toString(fromYield.dirty()));
    PriceResult.Ok fromDirty =
        assertInstanceOf(PriceResult.Ok.class, service.price(dirtyRow, valDate));

    assertEquals(0.095, fromClean.ytm(), 1e-10);
    assertEquals(0.095, fromDirty.ytm(), 1e-10);
    assertEquals(fromYield.dirty(), fromClean.dirty(), 1e-10);
    assertEquals(fromYield.clean(), fromDirty.clean(), 1e-10);
  }

  @Test
  void neverThrowsEvenOnUnknownCalendarImpossiblePriceOrInternalRepositoryFailure() {
    InMemoryHolidayCalendarRepository repo = new InMemoryHolidayCalendarRepository();
    repo.save(HolidayCalendar.empty("NONE"));
    PricingService service = new PricingService(repo);

    PriceResult unknownCal =
        service.price(
            new RawBondInput(
                "INE001",
                "2024-01-15",
                "2028-01-15",
                "1000",
                "FIXED",
                "0.08",
                "2",
                "ACT/365",
                "UNADJUSTED",
                "MISSING_CAL",
                "NONE",
                "INR",
                null,
                null,
                "YIELD",
                "0.08"),
            LocalDate.of(2025, 1, 15));
    assertEquals(
        ErrorCode.UNKNOWN_CALENDAR,
        assertInstanceOf(PriceResult.Err.class, unknownCal).errorCode());

    PriceResult impossible =
        service.price(
            new RawBondInput(
                "INE001",
                "2024-01-15",
                "2028-01-15",
                "1000",
                "FIXED",
                "0.08",
                "2",
                "ACT/365",
                "UNADJUSTED",
                "NONE",
                "NONE",
                "INR",
                null,
                null,
                "CLEAN_PRICE",
                "9999.0"),
            LocalDate.of(2025, 1, 15));
    assertEquals(
        ErrorCode.NO_CONVERGENCE, assertInstanceOf(PriceResult.Err.class, impossible).errorCode());

    // Simulate unexpected repository crash -> captured as INTERNAL_ERROR, never thrown.
    HolidayCalendarRepository failingRepo =
        id -> {
          throw new IllegalStateException("simulated repository failure");
        };
    PricingService failingService = new PricingService(failingRepo);
    PriceResult internalErr =
        failingService.price(sampleRow("YIELD", "0.08"), LocalDate.of(2025, 1, 15));
    PriceResult.Err err = assertInstanceOf(PriceResult.Err.class, internalErr);
    assertEquals(ErrorCode.INTERNAL_ERROR, err.errorCode());
    assertTrue(err.detail().contains("simulated repository failure"));
  }

  private static RawBondInput sampleRow(String quoteType, String quoteValue) {
    return new RawBondInput(
        "INE001A01036",
        "2024-01-15",
        "2029-01-15",
        "1000",
        "FIXED",
        "0.0825",
        "2",
        "ACT/365",
        "MODIFIED_FOLLOWING",
        "IN_MUMBAI",
        "NONE",
        "INR",
        null,
        null,
        quoteType,
        quoteValue);
  }
}
