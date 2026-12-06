package com.yubi.bondengine.domain.demand;

import java.util.List;

/**
 * Sealed outcome of order-book demand elasticity estimation.
 *
 * <p>Every outcome carries {@link #ASSUMPTION_NOTICE} flagging that visible order-book depth is an
 * assumption-based proxy for true market demand.
 */
public sealed interface ElasticityResult permits ElasticityResult.Ok, ElasticityResult.Unavailable {

  String ASSUMPTION_NOTICE =
      "ASSUMPTION_BASED: Estimated from static visible bid depth cumulative demand; "
          + "assumes log-linear demand and excludes hidden/RFQ liquidity.";

  /** Reason why elasticity could not be estimated on an order book. */
  enum Reason {
    EMPTY_BOOK,
    SINGLE_LEVEL,
    ZERO_QUANTITY,
    CROSSED_BOOK,
    INVALID_INPUT
  }

  /** Single adjacent-level arc elasticity segment between {@code (p1, q1)} and {@code (p2, q2)}. */
  record ArcSegment(double p1, double q1, double p2, double q2, double arcElasticity) {}

  record Ok(
      String isin,
      List<ArcSegment> arcSegments,
      double averageArcElasticity,
      double logLogIntercept,
      double logLogElasticity,
      double rSquared,
      String assumptionNotice)
      implements ElasticityResult {}

  record Unavailable(String isin, Reason reason, String detail, String assumptionNotice)
      implements ElasticityResult {}
}
