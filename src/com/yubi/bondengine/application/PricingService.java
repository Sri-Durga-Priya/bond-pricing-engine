package com.yubi.bondengine.application;

import com.yubi.bondengine.application.ports.HolidayCalendarRepository;
import com.yubi.bondengine.application.ports.SpreadCurveRepository;
import com.yubi.bondengine.application.ports.YieldCurveRepository;
import com.yubi.bondengine.domain.curve.SpreadCurve;
import com.yubi.bondengine.domain.curve.YieldCurve;
import com.yubi.bondengine.domain.dates.HolidayCalendar;
import com.yubi.bondengine.domain.model.Bond;
import com.yubi.bondengine.domain.model.ErrorCode;
import com.yubi.bondengine.domain.model.PriceResult;
import com.yubi.bondengine.domain.model.QuoteType;
import com.yubi.bondengine.domain.pricing.Pricer;
import com.yubi.bondengine.domain.validation.BondValidator;
import com.yubi.bondengine.domain.validation.RawBondInput;
import java.time.LocalDate;

/**
 * Application-layer pricing facade coordinating calendar/curve lookup, validation, and valuation.
 *
 * <p>Facade pattern: provides a single exception-safe entry point where every failure (including
 * unexpected runtime errors) is converted into {@link PriceResult.Err}.
 */
public final class PricingService {

  public static final int DEFAULT_SETTLEMENT_LAG = 1;

  private final HolidayCalendarRepository calendarRepository;
  private final YieldCurveRepository yieldCurveRepository;
  private final SpreadCurveRepository spreadCurveRepository;
  private final BondValidator validator;
  private final Pricer pricer;

  public PricingService(HolidayCalendarRepository calendarRepository) {
    this(calendarRepository, null, null, new BondValidator(), new Pricer());
  }

  public PricingService(
      HolidayCalendarRepository calendarRepository, BondValidator validator, Pricer pricer) {
    this(calendarRepository, null, null, validator, pricer);
  }

  public PricingService(
      HolidayCalendarRepository calendarRepository,
      YieldCurveRepository yieldCurveRepository,
      SpreadCurveRepository spreadCurveRepository,
      BondValidator validator,
      Pricer pricer) {
    this.calendarRepository = calendarRepository;
    this.yieldCurveRepository = yieldCurveRepository;
    this.spreadCurveRepository = spreadCurveRepository;
    this.validator = validator;
    this.pricer = pricer;
  }

  /** Validates and prices a raw input row using the default T+1 settlement lag. */
  public PriceResult price(RawBondInput raw, LocalDate valuationDate) {
    return price(raw, valuationDate, DEFAULT_SETTLEMENT_LAG);
  }

  /** Validates and prices a raw input row with an explicit settlement lag (business days). */
  public PriceResult price(RawBondInput raw, LocalDate valuationDate, int settlementLag) {
    try {
      if (raw == null || valuationDate == null) {
        return new PriceResult.Err(ErrorCode.MISSING_FIELD, "input and valuationDate required");
      }
      HolidayCalendar calendar = resolveCalendar(raw.calendarId());
      BondValidator.Result validated =
          validator.validate(raw, valuationDate, settlementLag, calendar);
      if (validated instanceof BondValidator.Result.Invalid invalid) {
        return new PriceResult.Err(invalid.errorCode(), invalid.detail());
      }
      BondValidator.Result.Valid valid = (BondValidator.Result.Valid) validated;
      return priceValidated(
          valid.bond(),
          valid.settlementDate(),
          valid.calendar(),
          valid.quoteType(),
          valid.quoteValue());
    } catch (RuntimeException ex) {
      return new PriceResult.Err(
          ErrorCode.INTERNAL_ERROR, ex.getClass().getSimpleName() + ": " + ex.getMessage());
    }
  }

  /** Prices an already-constructed {@link Bond} safely, never throwing. */
  public PriceResult price(
      Bond bond,
      LocalDate valuationDate,
      int settlementLag,
      QuoteType quoteType,
      double quoteValue) {
    try {
      if (bond == null || valuationDate == null || quoteType == null) {
        return new PriceResult.Err(
            ErrorCode.MISSING_FIELD, "bond, valuationDate, and quoteType required");
      }
      if (settlementLag < 0 || (quoteType != QuoteType.CURVE && !Double.isFinite(quoteValue))) {
        return new PriceResult.Err(ErrorCode.BAD_NUMBER, "invalid lag or quoteValue");
      }
      HolidayCalendar calendar = resolveCalendar(bond.calendarId());
      if (calendar == null) {
        return new PriceResult.Err(
            ErrorCode.UNKNOWN_CALENDAR, "unknown calendar: " + bond.calendarId());
      }
      LocalDate settle =
          BondValidator.computeSettlementDate(valuationDate, settlementLag, calendar);
      return priceValidated(bond, settle, calendar, quoteType, quoteValue);
    } catch (RuntimeException ex) {
      return new PriceResult.Err(
          ErrorCode.INTERNAL_ERROR, ex.getClass().getSimpleName() + ": " + ex.getMessage());
    }
  }

  private HolidayCalendar resolveCalendar(String calendarId) {
    if (calendarId == null || calendarId.isBlank() || calendarRepository == null) {
      return null;
    }
    return calendarRepository.findById(calendarId.trim()).orElse(null);
  }

  private PriceResult priceValidated(
      Bond bond,
      LocalDate settle,
      HolidayCalendar calendar,
      QuoteType quoteType,
      double quoteValue) {
    return switch (quoteType) {
      case YIELD -> pricer.priceFromYield(bond, settle, calendar, quoteValue);
      case CLEAN_PRICE -> pricer.priceFromCleanPrice(bond, settle, calendar, quoteValue);
      case DIRTY_PRICE -> pricer.priceFromDirtyPrice(bond, settle, calendar, quoteValue);
      case CURVE -> priceWithCurves(bond, settle, calendar);
    };
  }

  private PriceResult priceWithCurves(Bond bond, LocalDate settle, HolidayCalendar calendar) {
    if (bond.discountCurveId() == null || bond.discountCurveId().isBlank()) {
      return new PriceResult.Err(ErrorCode.INVALID_CURVE, "CURVE quote requires discountCurveId");
    }
    if (yieldCurveRepository == null) {
      return new PriceResult.Err(ErrorCode.INVALID_CURVE, "yield curve repository not configured");
    }
    YieldCurve discountCurve = yieldCurveRepository.findById(bond.discountCurveId()).orElse(null);
    if (discountCurve == null) {
      return new PriceResult.Err(
          ErrorCode.INVALID_CURVE, "unknown discount curve: " + bond.discountCurveId());
    }
    SpreadCurve spreadCurve = null;
    if (bond.spreadCurveId() != null && !bond.spreadCurveId().isBlank()) {
      if (spreadCurveRepository == null) {
        return new PriceResult.Err(
            ErrorCode.INVALID_CURVE, "spread curve repository not configured");
      }
      spreadCurve = spreadCurveRepository.findById(bond.spreadCurveId()).orElse(null);
      if (spreadCurve == null) {
        return new PriceResult.Err(
            ErrorCode.INVALID_CURVE, "unknown spread curve: " + bond.spreadCurveId());
      }
    }
    return pricer.priceFromCurve(bond, settle, calendar, discountCurve, spreadCurve);
  }
}
