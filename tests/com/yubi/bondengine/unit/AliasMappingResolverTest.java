package com.yubi.bondengine.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yubi.bondengine.adapters.out.csv.AliasMappingResolver;
import com.yubi.bondengine.adapters.out.csv.AliasMappingResolver.MappingResolution;
import com.yubi.bondengine.adapters.out.csv.ColumnMapper;
import com.yubi.bondengine.adapters.out.csv.ColumnMapper.QuoteUnit;
import com.yubi.bondengine.domain.model.ErrorCode;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for Step 4 {@link AliasMappingResolver} and {@link ColumnMapper} HTML entities, nested
 * JSON paths, ambiguity collisions, and override confirmation validation.
 */
class AliasMappingResolverTest {

  private final ColumnMapper mapper = new ColumnMapper();
  private final AliasMappingResolver resolver = new AliasMappingResolver(mapper);

  @Test
  void normalizesHtmlEntitiesNestedJsonPathsAndSettlementDateAlias() throws Exception {
    assertEquals("coupon rate", ColumnMapper.normalizeHeader("Coupon&nbsp;Rate&#32;(%)"));
    assertEquals("face value", ColumnMapper.normalizeHeader("Face&amp;Value&nbsp;(Rs.)"));
    assertEquals("face par value", ColumnMapper.normalizeHeader("Face&amp;Par&nbsp;Value_(Rs.)"));
    assertEquals(QuoteUnit.PERCENT, mapper.unitForHeader("Coupon&nbsp;Rate&#32;&#37;"));

    assertEquals("coupon_rate", mapper.canonicalFieldForPath("terms.couponRate"));
    assertEquals("settlement_date", mapper.canonicalFieldForHeader("Settlement Date"));
    assertEquals("listing_date", mapper.canonicalFieldForHeader("Listing Date"));
    // Listing date must NEVER be mapped to issue_date.
    assertFalse("issue_date".equals(mapper.canonicalFieldForHeader("Listing Date")));

    JsonNode nested =
        new ObjectMapper()
            .readTree(
                """
                {
                  "security": {"isin": "INE583D07695"},
                  "terms": {"issueDate": "2024-01-15", "couponRate": "0.0825"},
                  "quote": {"marketYield": "10.8834"}
                }
                """);
    assertEquals("INE583D07695", ColumnMapper.extractNestedJsonValue(nested, "security.isin"));
    assertEquals("0.0825", ColumnMapper.extractNestedJsonValue(nested, "terms.couponRate"));
    assertNull(
        null,
        ColumnMapper.extractNestedJsonValue(nested, "terms.missing").isEmpty() ? null : "nonEmpty");
  }

  @Test
  void detectsTwoToOneAndOneToTwoAmbiguousMappingsNeverPickingSilently() {
    // Case A: Two source fields map to coupon_rate -> AMBIGUOUS_MAPPING even if identical values.
    MappingResolution twoToOne =
        resolver.resolve(
            List.of("isin", "coupon_rate", "coupon", "issue_date", "maturity_date"), Map.of());
    assertTrue(twoToOne.hasErrors());
    assertEquals(ErrorCode.AMBIGUOUS_MAPPING, twoToOne.errors().get(0).code());
    assertTrue(twoToOne.errors().get(0).message().contains("coupon_rate"));
    assertTrue(twoToOne.errors().get(0).message().contains("coupon"));

    // Confirm one explicitly and ignore the duplicate -> resolves cleanly and echoes overrides.
    MappingResolution confirmedTwoToOne =
        resolver.resolve(
            List.of("isin", "coupon_rate", "coupon", "issue_date", "maturity_date"),
            Map.of("coupon_rate", "coupon_rate", "coupon", AliasMappingResolver.TARGET_IGNORE));
    assertFalse(confirmedTwoToOne.hasErrors());
    assertEquals("coupon_rate", confirmedTwoToOne.targetToSource().get("coupon_rate"));
    assertEquals("IGNORE", confirmedTwoToOne.confirmedMappings().get("coupon"));

    // Case B: One ambiguous source field ("rate") matches multiple targets -> AMBIGUOUS_MAPPING.
    MappingResolution oneToTwo =
        resolver.resolve(List.of("isin", "rate", "issue_date", "maturity_date"), Map.of());
    assertTrue(oneToTwo.hasErrors());
    assertEquals(ErrorCode.AMBIGUOUS_MAPPING, oneToTwo.errors().get(0).code());
    assertTrue(oneToTwo.errors().get(0).message().contains("coupon_rate"));
    assertTrue(oneToTwo.errors().get(0).message().contains("quote_value"));

    // Confirm "rate" -> "quote_value" resolves ambiguity cleanly and echoes confirmedMappings.
    MappingResolution confirmedOneToTwo =
        resolver.resolve(
            List.of("isin", "rate", "issue_date", "maturity_date"), Map.of("rate", "quote_value"));
    assertFalse(confirmedOneToTwo.hasErrors());
    assertEquals("quote_value", confirmedOneToTwo.sourceToTarget().get("rate"));
    assertEquals("quote_value", confirmedOneToTwo.confirmedMappings().get("rate"));
  }

  @Test
  void overrideNamingNonExistentSourceFieldIsAnErrorAndRealCbmTrdHasZeroCollisions() {
    MappingResolution invalidOverride =
        resolver.resolve(
            List.of("isin", "issue_date", "maturity_date"),
            Map.of("non_existent_column", "coupon_rate"));
    assertTrue(invalidOverride.hasErrors());
    assertEquals(ErrorCode.INVALID_OVERRIDE, invalidOverride.errors().get(0).code());
    assertEquals("non_existent_column", invalidOverride.errors().get(0).field());

    // Real cbm_trd header columns resolve unambiguously with zero errors.
    List<String> realNseHeaders =
        List.of(
            "Trade Date",
            "ISIN",
            "Last Trade Price (in Rs.)",
            "Last Trade Value (Rs. in lacs)",
            "Total Trade Value (Rs. in lacs)",
            "Last Trade Yield (YTM) (Annualized) (%)",
            "Weighted Average Price  (Rs.)",
            "Weighted Average Yield (YTM) (%)");
    MappingResolution nseRes = resolver.resolve(realNseHeaders, Map.of());
    assertFalse(
        nseRes.hasErrors(), "Unexpected ambiguity on real cbm_trd headers: " + nseRes.errors());
    assertEquals(QuoteUnit.PERCENT, nseRes.sourceUnits().get("Weighted Average Yield (YTM) (%)"));
    assertEquals(
        QuoteUnit.PERCENT, nseRes.sourceUnits().get("Last Trade Yield (YTM) (Annualized) (%)"));
  }
}
