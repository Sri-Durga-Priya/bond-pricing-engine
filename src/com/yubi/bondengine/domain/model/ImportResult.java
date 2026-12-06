package com.yubi.bondengine.domain.model;

import java.util.List;
import java.util.Map;

/**
 * Pure domain outcome of the flexible import pipeline: detected format, alias mapping preview,
 * confirmed overrides, schema/ambiguity errors, eligible bonds, ineligible bonds, and ISIN join
 * diagnostics.
 */
public record ImportResult(
    String detectedFormat,
    Map<String, String> fieldMappings,
    Map<String, String> confirmedMappings,
    List<ValidationError> schemaErrors,
    List<CanonicalBond> eligible,
    List<CanonicalBond> ineligible,
    List<String> unquotedMasterIsins,
    List<String> unmatchedObservationIsins) {

  public ImportResult {
    fieldMappings = fieldMappings == null ? Map.of() : Map.copyOf(fieldMappings);
    confirmedMappings = confirmedMappings == null ? Map.of() : Map.copyOf(confirmedMappings);
    schemaErrors = schemaErrors == null ? List.of() : List.copyOf(schemaErrors);
    eligible = eligible == null ? List.of() : List.copyOf(eligible);
    ineligible = ineligible == null ? List.of() : List.copyOf(ineligible);
    unquotedMasterIsins =
        unquotedMasterIsins == null ? List.of() : List.copyOf(unquotedMasterIsins);
    unmatchedObservationIsins =
        unmatchedObservationIsins == null ? List.of() : List.copyOf(unmatchedObservationIsins);
  }
}
