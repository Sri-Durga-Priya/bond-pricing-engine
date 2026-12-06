package com.yubi.bondengine.domain.validation;

import com.yubi.bondengine.domain.dates.HolidayCalendar;
import com.yubi.bondengine.domain.dates.RollConvention;
import com.yubi.bondengine.domain.daycount.DayCount;
import com.yubi.bondengine.domain.daycount.DayCountRegistry;
import com.yubi.bondengine.domain.model.BondMaster;
import com.yubi.bondengine.domain.model.CanonicalBond;
import com.yubi.bondengine.domain.model.CouponType;
import com.yubi.bondengine.domain.model.ErrorCode;
import com.yubi.bondengine.domain.model.MarketObservation;
import com.yubi.bondengine.domain.model.QuoteType;
import com.yubi.bondengine.domain.model.StubType;
import com.yubi.bondengine.domain.model.ValidationError;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoField;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Pure domain normalizer and pre-flight validator for the flexible import layer.
 *
 * <p>Collects all field-level errors and missing fields per row, validates ISO 6166 ISIN shape and
 * Luhn checksum via {@link IsinValidator}, supports ISO + {@code dd-MMM-yyyy} + {@code dd-MMM-yy}
 * dates, refuses to fabricate {@code issueDate}, {@code frequency}, or {@code dayCount} (treating
 * {@code listingDate} strictly as non-equivalent to {@code issueDate}), requires explicit {@code
 * settlementLag}, and wraps {@link BondValidator} without altering existing batch paths.
 */
public final class ImportValidator {

  private static final BigDecimal ONE_HUNDRED = BigDecimal.valueOf(100);

  private static final DateTimeFormatter DD_MMM_YYYY =
      new DateTimeFormatterBuilder()
          .parseCaseInsensitive()
          .appendPattern("d-MMM-uuuu")
          .toFormatter(Locale.ENGLISH)
          .withResolverStyle(ResolverStyle.STRICT);

  private static final DateTimeFormatter DD_MMM_YY =
      new DateTimeFormatterBuilder()
          .parseCaseInsensitive()
          .appendPattern("d-MMM-")
          .appendValueReduced(ChronoField.YEAR, 2, 2, 2000)
          .toFormatter(Locale.ENGLISH)
          .withResolverStyle(ResolverStyle.STRICT);

  /** Raw unnormalized contract-term fields extracted from CSV/JSON before validation. */
  public record RawMasterFields(
      String isin,
      String issueDate,
      String listingDate,
      String maturityDate,
      String faceValue,
      String couponType,
      String couponRate,
      String frequency,
      String dayCount,
      String rollConvention,
      String calendarId,
      String stubType,
      String currency,
      String discountCurveId,
      String spreadCurveId) {}

  /** Raw unnormalized market observation fields extracted from trade reports, quotes, or JSON. */
  public record RawObservationFields(
      String isin,
      String quoteType,
      String quoteValue,
      boolean percentUnit,
      String observationDate,
      String reportedWeightedPrice) {}

  /** Outcome of validating one {@link BondMaster} record. */
  public record MasterValidationResult(
      BondMaster master, List<String> missingFields, List<ValidationError> errors) {

    public boolean isValid() {
      return master != null && errors.isEmpty();
    }
  }

  /** Outcome of validating one {@link MarketObservation} record. */
  public record ObservationValidationResult(
      MarketObservation observation, List<String> missingFields, List<ValidationError> errors) {

    public boolean isValid() {
      return observation != null && errors.isEmpty();
    }
  }

  private final BondValidator coreValidator;

  public ImportValidator() {
    this(new BondValidator());
  }

  public ImportValidator(BondValidator coreValidator) {
    this.coreValidator = coreValidator;
  }

  /**
   * Parses ISO-8601 ({@code yyyy-MM-dd}), {@code d-MMM-uuuu} ({@code 04-Dec-2026}), or {@code
   * d-MMM-yy} ({@code 04-Dec-26}) dates strictly.
   */
  public static LocalDate parseImportDate(String raw) {
    if (raw == null) {
      throw new DateTimeParseException("null date", "", 0);
    }
    String trimmed = raw.trim();
    if (trimmed.isEmpty() || "-".equals(trimmed)) {
      throw new DateTimeParseException("blank date", trimmed, 0);
    }
    try {
      return LocalDate.parse(trimmed);
    } catch (DateTimeParseException ignored) {
      // Try 4-digit month-name format before 2-digit year format.
    }
    try {
      return LocalDate.parse(trimmed, DD_MMM_YYYY);
    } catch (DateTimeParseException ignored) {
      return LocalDate.parse(trimmed, DD_MMM_YY);
    }
  }

