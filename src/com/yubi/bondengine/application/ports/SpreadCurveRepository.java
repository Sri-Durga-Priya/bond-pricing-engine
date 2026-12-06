package com.yubi.bondengine.application.ports;

import com.yubi.bondengine.domain.curve.SpreadCurve;
import java.util.Optional;

/** Output port for looking up credit spread curves by identifier. */
public interface SpreadCurveRepository {

  /** Returns the spread curve for {@code spreadCurveId}, or empty if unknown. */
  Optional<SpreadCurve> findById(String spreadCurveId);
}
