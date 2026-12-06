package com.yubi.bondengine.domain.model;

import java.time.LocalDate;
import java.util.Locale;

/**
 * Immutable market-observation-only canonical model (quote, unit, and observation date). Contains
 * zero contract term-sheet attributes.
 */
public record MarketObservation(
    String isin,
    QuoteType quoteType,
    double quoteValue,
    String sourceUnit,
    LocalDate observationDate,
    Double reportedWeightedPrice,
    Integer sourceRow) {

  public MarketObservation {
    isin = isin == null ? "" : isin.trim().toUpperCase(Locale.ROOT);
  }
}
