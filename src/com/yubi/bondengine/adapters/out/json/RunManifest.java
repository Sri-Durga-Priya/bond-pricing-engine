package com.yubi.bondengine.adapters.out.json;

import com.yubi.bondengine.domain.model.ErrorCode;
import java.util.Map;

/** Immutable JSON run manifest proving reproducibility and batch accounting. */
public record RunManifest(
    String engineVersion,
    String valuationDate,
    int settlementLag,
    int chunkSize,
    int threads,
    String roundingPolicy,
    String calendarId,
    String inputFile,
    String inputSha256,
    String outputFile,
    String outputSha256,
    long totalRows,
    long okCount,
    long errorCount,
    Map<ErrorCode, Long> errorBreakdown,
    String datePolicy,
    boolean overrideValuationDate) {

  /** Backward-compatible manifest constructor defaulting to batch-wide valuation date policy. */
  public RunManifest(
      String engineVersion,
      String valuationDate,
      int settlementLag,
      int chunkSize,
      int threads,
      String roundingPolicy,
      String calendarId,
      String inputFile,
      String inputSha256,
      String outputFile,
      String outputSha256,
      long totalRows,
      long okCount,
      long errorCount,
      Map<ErrorCode, Long> errorBreakdown) {
    this(
        engineVersion,
        valuationDate,
        settlementLag,
        chunkSize,
        threads,
        roundingPolicy,
        calendarId,
        inputFile,
        inputSha256,
        outputFile,
        outputSha256,
        totalRows,
        okCount,
        errorCount,
        errorBreakdown,
        "BATCH_VALUATION_DATE_PLUS_LAG",
        false);
  }
}