  /**
   * Validates contract-term fields into {@link BondMaster}, collecting all missing/invalid fields.
   */
  public MasterValidationResult validateMaster(
      int row, RawMasterFields raw, HolidayCalendar calendar) {
    Set<String> missing = new LinkedHashSet<>();
    List<ValidationError> errors = new ArrayList<>();

    if (raw == null) {
      missing.add("master");
      errors.add(
          new ValidationError(row, "master", ErrorCode.MISSING_FIELD, "missing bond master row"));
      return new MasterValidationResult(null, List.copyOf(missing), List.copyOf(errors));
    }

    String normalizedIsin = IsinValidator.normalize(raw.isin());
    Optional<ValidationError> isinErr = IsinValidator.validate(row, "isin", raw.isin());
    if (isinErr.isPresent()) {
      ValidationError err = isinErr.get();
      if (err.code() == ErrorCode.MISSING_FIELD) {
        missing.add("isin");
      }
      errors.add(err);
    }

    LocalDate issueDate = null;
    if (isBlankOrDash(raw.issueDate())) {
      missing.add("issueDate");
      String msg =
          isBlankOrDash(raw.listingDate())
              ? "missing issueDate (must not be defaulted)"
              : "missing issueDate (listingDate '"
                  + raw.listingDate().trim()
                  + "' is not equivalent to issueDate)";
      errors.add(new ValidationError(row, "issueDate", ErrorCode.MISSING_FIELD, msg));
    } else {
      try {
        issueDate = parseImportDate(raw.issueDate());
      } catch (DateTimeParseException ex) {
        errors.add(
            new ValidationError(
                row,
                "issueDate",
                ErrorCode.BAD_DATE,
                "invalid issueDate: " + raw.issueDate().trim()));
      }
    }

    LocalDate maturityDate = null;
    if (isBlankOrDash(raw.maturityDate())) {
      missing.add("maturityDate");
      errors.add(
          new ValidationError(
              row, "maturityDate", ErrorCode.MISSING_FIELD, "missing maturityDate"));
    } else {
      try {
        maturityDate = parseImportDate(raw.maturityDate());
      } catch (DateTimeParseException ex) {
        errors.add(
            new ValidationError(
                row,
                "maturityDate",
                ErrorCode.BAD_DATE,
                "invalid maturityDate: " + raw.maturityDate().trim()));
      }
    }

    if (issueDate != null && maturityDate != null && !maturityDate.isAfter(issueDate)) {
      errors.add(
          new ValidationError(
              row,
              "maturityDate",
              ErrorCode.MATURITY_BEFORE_ISSUE,
              "maturityDate " + maturityDate + " <= issueDate " + issueDate));
    }

    Double faceValue = null;
    if (isBlankOrDash(raw.faceValue())) {
      missing.add("faceValue");
      errors.add(
          new ValidationError(row, "faceValue", ErrorCode.MISSING_FIELD, "missing faceValue"));
    } else {
      faceValue = parseFiniteDouble(raw.faceValue());
      if (faceValue == null) {
        errors.add(
            new ValidationError(
                row, "faceValue", ErrorCode.BAD_NUMBER, "invalid faceValue: " + raw.faceValue()));
      } else if (faceValue <= 0.0) {
        errors.add(
            new ValidationError(
                row, "faceValue", ErrorCode.NEGATIVE_FACE, "faceValue must be positive"));
      }
    }

    CouponType couponType = null;
    if (isBlankOrDash(raw.couponType())) {
      missing.add("couponType");
      errors.add(
          new ValidationError(row, "couponType", ErrorCode.MISSING_FIELD, "missing couponType"));
    } else {
      couponType = parseEnum(CouponType.class, raw.couponType());
      if (couponType == null) {
        errors.add(
            new ValidationError(
                row,
                "couponType",
                ErrorCode.MISSING_FIELD,
                "unknown couponType: " + raw.couponType()));
      }
    }

    Double couponRate = null;
    if (isBlankOrDash(raw.couponRate())) {
      missing.add("couponRate");
      errors.add(
          new ValidationError(row, "couponRate", ErrorCode.MISSING_FIELD, "missing couponRate"));
    } else {
      couponRate = parseFiniteDouble(raw.couponRate());
      if (couponRate == null) {
        errors.add(
            new ValidationError(
                row,
                "couponRate",
                ErrorCode.BAD_NUMBER,
                "invalid couponRate: " + raw.couponRate()));
      } else if (couponRate < 0.0) {
        errors.add(
            new ValidationError(
                row, "couponRate", ErrorCode.NEGATIVE_COUPON, "couponRate must be >= 0"));
      }
    }

    Integer frequency = null;
    if (isBlankOrDash(raw.frequency())) {
      missing.add("frequency");
      errors.add(
          new ValidationError(
              row,
              "frequency",
              ErrorCode.MISSING_FIELD,
              "missing coupon frequency (must not be defaulted)"));
    } else {
      try {
        int f = Integer.parseInt(raw.frequency().trim());
        if (f == 1 || f == 2 || f == 4 || f == 12) {
          frequency = f;
        } else {
          errors.add(
              new ValidationError(
                  row,
                  "frequency",
                  ErrorCode.UNKNOWN_FREQUENCY,
                  "unsupported frequency: " + raw.frequency()));
        }
      } catch (NumberFormatException ex) {
        errors.add(
            new ValidationError(
                row, "frequency", ErrorCode.BAD_NUMBER, "invalid frequency: " + raw.frequency()));
      }
    }

    DayCount dayCount = null;
    if (isBlankOrDash(raw.dayCount())) {
      missing.add("dayCount");
      errors.add(
          new ValidationError(
              row,
              "dayCount",
              ErrorCode.MISSING_FIELD,
              "missing dayCount (must not be defaulted)"));
    } else {
      Optional<DayCount> dc = DayCountRegistry.find(raw.dayCount());
      if (dc.isEmpty()) {
        errors.add(
            new ValidationError(
                row,
                "dayCount",
                ErrorCode.UNKNOWN_DAYCOUNT,
                "unknown dayCount: " + raw.dayCount()));
      } else {
        dayCount = dc.get();
      }
    }

    RollConvention rollConvention = RollConvention.MODIFIED_FOLLOWING;
    if (!isBlankOrDash(raw.rollConvention())) {
      rollConvention = parseEnum(RollConvention.class, raw.rollConvention());
      if (rollConvention == null) {
        errors.add(
            new ValidationError(
                row,
                "rollConvention",
                ErrorCode.MISSING_FIELD,
                "unknown rollConvention: " + raw.rollConvention()));
      }
    }

    StubType stubType = StubType.NONE;
    if (!isBlankOrDash(raw.stubType())) {
      stubType = parseEnum(StubType.class, raw.stubType());
      if (stubType == null) {
        errors.add(
            new ValidationError(
                row, "stubType", ErrorCode.MISSING_FIELD, "unknown stubType: " + raw.stubType()));
      }
    }

    if (isBlankOrDash(raw.calendarId())) {
      missing.add("calendarId");
      errors.add(
          new ValidationError(row, "calendarId", ErrorCode.MISSING_FIELD, "missing calendarId"));
    } else if (calendar == null
        || !raw.calendarId().trim().equalsIgnoreCase(calendar.calendarId())) {
      errors.add(
          new ValidationError(
              row,
              "calendarId",
              ErrorCode.UNKNOWN_CALENDAR,
              "unknown calendar: " + raw.calendarId()));
    }

    if (!errors.isEmpty()) {
      return new MasterValidationResult(null, List.copyOf(missing), List.copyOf(errors));
    }

    BondMaster master =
        new BondMaster(
            normalizedIsin,
            issueDate,
            maturityDate,
            faceValue,
            couponType,
            couponRate,
            frequency,
            dayCount.id(),
            rollConvention,
            raw.calendarId().trim(),
            stubType,
            raw.currency(),
            raw.discountCurveId(),
            raw.spreadCurveId());
    return new MasterValidationResult(master, List.of(), List.of());
  }

