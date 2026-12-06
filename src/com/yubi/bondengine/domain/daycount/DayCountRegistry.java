package com.yubi.bondengine.domain.daycount;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Factory/Registry mapping canonical names and common market aliases to {@link DayCount}
 * strategies.
 *
 * <p>Registry pattern: centralizes string normalization and alias mapping in one immutable lookup
 * table so unknown inputs return {@link Optional#empty()} without throwing.
 */
public final class DayCountRegistry {

  private static final Map<DayCountId, DayCount> BY_ID = buildById();
  private static final Map<String, DayCount> ALIASES = buildAliases();

  private DayCountRegistry() {}

  /** Returns the strategy for a canonical {@link DayCountId}. */
  public static DayCount forId(DayCountId id) {
    return BY_ID.get(id);
  }

  /**
   * Resolves a day-count name or alias (case-insensitive, trimmed, whitespace-collapsed) to a
   * {@link DayCount}, or {@link Optional#empty()} if unrecognized.
   */
  public static Optional<DayCount> find(String rawName) {
    if (rawName == null) {
      return Optional.empty();
    }
    String normalized = normalize(rawName);
    if (normalized.isEmpty()) {
      return Optional.empty();
    }
    return Optional.ofNullable(ALIASES.get(normalized));
  }

  private static String normalize(String raw) {
    return raw.trim().replaceAll("\\s+", " ").toUpperCase(Locale.ROOT);
  }

  private static Map<DayCountId, DayCount> buildById() {
    Map<DayCountId, DayCount> map = new EnumMap<>(DayCountId.class);
    map.put(DayCountId.ACT_365_FIXED, new Act365Fixed());
    map.put(DayCountId.ACT_360, new Act360());
    map.put(DayCountId.THIRTY_360_US, new Thirty360Us());
    map.put(DayCountId.THIRTY_E_360, new ThirtyE360());
    map.put(DayCountId.ACT_ACT_ISDA, new ActActIsda());
    return Map.copyOf(map);
  }

  private static Map<String, DayCount> buildAliases() {
    Map<String, DayCount> map = new HashMap<>();

    DayCount act365 = BY_ID.get(DayCountId.ACT_365_FIXED);
    register(
        map,
        act365,
        "ACT_365_FIXED",
        "ACT/365",
        "A/365F",
        "ACT/365F",
        "ACT/365 FIXED",
        "ACTUAL/365",
        "ACTUAL/365 FIXED",
        "ACTUAL/365F");

    DayCount act360 = BY_ID.get(DayCountId.ACT_360);
    register(map, act360, "ACT_360", "ACT/360", "A/360", "ACTUAL/360");

    DayCount thirty360Us = BY_ID.get(DayCountId.THIRTY_360_US);
    register(map, thirty360Us, "THIRTY_360_US", "30/360", "30/360 US", "30U/360", "BOND BASIS");

    DayCount thirtyE360 = BY_ID.get(DayCountId.THIRTY_E_360);
    register(map, thirtyE360, "THIRTY_E_360", "30E/360", "EUROBOND BASIS", "30E_360");

    DayCount actActIsda = BY_ID.get(DayCountId.ACT_ACT_ISDA);
    register(
        map,
        actActIsda,
        "ACT_ACT_ISDA",
        "ACT/ACT",
        "ACT/ACT ISDA",
        "ACTUAL/ACTUAL",
        "ACTUAL/ACTUAL ISDA");

    return Map.copyOf(map);
  }

  private static void register(Map<String, DayCount> map, DayCount strategy, String... keys) {
    for (String key : keys) {
      map.put(key, strategy);
    }
  }
}
