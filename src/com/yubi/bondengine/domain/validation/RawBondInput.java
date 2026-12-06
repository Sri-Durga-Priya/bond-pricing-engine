package com.yubi.bondengine.domain.validation;

/**
 * Unvalidated raw-string input record representing a bond term sheet and market quote row.
 *
 * <p>Parsing and validation run on this record via {@link BondValidator} before constructing an
 * immutable {@link com.yubi.bondengine.domain.model.Bond}, allowing malformed fields to become
 * typed {@link com.yubi.bondengine.domain.model.ErrorCode} values without throwing.
 */
public record RawBondInput(
    String isin,
    String issueDate,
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
    String spreadCurveId,
    String quoteType,
    String quoteValue) {}
