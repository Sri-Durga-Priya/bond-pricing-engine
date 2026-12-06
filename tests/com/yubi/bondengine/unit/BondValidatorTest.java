package com.yubi.bondengine.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.yubi.bondengine.domain.dates.HolidayCalendar;
import com.yubi.bondengine.domain.dates.RollConvention;
import com.yubi.bondengine.domain.daycount.DayCountId;
import com.yubi.bondengine.domain.model.CouponType;
import com.yubi.bondengine.domain.model.ErrorCode;
import com.yubi.bondengine.domain.model.QuoteType;
import com.yubi.bondengine.domain.model.StubType;
import com.yubi.bondengine.domain.validation.BondValidator;
import com.yubi.bondengine.domain.validation.RawBondInput;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Unit tests covering every validation rule and {@link ErrorCode} in {@link BondValidator}. */
class BondValidatorTest {

  private final BondValidator validator = new BondValidator();
  private final HolidayCalendar mumbai =
      new HolidayCalendar(
          "IN_MUMBAI",
          Set.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY),
          Set.of(LocalDate.of(2026, 1, 26)));

  @Test
  void validRawInputBuildsImmutableBondWithDefaults() {
    RawBondInput raw =
        new RawBondInput(
            "INE001A01036",
            "2024-01-15",
            "2029-01-15",
            "1000",
            "FIXED",
            "0.0825",
            "2",
            "A/365F",
            "",
            "IN_MUMBAI",
            "",
            "",
            null,
            null,
            "YIELD",
            "0.085");

    // Valuation Friday 2026-01-23 + T+1 -> skips Sat/Sun + Mon Jan 26 holiday -> Tue 2026-01-27.
    BondValidator.Result result = validator.validate(raw, LocalDate.of(2026, 1, 23), 1, mumbai);
    BondValidator.Result.Valid valid = assertInstanceOf(BondValidator.Result.Valid.class, result);

    assertEquals("INE001A01036", valid.bond().isin());
    assertEquals(DayCountId.ACT_365_FIXED, valid.bond().dayCount());
    assertEquals(RollConvention.MODIFIED_FOLLOWING, valid.bond().rollConvention());
    assertEquals(StubType.NONE, valid.bond().stubType());
    assertEquals("INR", valid.bond().currency());
    assertNull(valid.bond().discountCurveId());
    assertEquals(CouponType.FIXED, valid.bond().couponType());
    assertEquals(QuoteType.YIELD, valid.quoteType());
    assertEquals(0.085, valid.quoteValue());
    assertEquals(LocalDate.of(2026, 1, 27), valid.settlementDate());
  }

  @Test
  void rejectsEveryMalformedInputWithTypedErrorCode() {
    LocalDate valDate = LocalDate.of(2025, 6, 2);

    assertErr(ErrorCode.MISSING_FIELD, validRaw().withIsin(" ").validate(valDate, 1, mumbai));
    assertErr(ErrorCode.MISSING_FIELD, validator.validate(null, valDate, 1, mumbai));
    assertErr(
        ErrorCode.BAD_DATE, validRaw().withIssueDate("2025-02-30").validate(valDate, 1, mumbai));
    assertErr(
        ErrorCode.BAD_DATE, validRaw().withMaturityDate("not-a-date").validate(valDate, 1, mumbai));
    assertErr(ErrorCode.BAD_NUMBER, validRaw().withFaceValue("abc").validate(valDate, 1, mumbai));
    assertErr(ErrorCode.BAD_NUMBER, validRaw().withQuoteValue("NaN").validate(valDate, 1, mumbai));
    assertErr(ErrorCode.NEGATIVE_FACE, validRaw().withFaceValue("0").validate(valDate, 1, mumbai));
    assertErr(
        ErrorCode.NEGATIVE_FACE, validRaw().withFaceValue("-100").validate(valDate, 1, mumbai));
    assertErr(
        ErrorCode.NEGATIVE_COUPON, validRaw().withCouponRate("-0.01").validate(valDate, 1, mumbai));
    assertErr(
        ErrorCode.UNKNOWN_DAYCOUNT,
        validRaw().withDayCount("ACT/366").validate(valDate, 1, mumbai));
    assertErr(
        ErrorCode.UNKNOWN_FREQUENCY, validRaw().withFrequency("3").validate(valDate, 1, mumbai));
    assertErr(ErrorCode.UNKNOWN_CALENDAR, validRaw().validate(valDate, 1, null));
    assertErr(
        ErrorCode.MATURITY_BEFORE_ISSUE,
        validRaw().withMaturityDate("2024-01-15").validate(valDate, 1, mumbai));
    // T+1 from 2029-01-14 (Sunday) -> 2029-01-15 (maturity) -> MATURED.
    assertErr(ErrorCode.MATURED, validRaw().validate(LocalDate.of(2029, 1, 14), 1, mumbai));
  }

  private static void assertErr(ErrorCode expected, BondValidator.Result actual) {
    BondValidator.Result.Invalid invalid =
        assertInstanceOf(BondValidator.Result.Invalid.class, actual);
    assertEquals(expected, invalid.errorCode());
  }

  private RawInputBuilder validRaw() {
    return new RawInputBuilder();
  }

  private final class RawInputBuilder {
    private String isin = "INE001A01036";
    private String issueDate = "2024-01-15";
    private String maturityDate = "2029-01-15";
    private String faceValue = "1000";
    private String couponRate = "0.08";
    private String frequency = "2";
    private String dayCount = "ACT/365";
    private String quoteValue = "0.085";

    RawInputBuilder withIsin(String v) {
      this.isin = v;
      return this;
    }

    RawInputBuilder withIssueDate(String v) {
      this.issueDate = v;
      return this;
    }

    RawInputBuilder withMaturityDate(String v) {
      this.maturityDate = v;
      return this;
    }

    RawInputBuilder withFaceValue(String v) {
      this.faceValue = v;
      return this;
    }

    RawInputBuilder withCouponRate(String v) {
      this.couponRate = v;
      return this;
    }

    RawInputBuilder withFrequency(String v) {
      this.frequency = v;
      return this;
    }

    RawInputBuilder withDayCount(String v) {
      this.dayCount = v;
      return this;
    }

    RawInputBuilder withQuoteValue(String v) {
      this.quoteValue = v;
      return this;
    }

    BondValidator.Result validate(LocalDate valDate, int lag, HolidayCalendar cal) {
      RawBondInput raw =
          new RawBondInput(
              isin,
              issueDate,
              maturityDate,
              faceValue,
              "FIXED",
              couponRate,
              frequency,
              dayCount,
              "MODIFIED_FOLLOWING",
              "IN_MUMBAI",
              "NONE",
              "INR",
              null,
              null,
              "YIELD",
              quoteValue);
      return validator.validate(raw, valDate, lag, cal);
    }
  }
}
