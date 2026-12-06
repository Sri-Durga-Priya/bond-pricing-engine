package com.yubi.bondengine.adapters.in.web;

import com.yubi.bondengine.adapters.out.json.RunManifest;
import com.yubi.bondengine.application.FlexibleImportService.PricedImportedRow;
import com.yubi.bondengine.application.JoinedBatchService.JoinedRow;
import com.yubi.bondengine.application.JoinedBatchService.PriceDiffSummary;
import com.yubi.bondengine.domain.demand.ElasticityResult.ArcSegment;
import com.yubi.bondengine.domain.demand.OrderLevel;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** JSON request and response DTOs for the Phase 12+ Javalin HTTP API. */
public final class WebDtos {

  private WebDtos() {}

  /** Structured per-item or endpoint error entry in the standard API error envelope. */
  public record ApiErrorDetail(Integer row, String field, String code, String message) {}

  /** Global JSON error envelope returned by all error and exception handlers. */
  public record ApiErrorEnvelope(String status, List<ApiErrorDetail> errors) {}

  public record SinglePriceRequest(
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
      String quoteValue,
      String valuationDate,
      Integer settlementLag) {}

  public record CashFlowDto(
      String unadjustedStart,
      String unadjustedEnd,
      String paymentDate,
      double amount,
      boolean stub) {}

  public record SinglePriceResponse(
      String status,
      String errorCode,
      String errorDetail,
      List<ApiErrorDetail> errors,
      Double cleanPrice,
      Double dirtyPrice,
      Double accrued,
      Double ytm,
      Double modifiedDuration,
      Double convexity,
      Double dv01,
      List<CashFlowDto> cashFlows) {

    public SinglePriceResponse(
        String status,
        String errorCode,
        String errorDetail,
        Double cleanPrice,
        Double dirtyPrice,
        Double accrued,
        Double ytm,
        Double modifiedDuration,
        Double convexity,
        Double dv01,
        List<CashFlowDto> cashFlows) {
      this(
          status,
          errorCode,
          errorDetail,
          errorCode == null
              ? List.of()
              : List.of(new ApiErrorDetail(null, null, errorCode, errorDetail)),
          cleanPrice,
          dirtyPrice,
          accrued,
          ytm,
          modifiedDuration,
          convexity,
          dv01,
          cashFlows);
    }
  }

  public record BatchRequest(String csv, String valuationDate, Integer settlementLag) {}

  public record FileProfileDto(
      String kind, long dataRows, List<String> normalizedHeaders, String summaryMessage) {}

  public record BatchRowDto(
      long rowIndex,
      String isin,
      String status,
      String errorCode,
      String errorDetail,
      String cleanPrice,
      String dirtyPrice,
      String accrued,
      String ytm,
      String modifiedDuration,
      String convexity,
      String dv01) {}

  public record BatchResponse(
      String status,
      List<ApiErrorDetail> errors,
      FileProfileDto profile,
      RunManifest manifest,
      List<BatchRowDto> rows,
      String csvOutput) {

    public BatchResponse(
        FileProfileDto profile, RunManifest manifest, List<BatchRowDto> rows, String csvOutput) {
      this(
          manifest != null ? "OK" : "ERR",
          manifest != null || profile == null
              ? List.of()
              : List.of(
                  new ApiErrorDetail(
                      null, "csv", "FILE_KIND_" + profile.kind(), profile.summaryMessage())),
          profile,
          manifest,
          rows,
          csvOutput);
    }

    public BatchResponse(RunManifest manifest, List<BatchRowDto> rows, String csvOutput) {
      this(null, manifest, rows, csvOutput);
    }
  }

  public record JoinBatchRequest(
      String masterCsv,
      String tradeCsv,
      String valuationDate,
      boolean overrideValuationDate,
      Integer settlementLag,
      String quoteChoice) {}

  public record JoinBatchResponse(
      String status,
      String errorMessage,
      List<ApiErrorDetail> errors,
      FileProfileDto masterProfile,
      FileProfileDto tradeProfile,
      RunManifest manifest,
      PriceDiffSummary priceDiffSummary,
      List<String> unquotedMasterIsins,
      List<String> conflictingMasterIsins,
      List<JoinedRow> rows,
      String csvOutput) {

    public JoinBatchResponse(
        String status,
        String errorMessage,
        FileProfileDto masterProfile,
        FileProfileDto tradeProfile,
        RunManifest manifest,
        PriceDiffSummary priceDiffSummary,
        List<String> unquotedMasterIsins,
        List<String> conflictingMasterIsins,
        List<JoinedRow> rows,
        String csvOutput) {
      this(
          status,
          errorMessage,
          "OK".equals(status)
              ? List.of()
              : List.of(new ApiErrorDetail(null, "file", "JOIN_INPUT_ERROR", errorMessage)),
          masterProfile,
          tradeProfile,
          manifest,
          priceDiffSummary,
          unquotedMasterIsins,
          conflictingMasterIsins,
          rows,
          csvOutput);
    }
  }

