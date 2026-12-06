package com.yubi.bondengine.adapters.in.web;

import com.yubi.bondengine.adapters.out.json.RunManifest;
import com.yubi.bondengine.application.JoinedBatchService.JoinedRow;
import com.yubi.bondengine.application.JoinedBatchService.PriceDiffSummary;
import com.yubi.bondengine.domain.demand.ElasticityResult.ArcSegment;
import com.yubi.bondengine.domain.demand.OrderLevel;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** JSON request and response DTOs for the Phase 12 Javalin HTTP API. */
public final class WebDtos {

  private WebDtos() {}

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
      Double cleanPrice,
      Double dirtyPrice,
      Double accrued,
      Double ytm,
      Double modifiedDuration,
      Double convexity,
      Double dv01,
      List<CashFlowDto> cashFlows) {}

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
      FileProfileDto profile, RunManifest manifest, List<BatchRowDto> rows, String csvOutput) {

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
      FileProfileDto masterProfile,
      FileProfileDto tradeProfile,
      RunManifest manifest,
      PriceDiffSummary priceDiffSummary,
      List<String> unquotedMasterIsins,
      List<String> conflictingMasterIsins,
      List<JoinedRow> rows,
      String csvOutput) {}

  public record CurveSummaryDto(
      String id,
      String kind,
      String compounding,
      double[] tenors,
      double[] values,
      double[] gridTenors,
      double[] gridValues) {}

  public record CurvesResponse(
      List<CurveSummaryDto> yieldCurves, List<CurveSummaryDto> spreadCurves) {}

  public record OrderBookRequest(String isin, List<OrderLevel> bids, List<OrderLevel> asks) {}

  public record OrderBookAnalysisDto(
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
      Double rSquared) {}

  public record ProofResponse(
      String engineVersion,
      String javaVersion,
      Set<Integer> coveredHolidayYears,
      RunManifest sampleManifest,
      String benchmarkReport,
      Map<String, String> pinnedVersions) {}
}
