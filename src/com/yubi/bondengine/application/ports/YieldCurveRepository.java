package com.yubi.bondengine.application.ports;

import com.yubi.bondengine.domain.curve.YieldCurve;
import java.util.Optional;

/** Output port for looking up yield curves by identifier. */
public interface YieldCurveRepository {

  /** Returns the yield curve for {@code curveId}, or empty if unknown. */
  Optional<YieldCurve> findById(String curveId);
}
