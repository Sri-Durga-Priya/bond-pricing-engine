package com.yubi.bondengine.domain.validation;

import com.yubi.bondengine.domain.model.ErrorCode;
import com.yubi.bondengine.domain.model.ValidationError;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Pure ISO 6166 ISIN validator for the flexible import layer.
 *
 * <p>Normalizes via trim and uppercase, validates shape {@code [A-Z]{2}[A-Z0-9]{9}[0-9]}, and
 * verifies the Luhn check digit after expanding letters {@code A..Z} to {@code 10..35}. Kept
 * separate from {@link BondValidator} so legacy short test identifiers remain valid.
 */
public final class IsinValidator {

  private static final Pattern ISIN_PATTERN = Pattern.compile("^[A-Z]{2}[A-Z0-9]{9}[0-9]$");

  private IsinValidator() {}

  /**
   * Normalizes raw ISIN input by trimming surrounding spaces and uppercasing in {@link
   * Locale#ROOT}.
   */
  public static String normalize(String raw) {
    return raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
  }

  /**
   * Validates {@code rawIsin} and returns empty when valid, or a {@link ValidationError} with
   * {@link ErrorCode#MISSING_FIELD}, {@link ErrorCode#INVALID_ISIN_FORMAT}, or {@link
   * ErrorCode#INVALID_ISIN_CHECKSUM}.
   */
  public static Optional<ValidationError> validate(Integer row, String field, String rawIsin) {
    String normalized = normalize(rawIsin);
    if (normalized.isEmpty()) {
      return Optional.of(new ValidationError(row, field, ErrorCode.MISSING_FIELD, "missing isin"));
    }
    if (!ISIN_PATTERN.matcher(normalized).matches()) {
      return Optional.of(
          new ValidationError(
              row,
              field,
              ErrorCode.INVALID_ISIN_FORMAT,
              "ISIN must match [A-Z]{2}[A-Z0-9]{9}[0-9]: " + normalized));
    }
    if (!hasValidLuhnCheckDigit(normalized)) {
      return Optional.of(
          new ValidationError(
              row,
              field,
              ErrorCode.INVALID_ISIN_CHECKSUM,
              "ISIN failed ISO 6166 Luhn check digit: " + normalized));
    }
    return Optional.empty();
  }

  /** Returns {@code true} iff normalized 12-char {@code isin} satisfies the ISO 6166 Luhn sum. */
  public static boolean hasValidLuhnCheckDigit(String normalizedIsin) {
    if (normalizedIsin == null || !ISIN_PATTERN.matcher(normalizedIsin).matches()) {
      return false;
    }
    return luhnDigitSum(normalizedIsin) % 10 == 0;
  }

  /** Computes the raw ISO 6166 Luhn weighted digit sum across all expanded digits. */
  public static int luhnDigitSum(String normalizedIsin) {
    StringBuilder digits = new StringBuilder(24);
    for (int i = 0; i < normalizedIsin.length(); i++) {
      char c = normalizedIsin.charAt(i);
      if (c >= '0' && c <= '9') {
        digits.append(c);
      } else {
        digits.append(c - 'A' + 10);
      }
    }
    int sum = 0;
    boolean doubleNext = false;
    for (int i = digits.length() - 1; i >= 0; i--) {
      int d = digits.charAt(i) - '0';
      if (doubleNext) {
        d *= 2;
        if (d > 9) {
          d -= 9;
        }
      }
      sum += d;
      doubleNext = !doubleNext;
    }
    return sum;
  }
}
