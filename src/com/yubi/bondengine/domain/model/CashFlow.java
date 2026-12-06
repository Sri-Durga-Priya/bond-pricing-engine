package com.yubi.bondengine.domain.model;

import java.time.LocalDate;

/**
 * Single scheduled cash flow quoted per 100 of face value.
 *
 * <p>Retains both unadjusted accrual period bounds (used for accrued interest and stub coupon
 * calculation) and the holiday-adjusted {@code paymentDate} (used for discounting year fractions
 * {@code t_i}).
 */
public record CashFlow(
    LocalDate unadjustedStart,
    LocalDate unadjustedEnd,
    LocalDate paymentDate,
    double amount,
    boolean isStub) {}