  /** Validates one market observation (price/yield/date only) into {@link MarketObservation}. */
  public ObservationValidationResult validateObservation(int row, RawObservationFields raw) {
    Set<String> missing = new LinkedHashSet<>();
    List<ValidationError> errors = new ArrayList<>();

    if (raw == null) {
      missing.add("observation");
      errors.add(
          new ValidationError(
              row, "observation", ErrorCode.MISSING_FIELD, "missing market observation"));
      return new ObservationValidationResult(null, List.copyOf(missing), List.copyOf(errors));
    }

    String normalizedIsin = IsinValidator.normalize(raw.isin());
    Optional<ValidationError> isinErr = IsinValidator.validate(row, "isin", raw.isin());
    if (isinErr.isPresent()) {
      ValidationError err = isinErr.get();
      if (err.code() == ErrorCode.MISSING_FIELD) {
        missing.add("isin");
      }
      errors.add(err);
    }

    QuoteType quoteType = null;
    if (isBlankOrDash(raw.quoteType())) {
      missing.add("quoteType");
      errors.add(
          new ValidationError(row, "quoteType", ErrorCode.MISSING_FIELD, "missing quoteType"));
    } else {
      quoteType = parseEnum(QuoteType.class, raw.quoteType());
      if (quoteType == null) {
        errors.add(
            new ValidationError(
                row,
                "quoteType",
                ErrorCode.MISSING_FIELD,
                "unknown quoteType: " + raw.quoteType()));
      }
    }

    Double convertedQuote = 0.0;
    if (quoteType != QuoteType.CURVE) {
      if (isBlankOrDash(raw.quoteValue())) {
        missing.add("quoteValue");
        errors.add(
            new ValidationError(
                row, "quoteValue", ErrorCode.MISSING_FIELD, "missing or '-' quoteValue"));
      } else {
        convertedQuote = parseConvertedNumber(raw.quoteValue(), raw.percentUnit());
        if (convertedQuote == null) {
          errors.add(
              new ValidationError(
                  row,
                  "quoteValue",
                  ErrorCode.BAD_NUMBER,
                  "invalid numeric quoteValue: " + raw.quoteValue()));
        }
      }
    }

    LocalDate obsDate = null;
    if (!isBlankOrDash(raw.observationDate())) {
      try {
        obsDate = parseImportDate(raw.observationDate());
      } catch (DateTimeParseException ex) {
        errors.add(
            new ValidationError(
                row,
                "observationDate",
                ErrorCode.BAD_DATE,
                "invalid observation/trade date: " + raw.observationDate()));
      }
    }

    Double reportedWeightedPrice = null;
    if (!isBlankOrDash(raw.reportedWeightedPrice())) {
      reportedWeightedPrice = parseFiniteDouble(raw.reportedWeightedPrice());
      if (reportedWeightedPrice == null) {
        errors.add(
            new ValidationError(
                row,
                "reportedWeightedPrice",
                ErrorCode.BAD_NUMBER,
                "invalid reportedWeightedPrice: " + raw.reportedWeightedPrice()));
      }
    }

    if (!errors.isEmpty()) {
      return new ObservationValidationResult(null, List.copyOf(missing), List.copyOf(errors));
    }

    String unit =
        raw.percentUnit()
            ? "PERCENT"
            : (quoteType == QuoteType.CLEAN_PRICE || quoteType == QuoteType.DIRTY_PRICE
                ? "PRICE_PER_100"
                : "DECIMAL");
    MarketObservation obs =
        new MarketObservation(
            normalizedIsin, quoteType, convertedQuote, unit, obsDate, reportedWeightedPrice, row);
    return new ObservationValidationResult(obs, List.of(), List.of());
  }

