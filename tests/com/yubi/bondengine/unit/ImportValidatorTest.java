package com.yubi.bondengine.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yubi.bondengine.adapters.out.csv.CsvHolidayCalendarLoader;
import com.yubi.bondengine.domain.dates.HolidayCalendar;
import com.yubi.bondengine.domain.model.CanonicalBond;
import com.yubi.bondengine.domain.model.ErrorCode;
import com.yubi.bondengine.domain.model.ValidationError;
import com.yubi.bondengine.domain.validation.ImportValidator;
import com.yubi.bondengine.domain.validation.ImportValidator.MasterValidationResult;
import com.yubi.bondengine.domain.validation.ImportValidator.ObservationValidationResult;
import com.yubi.bondengine.domain.validation.ImportValidator.RawMasterFields;
import com.yubi.bondengine.domain.validation.ImportValidator.RawObservationFields;
import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Unit tests for Step 5 {@link ImportValidator} wrapping {@code BondValidator}. */
class ImportValidatorTest {

  private final ImportValidator validator = new ImportValidator();

  private static HolidayCalendar loadMumbai() throws IOException {
    return new CsvHolidayCalendarLoader()
        .load("IN_MUMBAI", Path.of("data", "sample", "holidays_IN_MUMBAI.csv"));
  }

  @Test
  void acceptsValidMasterAndCbmTrdObservationWithTwoDigitDateAndPercentConversion()
      throws IOException {
    HolidayCalendar cal = loadMumbai();

    MasterValidationResult masterRes =
        validator.validateMaster(
            1,
            new RawMasterFields(
                " ine583d07695  ",
                "15-Jan-24",
                "20-Jan-2024",
                "2029-01-15",
                "1000",
                "FIXED",
                "0.0825",
                "2",
                "ACT/365",
                "MODIFIED_FOLLOWING",
                "IN_MUMBAI",
                "NONE",
                "INR",
                null,
                null),
            cal);
    assertTrue(masterRes.isValid());
    assertEquals("INE583D07695", masterRes.master().isin());
    assertEquals(LocalDate.of(2024, 1, 15), masterRes.master().issueDate());

    ObservationValidationResult obsRes =
        validator.validateObservation(
            1,
            new RawObservationFields(
                "INE583D07695 ", "YIELD", "10.8834", true, "04-Dec-26", "99.3908"));
    assertTrue(obsRes.isValid());
    assertEquals(0.108834, obsRes.observation().quoteValue(), 1e-12);
    assertEquals(LocalDate.of(2026, 12, 4), obsRes.observation().observationDate());

    CanonicalBond assembled =
        validator.assembleAndValidate(1, masterRes, obsRes, null, false, 1, cal);
    assertTrue(assembled.eligible());
    assertTrue(assembled.missingFields().isEmpty());
    assertTrue(assembled.errors().isEmpty());
  }

  @Test
  void collectsAllMissingFieldsRefusingIssueFrequencyDayCountDefaultsAndListingDate()
      throws IOException {
    HolidayCalendar cal = loadMumbai();

    MasterValidationResult incomplete =
        validator.validateMaster(
            7,
            new RawMasterFields(
                "INE583D07695",
                "", // missing issueDate even though listingDate is supplied!
                "2024-02-01",
                "2029-01-15",
                "1000",
                "FIXED",
                "0.0825",
                "", // missing frequency
                "", // missing dayCount
                "",
                "IN_MUMBAI",
                "",
                "INR",
                null,
                null),
            cal);
    assertFalse(incomplete.isValid());
    assertEquals(List.of("issueDate", "frequency", "dayCount"), incomplete.missingFields());
    assertTrue(
        incomplete.errors().stream()
            .anyMatch(e ->
                "issueDate".equals(e.field()) && e.message().contains("listingDate '2024-02-01'")));

    ObservationValidationResult badObs =
        validator.validateObservation(
            7, new RawObservationFields("INE583D07696", "YIELD", "-", true, "30-Feb-26", "abc"));
    assertFalse(badObs.isValid());
    List<ErrorCode> obsCodes = badObs.errors().stream().map(ValidationError::code).toList();
    assertTrue(obsCodes.contains(ErrorCode.INVALID_ISIN_CHECKSUM));
    assertTrue(obsCodes.contains(ErrorCode.MISSING_FIELD));
    assertTrue(obsCodes.contains(ErrorCode.BAD_DATE));
    assertTrue(obsCodes.contains(ErrorCode.BAD_NUMBER));

    // Explicit settlementLag is required (never inferred).
    CanonicalBond ineligible =
        validator.assembleAndValidate(
            7, incomplete, badObs, LocalDate.of(2026, 12, 4), false, null, cal);
    assertFalse(ineligible.eligible());
    assertTrue(ineligible.missingFields().contains("issueDate"));
    assertTrue(ineligible.missingFields().contains("frequency"));
    assertTrue(ineligible.missingFields().contains("dayCount"));
    assertTrue(ineligible.missingFields().contains("quoteValue"));
    assertTrue(ineligible.missingFields().contains("settlementLag"));
  }

  @Test
  void delegatesMaturityVsSettlementLagToWrappedBondValidator() throws IOException {
    HolidayCalendar cal = loadMumbai();
    MasterValidationResult masterRes =
        validator.validateMaster(
            3,
            new RawMasterFields(
                "INE583D07695",
                "2024-01-15",
                null,
                "2026-12-07",
                "1000",
                "FIXED",
                "0.0825",
                "2",
                "ACT/365",
                "MODIFIED_FOLLOWING",
                "IN_MUMBAI",
                "NONE",
                "INR",
                null,
                null),
            cal);
    // 04-Dec-26 (Friday) + T+1 business day -> Mon 2026-12-07 == maturityDate -> MATURED.
    ObservationValidationResult obsRes =
        validator.validateObservation(
            3, new RawObservationFields("INE583D07695", "YIELD", "8.5", true, "04-Dec-26", "99.0"));

    CanonicalBond matured =
        validator.assembleAndValidate(3, masterRes, obsRes, null, false, 1, cal);
    assertFalse(matured.eligible());
    assertEquals(ErrorCode.MATURED, matured.errors().get(0).code());
    assertEquals("maturityDate", matured.errors().get(0).field());
  }
}
