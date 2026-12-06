package com.yubi.bondengine.adapters.out.memory;

import com.yubi.bondengine.application.ports.YieldCurveRepository;
import com.yubi.bondengine.domain.curve.YieldCurve;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** In-memory {@link YieldCurveRepository} keyed by curve identifier. */
public final class InMemoryYieldCurveRepository implements YieldCurveRepository {

  private final Map<String, YieldCurve> curves = new ConcurrentHashMap<>();

  public void save(YieldCurve curve) {
    curves.put(curve.curveId(), curve);
  }

  public void saveAll(Map<String, YieldCurve> loaded) {
    curves.putAll(loaded);
  }

  @Override
  public Optional<YieldCurve> findById(String curveId) {
    if (curveId == null || curveId.isBlank()) {
      return Optional.empty();
    }
    return Optional.ofNullable(curves.get(curveId.trim()));
  }
}
