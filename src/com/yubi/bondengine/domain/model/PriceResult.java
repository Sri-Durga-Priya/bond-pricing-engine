package com.yubi.bondengine.domain.model;

/**
 * Sealed pricing outcome returned by the domain pricer and application service.
 *
 * <p>Pricing code never throws exceptions out to callers; every validation, schedule, solver, or
 * unexpected failure becomes a typed {@link Err}. All price and accrued values are quoted per 100
 * of face value.
 */
public sealed interface PriceResult permits PriceResult.Ok, PriceResult.Err {

  record Ok(
      double clean,
      double dirty,
      double accrued,
      double ytm,
      double modifiedDuration,
      double convexity,
      double dv01)
      implements PriceResult {}

  record Err(ErrorCode errorCode, String detail) implements PriceResult {}
}
