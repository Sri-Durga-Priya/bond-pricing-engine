package com.yubi.bondengine.domain.validation;

import com.yubi.bondengine.domain.dates.HolidayCalendar;
import com.yubi.bondengine.domain.dates.RollConvention;
import com.yubi.bondengine.domain.daycount.DayCount;
import com.yubi.bondengine.domain.daycount.DayCountRegistry;
import com.yubi.bondengine.domain.model.Bond;
import com.yubi.bondengine.domain.model.CouponType;
import com.yubi.bondengine.domain.model.ErrorCode;
import com.yubi.bondengine.domain.model.PriceResult;
import com.yubi.bondengine.domain.model.QuoteType;
import com.yubi.bondengine.domain.model.StubType;
import com.yubi.bondengine.domain.validation.ValidationRule.ValidationState;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Validates raw bond inputs through an ordered Chain of Responsibility and produces either a typed
 * {@link Result.Valid} or {@link Result.Invalid}. Never throws.
 */
public final class BondValidator {

  private static final List<ValidationRule> DEFAULT_CHAIN =
      List.of(
          BondValidator::checkRequiredFields,
          BondValidator::parseAndCheckDates,
          BondValidator::parseAndCheckNumbers,
          BondValidator::parseAndCheckConventions,
          BondValidator::checkScheduleAndMaturity);

  private final List<ValidationRule> rules;

  public BondValidator() {
    this(DEFAULT_CHAIN);
  }

  public BondValidator(List<ValidationRule> rules) {
    this.rules = List.copyOf(rules);
  }

  /** Sealed outcome of bond validation. */
  public sealed interface Result permits Result.Valid, Result.Invalid {
    record Valid(
        Bond bond,
        LocalDate settlementDate,
        HolidayCalendar calendar,
        QuoteType quoteType,
        double quoteValue)
        implements Result {}

    record Invalid(ErrorCode errorCode, String detail) implements Result {}
  }

  /**
   * Validates {@code raw} against {@code valuationDate}, {@code settlementLag}, and {@code
   * calendar}.
   */
  public Result validate(
      RawBondInput raw, LocalDate valuationDate, int settlementLag, HolidayCalendar calendar) {
    if (raw == null || valuationDate == null) {
      return new Result.Invalid(ErrorCode.MISSING_FIELD, "input and valuationDate required");
    }
    ValidationState state = new ValidationState(raw, valuationDate, settlementLag, calendar);
    for (int i = 0; i < rules.size(); i++) {
      PriceResult.Err err = rules.get(i).validate(state);
      if (err != null) {
        return new Result.Invalid(err.errorCode(), err.detail());
      }
    }
    Bond bond = buildBond(state);
    return new Result.Valid(
        bond, state.settlementDate, calendar, state.quoteType, state.quoteValue);
  }

  /**
   * Normalizes an ISIN by trimming surrounding whitespace and uppercasing in {@link Locale#ROOT}.
   */
  public static String normalizeIsin(String raw) {
    return raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
  }

  /**
   * Parses ISO-8601 ({@code yyyy-MM-dd}), {@code dd-MMM-yyyy}, {@code dd/MM/yyyy}, or {@code
   * dd-MM-yyyy} dates strictly. Rejects ambiguous {@code dd/MM} vs {@code MM/dd} tokens explicitly.
   */
  public static LocalDate parseFlexibleDate(String raw) {
    return ValueParser.parseDate(raw, false);
  }

  /**
   * Advances {@code valuationDate} by {@code lagBusinessDays} business days on {@code calendar}.
   */
  public static LocalDate computeSettlementDate(
      LocalDate valuationDate, int lagBusinessDays, HolidayCalendar calendar) {
    if (lagBusinessDays <= 0) {
      return valuationDate;
    }
    LocalDate cursor = valuationDate;
    int remaining = lagBusinessDays;
    int guard = 0;
    while (remaining > 0 && guard < 366) {
      cursor = cursor.plusDays(1);
      if (calendar.isBusinessDay(cursor)) {
        remaining--;
      }
      guard++;
    }
    return cursor;
  }

