package com.yubi.bondengine.domain.model;

import com.yubi.bondengine.domain.dates.RollConvention;
import com.yubi.bondengine.domain.daycount.DayCountId;
import java.time.LocalDate;

/**
 * Immutable bond term-sheet model.
 *
 * <p>Builder pattern: constructs an immutable bond with 14 fields cleanly and safely while keeping
 * optional curve identifiers nullable and currency defaulting to {@code "INR"}.
 */
public final class Bond {

  private final String isin;
  private final LocalDate issueDate;
  private final LocalDate maturityDate;
  private final double faceValue;
  private final CouponType couponType;
  private final double couponRate;
  private final int frequency;
  private final DayCountId dayCount;
  private final RollConvention rollConvention;
  private final String calendarId;
  private final StubType stubType;
  private final String currency;
  private final String discountCurveId;
  private final String spreadCurveId;

  private Bond(Builder builder) {
    this.isin = builder.isin;
    this.issueDate = builder.issueDate;
    this.maturityDate = builder.maturityDate;
    this.faceValue = builder.faceValue;
    this.couponType = builder.couponType;
    this.couponRate = builder.couponRate;
    this.frequency = builder.frequency;
    this.dayCount = builder.dayCount;
    this.rollConvention = builder.rollConvention;
    this.calendarId = builder.calendarId;
    this.stubType = builder.stubType;
    this.currency = builder.currency;
    this.discountCurveId = builder.discountCurveId;
    this.spreadCurveId = builder.spreadCurveId;
  }

  public static Builder builder() {
    return new Builder();
  }

  public String isin() {
    return isin;
  }

  public LocalDate issueDate() {
    return issueDate;
  }

  public LocalDate maturityDate() {
    return maturityDate;
  }

  public double faceValue() {
    return faceValue;
  }

  public CouponType couponType() {
    return couponType;
  }

  public double couponRate() {
    return couponRate;
  }

  public int frequency() {
    return frequency;
  }

  public DayCountId dayCount() {
    return dayCount;
  }

  public RollConvention rollConvention() {
    return rollConvention;
  }

  public String calendarId() {
    return calendarId;
  }

  public StubType stubType() {
    return stubType;
  }

  public String currency() {
    return currency;
  }

  public String discountCurveId() {
    return discountCurveId;
  }

  public String spreadCurveId() {
    return spreadCurveId;
  }

  /** Fluent builder for {@link Bond}. */
  public static final class Builder {
    private String isin;
    private LocalDate issueDate;
    private LocalDate maturityDate;
    private double faceValue = 100.0;
    private CouponType couponType = CouponType.FIXED;
    private double couponRate;
    private int frequency = 2;
    private DayCountId dayCount = DayCountId.ACT_365_FIXED;
    private RollConvention rollConvention = RollConvention.MODIFIED_FOLLOWING;
    private String calendarId = "IN_MUMBAI";
    private StubType stubType = StubType.NONE;
    private String currency = "INR";
    private String discountCurveId;
    private String spreadCurveId;

    public Builder isin(String isin) {
      this.isin = isin;
      return this;
    }

    public Builder issueDate(LocalDate issueDate) {
      this.issueDate = issueDate;
      return this;
    }

    public Builder maturityDate(LocalDate maturityDate) {
      this.maturityDate = maturityDate;
      return this;
    }

    public Builder faceValue(double faceValue) {
      this.faceValue = faceValue;
      return this;
    }

    public Builder couponType(CouponType couponType) {
      this.couponType = couponType;
      return this;
    }

    public Builder couponRate(double couponRate) {
      this.couponRate = couponRate;
      return this;
    }

    public Builder frequency(int frequency) {
      this.frequency = frequency;
      return this;
    }

    public Builder dayCount(DayCountId dayCount) {
      this.dayCount = dayCount;
      return this;
    }

    public Builder rollConvention(RollConvention rollConvention) {
      this.rollConvention = rollConvention;
      return this;
    }

    public Builder calendarId(String calendarId) {
      this.calendarId = calendarId;
      return this;
    }

    public Builder stubType(StubType stubType) {
      this.stubType = stubType;
      return this;
    }

    public Builder currency(String currency) {
      this.currency = currency;
      return this;
    }

    public Builder discountCurveId(String discountCurveId) {
      this.discountCurveId = discountCurveId;
      return this;
    }

    public Builder spreadCurveId(String spreadCurveId) {
      this.spreadCurveId = spreadCurveId;
      return this;
    }

    public Bond build() {
      return new Bond(this);
    }
  }
}
