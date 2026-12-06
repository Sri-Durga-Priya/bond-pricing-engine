package com.yubi.bondengine.domain.validation;

import com.yubi.bondengine.domain.dates.HolidayCalendar;
import com.yubi.bondengine.domain.dates.RollConvention;
import com.yubi.bondengine.domain.daycount.DayCountId;
import com.yubi.bondengine.domain.model.CouponType;
import com.yubi.bondengine.domain.model.ErrorCode;
import com.yubi.bondengine.domain.model.PriceResult;
import com.yubi.bondengine.domain.model.QuoteType;
import com.yubi.bondengine.domain.model.StubType;
import java.time.LocalDate;

/**
 * Single link in the bond validation Chain of Responsibility.
 *
 * <p>Chain of Responsibility pattern: separates required-field, date, numeric, convention, and
 * maturity checks into small, ordered, reusable rules without throwing exceptions.
 */
public interface ValidationRule {

  /**
   * Validates and populates fields on {@code state}. Returns {@code null} to pass control to the
   * next rule in the chain, or a typed {@link PriceResult.Err} to stop immediately.
   */
  PriceResult.Err validate(ValidationState state);

  /** Mutable working state passed along the validation chain for a single bond input. */
  final class ValidationState {
    final RawBondInput raw;
    final LocalDate valuationDate;
    final int settlementLag;
    final HolidayCalendar calendar;

    LocalDate issueDate;
    LocalDate maturityDate;
    LocalDate settlementDate;
    double faceValue;
    double couponRate;
    int frequency;
    CouponType couponType;
    DayCountId dayCount;
    RollConvention rollConvention;
    StubType stubType;
    String currency;
    QuoteType quoteType;
    double quoteValue;

    ValidationState(
        RawBondInput raw, LocalDate valuationDate, int settlementLag, HolidayCalendar calendar) {
      this.raw = raw;
      this.valuationDate = valuationDate;
      this.settlementLag = settlementLag;
      this.calendar = calendar;
    }

    PriceResult.Err fail(ErrorCode code, String detail) {
      return new PriceResult.Err(code, detail);
    }
  }
}