  /**
   * Produces a {@link CanonicalBond} by combining validated {@link BondMaster} and {@link
   * MarketObservation}, requiring explicit {@code settlementLag} and wrapping {@link BondValidator}
   * for final settlement/maturity/schedule verification.
   */
  public CanonicalBond assembleAndValidate(
      int row,
      MasterValidationResult masterResult,
      ObservationValidationResult obsResult,
      LocalDate fallbackValuationDate,
      boolean overrideValuationDate,
      Integer settlementLag,
      HolidayCalendar calendar) {
    Set<String> missing = new LinkedHashSet<>();
    List<ValidationError> errors = new ArrayList<>();

    if (masterResult == null || !masterResult.isValid()) {
      if (masterResult != null) {
        missing.addAll(masterResult.missingFields());
        errors.addAll(masterResult.errors());
      } else {
        missing.add("master");
        errors.add(
            new ValidationError(row, "master", ErrorCode.MISSING_FIELD, "missing bond master"));
      }
    }

    if (obsResult == null || !obsResult.isValid()) {
      if (obsResult != null) {
        missing.addAll(obsResult.missingFields());
        errors.addAll(obsResult.errors());
      } else {
        missing.add("observation");
        errors.add(
            new ValidationError(
                row, "observation", ErrorCode.MISSING_FIELD, "missing market observation"));
      }
    }

    if (settlementLag == null) {
      missing.add("settlementLag");
      errors.add(
          new ValidationError(
              row,
              "settlementLag",
              ErrorCode.MISSING_FIELD,
              "explicit settlementLag is required (never inferred from file)"));
    } else if (settlementLag < 0) {
      errors.add(
          new ValidationError(
              row,
              "settlementLag",
              ErrorCode.BAD_NUMBER,
              "settlementLag must be >= 0, got " + settlementLag));
    }

    LocalDate effectiveValDate =
        overrideValuationDate
            ? fallbackValuationDate
            : (obsResult != null
                    && obsResult.observation() != null
                    && obsResult.observation().observationDate() != null
                ? obsResult.observation().observationDate()
                : fallbackValuationDate);
    if (effectiveValDate == null) {
      missing.add("valuationDate");
      errors.add(
          new ValidationError(
              row, "valuationDate", ErrorCode.MISSING_FIELD, "missing valuationDate"));
    }

    BondMaster validMaster = masterResult != null ? masterResult.master() : null;
    MarketObservation validObs = obsResult != null ? obsResult.observation() : null;
    if (!errors.isEmpty()) {
      return new CanonicalBond(
          row,
          validMaster,
          validObs,
          effectiveValDate,
          settlementLag,
          false,
          List.copyOf(missing),
          List.copyOf(errors));
    }

    // Wrap existing BondValidator cleanly without modifying BondValidator or core batch paths.
    RawBondInput canonicalRaw =
        new RawBondInput(
            validMaster.isin(),
            validMaster.issueDate().toString(),
            validMaster.maturityDate().toString(),
            Double.toString(validMaster.faceValue()),
            validMaster.couponType().name(),
            Double.toString(validMaster.couponRate()),
            Integer.toString(validMaster.frequency()),
            validMaster.dayCount().name(),
            validMaster.rollConvention().name(),
            validMaster.calendarId(),
            validMaster.stubType().name(),
            validMaster.currency(),
            validMaster.discountCurveId(),
            validMaster.spreadCurveId(),
            validObs.quoteType().name(),
            Double.toString(validObs.quoteValue()));

    BondValidator.Result coreResult =
        coreValidator.validate(canonicalRaw, effectiveValDate, settlementLag, calendar);
    if (coreResult instanceof BondValidator.Result.Invalid inv) {
      return new CanonicalBond(
          row,
          validMaster,
          validObs,
          effectiveValDate,
          settlementLag,
          false,
          List.of(),
          List.of(
              new ValidationError(
                  row, fieldForErrorCode(inv.errorCode()), inv.errorCode(), inv.detail())));
    }

    return new CanonicalBond(
        row, validMaster, validObs, effectiveValDate, settlementLag, true, List.of(), List.of());
  }