  private static PriceResult.Err checkRequiredFields(ValidationState s) {
    RawBondInput r = s.raw;
    if (isBlankOrDash(r.isin())) return s.fail(ErrorCode.MISSING_FIELD, "missing isin");
    if (isBlankOrDash(r.issueDate())) return s.fail(ErrorCode.MISSING_FIELD, "missing issueDate");
    if (isBlankOrDash(r.maturityDate()))
      return s.fail(ErrorCode.MISSING_FIELD, "missing maturityDate");
    if (isBlankOrDash(r.faceValue())) return s.fail(ErrorCode.MISSING_FIELD, "missing faceValue");
    if (isBlankOrDash(r.couponType())) return s.fail(ErrorCode.MISSING_FIELD, "missing couponType");
    if (isBlankOrDash(r.couponRate())) return s.fail(ErrorCode.MISSING_FIELD, "missing couponRate");
    if (isBlankOrDash(r.frequency())) return s.fail(ErrorCode.MISSING_FIELD, "missing frequency");
    if (isBlankOrDash(r.dayCount())) return s.fail(ErrorCode.MISSING_FIELD, "missing dayCount");
    if (isBlankOrDash(r.calendarId())) return s.fail(ErrorCode.MISSING_FIELD, "missing calendarId");
    if (isBlankOrDash(r.quoteType())) return s.fail(ErrorCode.MISSING_FIELD, "missing quoteType");
    boolean isCurveQuote = "CURVE".equalsIgnoreCase(r.quoteType().trim());
    if (isCurveQuote && isBlankOrDash(r.discountCurveId())) {
      return s.fail(ErrorCode.INVALID_CURVE, "CURVE quote requires discountCurveId");
    }
    if (!isCurveQuote && isBlankOrDash(r.quoteValue())) {
      return s.fail(ErrorCode.MISSING_FIELD, "missing quoteValue");
    }
    return null;
  }

  private static PriceResult.Err parseAndCheckDates(ValidationState s) {
    try {
      s.issueDate = parseFlexibleDate(s.raw.issueDate());
    } catch (DateTimeParseException ex) {
      return s.fail(ErrorCode.BAD_DATE, ex.getMessage());
    }
    try {
      s.maturityDate = parseFlexibleDate(s.raw.maturityDate());
    } catch (DateTimeParseException ex) {
      return s.fail(ErrorCode.BAD_DATE, ex.getMessage());
    }
    return null;
  }

  private static PriceResult.Err parseAndCheckNumbers(ValidationState s) {
    if (s.settlementLag < 0) {
      return s.fail(ErrorCode.BAD_NUMBER, "negative settlementLag: " + s.settlementLag);
    }
    Double face = parseFiniteDouble(s.raw.faceValue(), false);
    if (face == null)
      return s.fail(
          ErrorCode.BAD_NUMBER, "invalid faceValue: " + ValueParser.snippet(s.raw.faceValue()));
    if (face <= 0.0) return s.fail(ErrorCode.NEGATIVE_FACE, "faceValue must be positive");
    s.faceValue = face;

    Double coupon = parseFiniteDouble(s.raw.couponRate(), true);
    if (coupon == null)
      return s.fail(
          ErrorCode.BAD_NUMBER, "invalid couponRate: " + ValueParser.snippet(s.raw.couponRate()));
    if (coupon < 0.0) return s.fail(ErrorCode.NEGATIVE_COUPON, "couponRate < 0");
    s.couponRate = coupon;

    String qtTrim = s.raw.quoteType().trim();
    if ("CURVE".equalsIgnoreCase(qtTrim) && isBlankOrDash(s.raw.quoteValue())) {
      s.quoteValue = 0.0;
    } else {
      boolean allowQuotePct = "YIELD".equalsIgnoreCase(qtTrim);
      Double quote = parseFiniteDouble(s.raw.quoteValue(), allowQuotePct);
      if (quote == null)
        return s.fail(
            ErrorCode.BAD_NUMBER, "invalid quoteValue: " + ValueParser.snippet(s.raw.quoteValue()));
      s.quoteValue = quote;
    }

    try {
      s.frequency = Integer.parseInt(s.raw.frequency().trim());
    } catch (NumberFormatException ex) {
      return s.fail(
          ErrorCode.BAD_NUMBER, "invalid frequency: " + ValueParser.snippet(s.raw.frequency()));
    }
    return null;
  }