  public record CurveSummaryDto(
      String id,
      String kind,
      String compounding,
      double[] tenors,
      double[] values,
      double[] gridTenors,
      double[] gridValues) {}

  public record CurvesResponse(
      String status,
      List<ApiErrorDetail> errors,
      List<CurveSummaryDto> yieldCurves,
      List<CurveSummaryDto> spreadCurves) {

    public CurvesResponse(List<CurveSummaryDto> yieldCurves, List<CurveSummaryDto> spreadCurves) {
      this("OK", List.of(), yieldCurves, spreadCurves);
    }
  }

  public record OrderBookRequest(String isin, List<OrderLevel> bids, List<OrderLevel> asks) {}

  public record OrderBookAnalysisDto(
      String isin,
      String status,
      String reason,
      String detail,
      List<ApiErrorDetail> errors,
      String assumptionNotice,
      List<OrderLevel> bids,
      List<OrderLevel> asks,
      List<ArcSegment> arcSegments,
      Double averageArcElasticity,
      Double logLogIntercept,
      Double logLogElasticity,
      Double rSquared) {

    public OrderBookAnalysisDto(
        String isin,
        String status,
        String reason,
        String detail,
        String assumptionNotice,
        List<OrderLevel> bids,
        List<OrderLevel> asks,
        List<ArcSegment> arcSegments,
        Double averageArcElasticity,
        Double logLogIntercept,
        Double logLogElasticity,
        Double rSquared) {
      this(
          isin,
          status,
          reason,
          detail,
          "OK".equals(status)
              ? List.of()
              : List.of(new ApiErrorDetail(null, "orderBook", reason, detail)),
          assumptionNotice,
          bids,
          asks,
          arcSegments,
          averageArcElasticity,
          logLogIntercept,
          logLogElasticity,
          rSquared);
    }
  }

  public record ProofResponse(
      String status,
      List<ApiErrorDetail> errors,
      String engineVersion,
      String javaVersion,
      Set<Integer> coveredHolidayYears,
      RunManifest sampleManifest,
      String benchmarkReport,
      Map<String, String> pinnedVersions) {

    public ProofResponse(
        String engineVersion,
        String javaVersion,
        Set<Integer> coveredHolidayYears,
        RunManifest sampleManifest,
        String benchmarkReport,
        Map<String, String> pinnedVersions) {
      this(
          "OK",
          List.of(),
          engineVersion,
          javaVersion,
          coveredHolidayYears,
          sampleManifest,
          benchmarkReport,
          pinnedVersions);
    }
  }

  public record FlexibleImportRequest(
      String content,
      String observationsContent,
      String valuationDate,
      boolean overrideValuationDate,
      Integer settlementLag,
      String quoteChoice,
      Map<String, String> confirmMappings,
      Map<String, String> observationConfirmMappings,
      Map<String, String> confirmUnits,
      Map<String, String> observationConfirmUnits) {}

  public record FieldMappingDetailDto(
      int columnIndex,
      String sourceField,
      String canonicalTarget,
      String layer,
      double confidenceScore,
      String confidenceBadge,
      String evidence,
      List<String> candidates,
      String unit,
      boolean unitAmbiguous,
      boolean requiresConfirmation) {}

  public record IneligibleBondDto(
      Integer row, String isin, List<String> missingFields, List<ApiErrorDetail> errors) {}

  public record FlexibleImportResponse(
      String status,
      List<ApiErrorDetail> errors,
      String summaryMessage,
      String detectedFormat,
      boolean priceable,
      List<String> missingTermFields,
      String headerFingerprint,
      boolean usedSavedMappings,
      int dataRowsRead,
      Integer explicitSettlementLag,
      Map<String, String> fieldMappings,
      Map<String, String> confirmedMappings,
      List<FieldMappingDetailDto> mappingDetails,
      int eligibleCount,
      int ineligibleCount,
      Map<String, Integer> groupedIneligibleReasons,
      List<String> unquotedMasterIsins,
      List<String> unmatchedObservationIsins,
      List<IneligibleBondDto> ineligible,
      List<PricedImportedRow> pricedRows,
      PriceDiffSummary priceDiffSummary,
      RunManifest manifest,
      String csvOutput) {}
}
