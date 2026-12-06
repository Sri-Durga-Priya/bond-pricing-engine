package com.yubi.bondengine.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yubi.bondengine.domain.dates.RollConvention;
import com.yubi.bondengine.domain.daycount.DayCountId;
import com.yubi.bondengine.domain.model.Bond;
import com.yubi.bondengine.domain.model.BondMaster;
import com.yubi.bondengine.domain.model.CanonicalBond;
import com.yubi.bondengine.domain.model.CouponType;
import com.yubi.bondengine.domain.model.ErrorCode;
import com.yubi.bondengine.domain.model.ImportResult;
import com.yubi.bondengine.domain.model.MarketObservation;
import com.yubi.bondengine.domain.model.QuoteType;
import com.yubi.bondengine.domain.model.StubType;
import com.yubi.bondengine.domain.model.ValidationError;
import com.yubi.bondengine.domain.validation.IsinValidator;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Unit tests for Step 2 canonical import models and ISO 6166 {@link IsinValidator}. */
class CanonicalImportModelsTest {

  @Test
  void validatesRealCbmTrdIsinsWithLuhnAndDistinguishesFormatVsChecksumErrors() {
    // Three real ISINs from cbm_trd (with trailing spaces in raw file).
    String[] realCbmIsins = {"INE583D07695 ", "INE115A07OF5 ", "INE033L07IY0 "};
    int[] expectedSums = {70, 50, 60};
    for (int i = 0; i < realCbmIsins.length; i++) {
      String norm = IsinValidator.normalize(realCbmIsins[i]);
      assertEquals(12, norm.length());
      assertTrue(
          IsinValidator.validate(i + 1, "isin", realCbmIsins[i]).isEmpty(),
          "Expected valid Luhn for " + norm);
      assertEquals(expectedSums[i], IsinValidator.luhnDigitSum(norm));
    }

    // Wrong last check digit -> INVALID_ISIN_CHECKSUM.
    ValidationError badChecksum = IsinValidator.validate(1, "isin", "INE583D07696").orElseThrow();
    assertEquals(ErrorCode.INVALID_ISIN_CHECKSUM, badChecksum.code());

    // Bad shape (too short / letter in check digit) -> INVALID_ISIN_FORMAT.
    ValidationError tooShort = IsinValidator.validate(2, "isin", "INE583D").orElseThrow();
    assertEquals(ErrorCode.INVALID_ISIN_FORMAT, tooShort.code());
    ValidationError letterCheckDigit =
        IsinValidator.validate(3, "isin", "INE583D0769A").orElseThrow();
    assertEquals(ErrorCode.INVALID_ISIN_FORMAT, letterCheckDigit.code());

    // Blank -> MISSING_FIELD.
    ValidationError blank = IsinValidator.validate(4, "isin", "   ").orElseThrow();
    assertEquals(ErrorCode.MISSING_FIELD, blank.code());
  }

  @Test
  void keepsBondMasterContractTermsSeparateFromMarketObservation() {
    BondMaster master =
        new BondMaster(
            " ine583d07695 ",
            LocalDate.of(2024, 1, 15),
            LocalDate.of(2029, 1, 15),
            1000.0,
            CouponType.FIXED,
            0.0825,
            2,
            DayCountId.ACT_365_FIXED,
            RollConvention.MODIFIED_FOLLOWING,
            "IN_MUMBAI",
            StubType.NONE,
            "inr",
            null,
            null);

    assertEquals("INE583D07695", master.isin());
    assertEquals("INR", master.currency());

    Bond domainBond = master.toBond();
    assertEquals("INE583D07695", domainBond.isin());
    assertEquals(0.0825, domainBond.couponRate());

    MarketObservation obs =
        new MarketObservation(
            " ine583d07695 ",
            QuoteType.YIELD,
            0.108834,
            "PERCENT",
            LocalDate.of(2026, 12, 4),
            99.3908,
            1);
    assertEquals("INE583D07695", obs.isin());
    assertEquals(LocalDate.of(2026, 12, 4), obs.observationDate());

    CanonicalBond eligible =
        new CanonicalBond(1, master, obs, obs.observationDate(), 1, true, List.of(), List.of());
    assertTrue(eligible.eligible());
    assertTrue(eligible.missingFields().isEmpty());

    CanonicalBond incomplete =
        new CanonicalBond(
            2,
            null,
            null,
            null,
            1,
            false,
            List.of("issueDate", "dayCount"),
            List.of(
                new ValidationError(2, "issueDate", ErrorCode.MISSING_FIELD, "missing issueDate")));
    assertFalse(incomplete.eligible());
    assertEquals(2, incomplete.missingFields().size());

    ImportResult result =
        new ImportResult(
            "TRADE_SHEET_CSV",
            Map.of("ISIN", "isin"),
            Map.of("Weighted Average Yield (YTM) (%)", "quote_value"),
            List.of(),
            List.of(eligible),
            List.of(incomplete),
            List.of(),
            List.of());
    assertEquals(1, result.eligible().size());
    assertEquals(1, result.ineligible().size());
  }
}