  private static PriceResult.Err parseAndCheckConventions(ValidationState s) {
    Optional<DayCount> dc = DayCountRegistry.find(s.raw.dayCount());
    if (dc.isEmpty()) {
      return s.fail(ErrorCode.UNKNOWN_DAYCOUNT, "unknown dayCount: " + s.raw.dayCount());
    }
    s.dayCount = dc.get().id();

    if (!isSupportedFrequency(s.frequency)) {
      return s.fail(ErrorCode.UNKNOWN_FREQUENCY, "unsupported frequency: " + s.frequency);
    }
    if (s.calendar == null) {
      return s.fail(ErrorCode.UNKNOWN_CALENDAR, "unknown calendar: " + s.raw.calendarId());
    }

    s.couponType = parseEnum(CouponType.class, s.raw.couponType());
    if (s.couponType == null) {
      return s.fail(ErrorCode.MISSING_FIELD, "unknown couponType: " + s.raw.couponType());
    }

    s.rollConvention =
        isBlank(s.raw.rollConvention())
            ? RollConvention.MODIFIED_FOLLOWING
            : parseEnum(RollConvention.class, s.raw.rollConvention());
    if (s.rollConvention == null) {
      return s.fail(ErrorCode.MISSING_FIELD, "unknown rollConvention: " + s.raw.rollConvention());
    }

    s.stubType =
        isBlank(s.raw.stubType()) ? StubType.NONE : parseEnum(StubType.class, s.raw.stubType());
    if (s.stubType == null) {
      return s.fail(ErrorCode.MISSING_FIELD, "unknown stubType: " + s.raw.stubType());
    }

    s.quoteType = parseEnum(QuoteType.class, s.raw.quoteType());
    if (s.quoteType == null) {
      return s.fail(ErrorCode.MISSING_FIELD, "unknown quoteType: " + s.raw.quoteType());
    }
    s.currency =
        isBlank(s.raw.currency()) ? "INR" : s.raw.currency().trim().toUpperCase(Locale.ROOT);
    return null;
  }

  private static PriceResult.Err checkScheduleAndMaturity(ValidationState s) {
    if (!s.maturityDate.isAfter(s.issueDate)) {
      return s.fail(
          ErrorCode.MATURITY_BEFORE_ISSUE,
          "maturity " + s.maturityDate + " <= issue " + s.issueDate);
    }
    s.settlementDate = computeSettlementDate(s.valuationDate, s.settlementLag, s.calendar);
    if (!s.maturityDate.isAfter(s.settlementDate)) {
      return s.fail(
          ErrorCode.MATURED, "maturity " + s.maturityDate + " <= settle " + s.settlementDate);
    }
    return null;
  }

  private static Bond buildBond(ValidationState s) {
    return Bond.builder()
        .isin(normalizeIsin(s.raw.isin()))
        .issueDate(s.issueDate)
        .maturityDate(s.maturityDate)
        .faceValue(s.faceValue)
        .couponType(s.couponType)
        .couponRate(s.couponRate)
        .frequency(s.frequency)
        .dayCount(s.dayCount)
        .rollConvention(s.rollConvention)
        .calendarId(s.raw.calendarId().trim())
        .stubType(s.stubType)
        .currency(s.currency)
        .discountCurveId(blankToNull(s.raw.discountCurveId()))
        .spreadCurveId(blankToNull(s.raw.spreadCurveId()))
        .build();
  }

  private static boolean isSupportedFrequency(int frequency) {
    return frequency == 1 || frequency == 2 || frequency == 4 || frequency == 12;
  }

  private static Double parseFiniteDouble(String raw, boolean allowPercent) {
    if (raw == null) {
      return null;
    }
    String s = raw.trim();
    if (s.indexOf(',') < 0 && !s.endsWith("%")) {
      try {
        double val = Double.parseDouble(s);
        return Double.isFinite(val) ? val : null;
      } catch (NumberFormatException ex) {
        return null;
      }
    }
    ValueParser.ParsedNumber parsed = ValueParser.parseNumber(s, allowPercent);
    return parsed == null ? null : parsed.value();
  }

  private static <E extends Enum<E>> E parseEnum(Class<E> type, String raw) {
    if (isBlankOrDash(raw)) {
      return null;
    }
    try {
      return Enum.valueOf(type, raw.trim().toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException ex) {
      return null;
    }
  }

  private static boolean isBlank(String s) {
    return ValueParser.isMissingToken(s);
  }

  private static boolean isBlankOrDash(String s) {
    return ValueParser.isMissingToken(s);
  }

  private static String blankToNull(String s) {
    return isBlankOrDash(s) ? null : s.trim();
  }
}