  private static String fieldForErrorCode(ErrorCode code) {
    return switch (code) {
      case MATURED, MATURITY_BEFORE_ISSUE -> "maturityDate";
      case INVALID_CURVE -> "discountCurveId";
      case UNKNOWN_DAYCOUNT -> "dayCount";
      case UNKNOWN_FREQUENCY -> "frequency";
      case UNKNOWN_CALENDAR -> "calendarId";
      default -> "bond";
    };
  }

  private static Double parseConvertedNumber(String raw, boolean percentUnit) {
    try {
      BigDecimal bd = new BigDecimal(raw.trim());
      BigDecimal normalized = percentUnit ? bd.divide(ONE_HUNDRED) : bd;
      double val = normalized.doubleValue();
      return Double.isFinite(val) ? val : null;
    } catch (NumberFormatException ex) {
      return null;
    }
  }

  private static Double parseFiniteDouble(String raw) {
    try {
      double val = Double.parseDouble(raw.trim());
      return Double.isFinite(val) ? val : null;
    } catch (NumberFormatException ex) {
      return null;
    }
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

  private static boolean isBlankOrDash(String s) {
    if (s == null) {
      return true;
    }
    String trimmed = s.trim();
    return trimmed.isEmpty() || "-".equals(trimmed);
  }
}
