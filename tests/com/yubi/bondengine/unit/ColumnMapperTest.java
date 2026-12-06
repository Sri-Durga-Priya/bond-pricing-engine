package com.yubi.bondengine.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yubi.bondengine.adapters.out.csv.ColumnMapper;
import com.yubi.bondengine.adapters.out.csv.ColumnMapper.QuoteUnit;
import com.yubi.bondengine.domain.validation.RawBondInput;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Unit tests for {@link ColumnMapper} normalization, externalized alias config, unit detection, and
 * fail-fast startup behavior.
 */
class ColumnMapperTest {

  @Test
  void mapsVendorHeadersAndCustomJsonOverridesWithoutPerRowMapAllocation(@TempDir Path tempDir)
      throws IOException {
    Path mapFile = tempDir.resolve("colmap.json");
    Files.writeString(mapFile, "{\"security_code\":\"isin\",\"px_quote\":\"quote_value\"}");

    ColumnMapper mapper = ColumnMapper.fromJsonFile(mapFile);
    String csv =
        "security_code,issueDate,maturity,face,coupontype,coupon,freq,dcc,roll,calendar,stub,ccy,quotetype,px_quote\n"
            + " ine999a01012  ,2024-01-15,2028-01-15,1000,FIXED,0.08,2,ACT/365,FOLLOWING,IN_MUMBAI,NONE,INR,YIELD,0.085\n";

    try (CSVParser parser =
        CSVFormat.DEFAULT
            .builder()
            .setHeader()
            .setSkipHeaderRecord(true)
            .get()
            .parse(new StringReader(csv))) {
      int[] indices = mapper.resolveHeaderIndices(parser.getHeaderNames());
      CSVRecord rec = parser.iterator().next();
      RawBondInput raw = ColumnMapper.mapRecord(rec, indices);

      assertEquals("INE999A01012", raw.isin());
      assertEquals("2024-01-15", raw.issueDate());
      assertEquals("2028-01-15", raw.maturityDate());
      assertEquals("1000", raw.faceValue());
      assertEquals("0.08", raw.couponRate());
      assertEquals("ACT/365", raw.dayCount());
      assertEquals("0.085", raw.quoteValue());
      assertEquals("", raw.discountCurveId());
    }

    ColumnMapper empty = new ColumnMapper(Map.of("custom_id", "isin"));
    assertEquals(0, empty.resolveHeaderIndices(List.of("custom_id"))[ColumnMapper.FIELD_ISIN]);
  }

  @Test
  void normalizesNseTradeHeadersStripsPunctuationAndDetectsPercentUnits() {
    ColumnMapper mapper = new ColumnMapper();

    assertEquals(
        "weighted average yield ytm",
        ColumnMapper.normalizeHeader("  Weighted Average Yield (YTM) (%) "));
    assertEquals(
        "weighted average price", ColumnMapper.normalizeHeader("Weighted Average Price (Rs.)"));
    assertEquals("trade date", ColumnMapper.normalizeHeader("  Trade   Date "));

    assertEquals("quote_value", mapper.canonicalFieldForHeader("Weighted Average Yield (YTM) (%)"));
    assertEquals(QuoteUnit.PERCENT, mapper.unitForHeader("Weighted Average Yield (YTM) (%)"));
    assertEquals(
        ColumnMapper.CANONICAL_CLEAN_PRICE,
        mapper.canonicalFieldForHeader("Weighted Average Price (Rs.)"));
    assertEquals(QuoteUnit.DECIMAL, mapper.unitForHeader("Weighted Average Price (Rs.)"));
    assertEquals(
        ColumnMapper.CANONICAL_VALUATION_DATE, mapper.canonicalFieldForHeader("Trade Date"));
    assertEquals(
        ColumnMapper.CANONICAL_LAST_TRADE_YIELD,
        mapper.canonicalFieldForHeader("Last Trade Yield (YTM) (%)"));
    assertEquals(QuoteUnit.PERCENT, mapper.unitForHeader("Last Trade Yield (YTM) (%)"));
  }

  @Test
  void missingOrMalformedAliasConfigFailsLoudlyWithZeroSilentDefaults() {
    IllegalStateException missing =
        assertThrows(
            IllegalStateException.class, () -> ColumnMapper.fromAliasStream(null, Map.of()));
    assertTrue(missing.getMessage().contains("missing required"));

    ByteArrayInputStream badJson =
        new ByteArrayInputStream("{not-json".getBytes(StandardCharsets.UTF_8));
    IllegalStateException malformed =
        assertThrows(
            IllegalStateException.class, () -> ColumnMapper.fromAliasStream(badJson, Map.of()));
    assertTrue(malformed.getMessage().contains("malformed JSON"));

    ByteArrayInputStream unknownTarget =
        new ByteArrayInputStream(
            "{\"aliases\":{\"col\":\"unknown_target\"}}".getBytes(StandardCharsets.UTF_8));
    IllegalStateException invalidMapping =
        assertThrows(
            IllegalStateException.class,
            () -> ColumnMapper.fromAliasStream(unknownTarget, Map.of()));
    assertTrue(invalidMapping.getMessage().contains("invalid alias mapping"));
  }
}
