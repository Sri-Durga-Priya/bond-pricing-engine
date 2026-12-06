package com.yubi.bondengine.domain.model;

import com.yubi.bondengine.domain.dates.RollConvention;
import com.yubi.bondengine.domain.daycount.DayCountId;
import java.time.LocalDate;
import java.util.Locale;

/**
 * Immutable contract-terms-only canonical model for an instrument master record. Contains zero
 * market prices, yields, trade dates, or settlement lag.
 */
public record BondMaster(
    String isin,
    LocalDate issueDate,
    LocalDate maturityDate,
    double faceValue,
    CouponType couponType,
    double couponRate,
    int frequency,
    DayCountId dayCount,
    RollConvention rollConvention,
    String calendarId,
    StubType stubType,
    String currency,
    String discountCurveId,
    String spreadCurveId) {

  public BondMaster {
    isin = isin == null ? "" : isin.trim().toUpperCase(Locale.ROOT);
    currency =
        (currency == null || currency.isBlank()) ? "INR" : currency.trim().toUpperCase(Locale.ROOT);
    calendarId = calendarId == null ? "" : calendarId.trim();
    discountCurveId =
        (discountCurveId == null || discountCurveId.isBlank()) ? null : discountCurveId.trim();
    spreadCurveId =
        (spreadCurveId == null || spreadCurveId.isBlank()) ? null : spreadCurveId.trim();
  }

  /** Adapts contract terms into the core domain {@link Bond} without altering pricing code. */
  public Bond toBond() {
    return Bond.builder()
        .isin(isin)
        .issueDate(issueDate)
        .maturityDate(maturityDate)
        .faceValue(faceValue)
        .couponType(couponType)
        .couponRate(couponRate)
        .frequency(frequency)
        .dayCount(dayCount)
        .rollConvention(rollConvention)
        .calendarId(calendarId)
        .stubType(stubType)
        .currency(currency)
        .discountCurveId(discountCurveId)
        .spreadCurveId(spreadCurveId)
        .build();
  }
}
