package com.yubi.bondengine.domain.model;

/** Typed error codes returned by validation, parsing, schedule generation, and pricing. */
public enum ErrorCode {
  MATURITY_BEFORE_ISSUE,
  MATURED,
  UNKNOWN_DAYCOUNT,
  UNKNOWN_FREQUENCY,
  NEGATIVE_FACE,
  NEGATIVE_COUPON,
  MISSING_FIELD,
  BAD_NUMBER,
  BAD_DATE,
  NO_CONVERGENCE,
  INVALID_CURVE,
  UNKNOWN_CALENDAR,
  NO_BOND_MASTER,
  DUPLICATE_BOND_MASTER,
  INTERNAL_ERROR
}
