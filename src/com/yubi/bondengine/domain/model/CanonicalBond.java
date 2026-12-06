package com.yubi.bondengine.domain.model;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;

/**
 * Normalized import unit pairing contract terms ({@link BondMaster}) with an optional {@link
 * MarketObservation}, explicit settlement lag, and validation eligibility status.
 */
public record CanonicalBond(
    Integer row,
    String isin,
    BondMaster master,
    MarketObservation observation,
    LocalDate valuationDate,
    Integer settlementLag,
    boolean eligible,
    List<String> missingFields,
    List<ValidationError> errors) {

  public CanonicalBond {
    String fallback =
        master != null ? master.isin() : (observation != null ? observation.isin() : "");
    String rawIsin = (isin == null || isin.isBlank()) ? fallback : isin;
    isin = rawIsin == null ? "" : rawIsin.trim().toUpperCase(Locale.ROOT);
    missingFields = missingFields == null ? List.of() : List.copyOf(missingFields);
    errors = errors == null ? List.of() : List.copyOf(errors);
  }

  public CanonicalBond(
      Integer row,
      BondMaster master,
      MarketObservation observation,
      LocalDate valuationDate,
      Integer settlementLag,
      boolean eligible,
      List<String> missingFields,
      List<ValidationError> errors) {
    this(
        row,
        null,
        master,
        observation,
        valuationDate,
        settlementLag,
        eligible,
        missingFields,
        errors);
  }

  /** Returns a copy with an explicit normalized ISIN when master/observation are null. */
  public CanonicalBond withIsin(String explicitIsin) {
    if (explicitIsin == null || explicitIsin.isBlank() || !isin.isEmpty()) {
      return this;
    }
    return new CanonicalBond(
        row,
        explicitIsin,
        master,
        observation,
        valuationDate,
        settlementLag,
        eligible,
        missingFields,
        errors);
  }
}
