package com.yubi.bondengine.adapters.out.memory;

import com.yubi.bondengine.application.ports.SpreadCurveRepository;
import com.yubi.bondengine.domain.curve.SpreadCurve;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** In-memory {@link SpreadCurveRepository} keyed by spread curve identifier. */
public final class InMemorySpreadCurveRepository implements SpreadCurveRepository {

  private final Map<String, SpreadCurve> curves = new ConcurrentHashMap<>();

  public void save(SpreadCurve curve) {
    curves.put(curve.spreadCurveId(), curve);
  }

  public void saveAll(Map<String, SpreadCurve> loaded) {
    curves.putAll(loaded);
  }

  @Override
  public Optional<SpreadCurve> findById(String spreadCurveId) {
    if (spreadCurveId == null || spreadCurveId.isBlank()) {
      return Optional.empty();
    }
    return Optional.ofNullable(curves.get(spreadCurveId.trim()));
  }
}
