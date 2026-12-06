package com.yubi.bondengine.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yubi.bondengine.domain.daycount.DayCount;
import com.yubi.bondengine.domain.daycount.DayCountId;
import com.yubi.bondengine.domain.daycount.DayCountRegistry;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Unit tests for {@link DayCountRegistry} alias resolution and unknown-string handling. */
class DayCountRegistryTest {

  @Test
  void resolvesCommonMarketAliasesCaseInsensitively() {
    assertEquals(DayCountId.ACT_365_FIXED, resolveId("ACT/365"));
    assertEquals(DayCountId.ACT_365_FIXED, resolveId(" a/365f "));
    assertEquals(DayCountId.ACT_365_FIXED, resolveId("Actual/365   Fixed"));

    assertEquals(DayCountId.ACT_360, resolveId("ACT/360"));
    assertEquals(DayCountId.ACT_360, resolveId("a/360"));

    assertEquals(DayCountId.THIRTY_360_US, resolveId("30/360"));
    assertEquals(DayCountId.THIRTY_360_US, resolveId("30u/360"));
    assertEquals(DayCountId.THIRTY_360_US, resolveId("Bond Basis"));

    assertEquals(DayCountId.THIRTY_E_360, resolveId("30E/360"));
    assertEquals(DayCountId.THIRTY_E_360, resolveId("Eurobond Basis"));

    assertEquals(DayCountId.ACT_ACT_ISDA, resolveId("ACT/ACT ISDA"));
    assertEquals(DayCountId.ACT_ACT_ISDA, resolveId("Actual/Actual"));
  }

  @Test
  void returnsEmptyOptionalForUnknownOrBlankInput() {
    assertTrue(DayCountRegistry.find(null).isEmpty());
    assertTrue(DayCountRegistry.find("").isEmpty());
    assertTrue(DayCountRegistry.find("   ").isEmpty());
    assertTrue(DayCountRegistry.find("ACT/366").isEmpty());
    assertTrue(DayCountRegistry.find("UNKNOWN_CONVENTION").isEmpty());
  }

  private static DayCountId resolveId(String alias) {
    Optional<DayCount> result = DayCountRegistry.find(alias);
    assertTrue(result.isPresent(), "Expected alias to resolve: " + alias);
    return result.get().id();
  }
}
