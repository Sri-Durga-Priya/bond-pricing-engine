package com.yubi.bondengine.adapters.out.csv;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yubi.bondengine.domain.validation.RawBondInput;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.apache.commons.csv.CSVRecord;

/**
 * Adapter mapping arbitrary CSV header column names to canonical fields.
 *
 * <p>Adapter pattern: loads normalized header aliases strictly from the packaged {@code
 * column_aliases.json} classpath resource (failing fast with no silent defaults if missing or
 * malformed) and resolves headers into O(1) index arrays once per CSV file.
 */
public final class ColumnMapper {

  public static final String ALIAS_RESOURCE_NAME = "column_aliases.json";

  public static final int FIELD_ISIN = 0;
  public static final int FIELD_ISSUE_DATE = 1;
  public static final int FIELD_MATURITY_DATE = 2;
  public static final int FIELD_FACE_VALUE = 3;
  public static final int FIELD_COUPON_TYPE = 4;
  public static final int FIELD_COUPON_RATE = 5;
  public static final int FIELD_FREQUENCY = 6;
  public static final int FIELD_DAY_COUNT = 7;
  public static final int FIELD_ROLL_CONVENTION = 8;
  public static final int FIELD_CALENDAR_ID = 9;
  public static final int FIELD_STUB_TYPE = 10;
  public static final int FIELD_CURRENCY = 11;
  public static final int FIELD_DISCOUNT_CURVE_ID = 12;
  public static final int FIELD_SPREAD_CURVE_ID = 13;
  public static final int FIELD_QUOTE_TYPE = 14;
  public static final int FIELD_QUOTE_VALUE = 15;
  public static final int FIELD_COUNT = 16;

  public static final String CANONICAL_CLEAN_PRICE = "clean_price";
  public static final String CANONICAL_VALUATION_DATE = "valuation_date";
  public static final String CANONICAL_LAST_TRADE_YIELD = "last_trade_yield";
  public static final String CANONICAL_LAST_TRADE_PRICE = "last_trade_price";
  public static final String CANONICAL_TRADE_COUNT = "trade_count";
  public static final String CANONICAL_TRADED_VALUE = "traded_value";
  public static final String CANONICAL_SECURITY_DESCRIPTION = "security_description";

  /** Unit convention for a numeric quote column at the adapter boundary. */
  public enum QuoteUnit {
    DECIMAL,
    PERCENT
  }

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Pattern NON_ALNUM = Pattern.compile("[^a-z0-9]+");
  private static final Pattern MULTI_SPACE = Pattern.compile("\\s+");
  private static final Set<String> TRAILING_UNITS =
      Set.of("rs", "inr", "pct", "percent", "percentage", "lacs", "lakhs", "cr", "crs");

  private static final Map<String, Integer> MASTER_CANONICAL_INDEX = buildMasterCanonicalIndex();
  private static final Set<String> ALL_CANONICAL_TARGETS = buildAllCanonicalTargets();

  private final Map<String, String> aliasToCanonical;
  private final Map<String, Integer> aliasToFieldIndex;
  private final Set<String> percentHeaders;

  /** Creates a mapper backed strictly by {@code column_aliases.json} on the classpath/JAR. */
  public ColumnMapper() {
    this(Map.of());
  }

  /** Creates a mapper backed by {@code column_aliases.json} plus custom overrides. */
  public ColumnMapper(Map<String, String> customAliases) {
    ConfigData loaded = loadConfigFromResource(ALIAS_RESOURCE_NAME);
    ConfigData merged = applyOverrides(loaded, customAliases);
    this.aliasToCanonical = merged.aliasToCanonical();
    this.aliasToFieldIndex = merged.aliasToFieldIndex();
    this.percentHeaders = merged.percentHeaders();
  }

  private ColumnMapper(ConfigData config) {
    this.aliasToCanonical = config.aliasToCanonical();
    this.aliasToFieldIndex = config.aliasToFieldIndex();
    this.percentHeaders = config.percentHeaders();
  }

  /** Builds a mapper strictly from an explicit alias config JSON stream (fails if null/invalid). */
  public static ColumnMapper fromAliasStream(InputStream in, Map<String, String> customAliases) {
    ConfigData base = parseConfigStream(in, "<stream>");
    return new ColumnMapper(applyOverrides(base, customAliases));
  }

  /** Loads custom header overrides from a JSON object file ({@code {"VendorCol": "isin"}}). */
  public static ColumnMapper fromJsonFile(Path jsonPath) throws IOException {
    Map<String, String> custom = JSON.readValue(jsonPath.toFile(), new TypeReference<>() {});
    return new ColumnMapper(custom);
  }

  /**
   * Normalizes CSV headers by trimming, lowercasing, stripping punctuation into spaces, collapsing
   * spaces, and stripping trailing unit markers such as {@code Rs.}, {@code INR}, or {@code %}.
   */
  public static String normalizeHeader(String raw) {
    if (raw == null) {
      return "";
    }
    String s = raw.trim().toLowerCase(Locale.ROOT);
    s = NON_ALNUM.matcher(s).replaceAll(" ");
    s = MULTI_SPACE.matcher(s).replaceAll(" ").trim();
    if (s.isEmpty()) {
      return "";
    }
    String[] parts = s.split(" ");
    int end = parts.length;
    while (end > 1 && TRAILING_UNITS.contains(parts[end - 1])) {
      end--;
    }
    if (end == parts.length) {
      return s;
    }
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < end; i++) {
      if (i > 0) {
        out.append(' ');
      }
      out.append(parts[i]);
    }
    return out.toString();
  }

  /** Normalizes ISIN values across adapters by trimming and uppercasing in {@link Locale#ROOT}. */
  public static String normalizeIsin(String raw) {
    return raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
  }

  /**
   * Resolves header names once into a fixed-size bond-master index array ({@code -1} if absent).
   */
  public int[] resolveHeaderIndices(List<String> headers) {
    int[] indices = new int[FIELD_COUNT];
    for (int i = 0; i < FIELD_COUNT; i++) {
      indices[i] = -1;
    }
    for (int colIdx = 0; colIdx < headers.size(); colIdx++) {
      Integer fieldIdx = aliasToFieldIndex.get(normalizeHeader(headers.get(colIdx)));
      if (fieldIdx != null && indices[fieldIdx] == -1) {
        indices[fieldIdx] = colIdx;
      }
    }
    return indices;
  }

  /**
   * Resolves all recognized canonical column names (bond master + trade/quote) to column indices.
   */
  public Map<String, Integer> resolveCanonicalColumns(List<String> headers) {
    Map<String, Integer> resolved = new HashMap<>();
    if (headers == null) {
      return Map.of();
    }
    for (int colIdx = 0; colIdx < headers.size(); colIdx++) {
      String canonical = canonicalFieldForHeader(headers.get(colIdx));
      if (canonical != null) {
        resolved.putIfAbsent(canonical, colIdx);
      }
    }
    return Map.copyOf(resolved);
  }

  /** Returns the canonical field name mapped to {@code rawHeader}, or {@code null} if unknown. */
  public String canonicalFieldForHeader(String rawHeader) {
    return aliasToCanonical.get(normalizeHeader(rawHeader));
  }

  /** Returns {@link QuoteUnit#PERCENT} when {@code rawHeader} denotes percentage units. */
  public QuoteUnit unitForHeader(String rawHeader) {
    if (rawHeader == null) {
      return QuoteUnit.DECIMAL;
    }
    String norm = normalizeHeader(rawHeader);
    if (percentHeaders.contains(norm) || rawHeader.contains("%")) {
      return QuoteUnit.PERCENT;
    }
    return QuoteUnit.DECIMAL;
  }

  /** Extracts a {@link RawBondInput} from {@code record} using pre-resolved header indices. */
  public static RawBondInput mapRecord(CSVRecord record, int[] indices) {
    return new RawBondInput(
        normalizeIsin(getCell(record, indices[FIELD_ISIN])),
        getCell(record, indices[FIELD_ISSUE_DATE]),
        getCell(record, indices[FIELD_MATURITY_DATE]),
        getCell(record, indices[FIELD_FACE_VALUE]),
        getCell(record, indices[FIELD_COUPON_TYPE]),
        getCell(record, indices[FIELD_COUPON_RATE]),
        getCell(record, indices[FIELD_FREQUENCY]),
        getCell(record, indices[FIELD_DAY_COUNT]),
        getCell(record, indices[FIELD_ROLL_CONVENTION]),
        getCell(record, indices[FIELD_CALENDAR_ID]),
        getCell(record, indices[FIELD_STUB_TYPE]),
        getCell(record, indices[FIELD_CURRENCY]),
        getCell(record, indices[FIELD_DISCOUNT_CURVE_ID]),
        getCell(record, indices[FIELD_SPREAD_CURVE_ID]),
        getCell(record, indices[FIELD_QUOTE_TYPE]),
        getCell(record, indices[FIELD_QUOTE_VALUE]));
  }

  private static String getCell(CSVRecord record, int colIdx) {
    if (colIdx < 0 || colIdx >= record.size()) {
      return "";
    }
    String val = record.get(colIdx);
    return val == null ? "" : val;
  }

  private static ConfigData loadConfigFromResource(String resourceName) {
    try (InputStream in = ColumnMapper.class.getResourceAsStream(resourceName)) {
      if (in == null) {
        throw new IllegalStateException(
            "Startup failed: missing required column alias config resource '"
                + resourceName
                + "' on classpath/JAR");
      }
      return parseConfigStream(in, resourceName);
    } catch (IOException ex) {
      throw new IllegalStateException(
          "Startup failed: unable to read column alias config resource '" + resourceName + "'", ex);
    }
  }

  private static ConfigData parseConfigStream(InputStream in, String sourceName) {
    if (in == null) {
      throw new IllegalStateException(
          "Startup failed: missing required column alias config '" + sourceName + "'");
    }
    JsonNode root;
    try {
      root = JSON.readTree(in);
    } catch (IOException ex) {
      throw new IllegalStateException(
          "Startup failed: malformed JSON in column alias config '" + sourceName + "'", ex);
    }
    if (root == null
        || !root.isObject()
        || !root.has("aliases")
        || !root.get("aliases").isObject()) {
      throw new IllegalStateException(
          "Startup failed: column alias config '"
              + sourceName
              + "' must contain an 'aliases' JSON object");
    }

    Map<String, String> aliasToCanonical = new HashMap<>();
    Map<String, Integer> aliasToFieldIndex = new HashMap<>();

    // Seed exact normalized canonical targets from MASTER_CANONICAL_INDEX / ALL_CANONICAL_TARGETS.
    for (String target : ALL_CANONICAL_TARGETS) {
      String normTarget = normalizeHeader(target);
      aliasToCanonical.put(normTarget, target);
      Integer idx = MASTER_CANONICAL_INDEX.get(target);
      if (idx != null) {
        aliasToFieldIndex.put(normTarget, idx);
      }
    }

    JsonNode aliasesNode = root.get("aliases");
    if (aliasesNode.isEmpty()) {
      throw new IllegalStateException(
          "Startup failed: column alias config '" + sourceName + "' defines no aliases");
    }
    Iterator<Map.Entry<String, JsonNode>> fields = aliasesNode.properties().iterator();
    while (fields.hasNext()) {
      Map.Entry<String, JsonNode> entry = fields.next();
      if (!entry.getValue().isTextual()) {
        throw new IllegalStateException(
            "Startup failed: alias target for '" + entry.getKey() + "' must be a string");
      }
      String normAlias = normalizeHeader(entry.getKey());
      String target = entry.getValue().asText().trim().toLowerCase(Locale.ROOT);
      if (normAlias.isEmpty() || !ALL_CANONICAL_TARGETS.contains(target)) {
        throw new IllegalStateException(
            "Startup failed: invalid alias mapping '" + entry.getKey() + "' -> '" + target + "'");
      }
      aliasToCanonical.put(normAlias, target);
      Integer idx = MASTER_CANONICAL_INDEX.get(target);
      if (idx != null) {
        aliasToFieldIndex.put(normAlias, idx);
      }
    }

    Set<String> percentHeaders = new HashSet<>();
    if (root.has("percentHeaders")) {
      JsonNode pctNode = root.get("percentHeaders");
      if (!pctNode.isArray()) {
        throw new IllegalStateException(
            "Startup failed: 'percentHeaders' in '" + sourceName + "' must be an array");
      }
      for (JsonNode item : pctNode) {
        if (!item.isTextual()) {
          throw new IllegalStateException(
              "Startup failed: 'percentHeaders' entries must be strings in '" + sourceName + "'");
        }
        String norm = normalizeHeader(item.asText());
        if (!norm.isEmpty()) {
          percentHeaders.add(norm);
        }
      }
    }
    return new ConfigData(
        Map.copyOf(aliasToCanonical), Map.copyOf(aliasToFieldIndex), Set.copyOf(percentHeaders));
  }

  private static ConfigData applyOverrides(ConfigData base, Map<String, String> customAliases) {
    if (customAliases == null || customAliases.isEmpty()) {
      return base;
    }
    Map<String, String> canonical = new HashMap<>(base.aliasToCanonical());
    Map<String, Integer> fieldIdx = new HashMap<>(base.aliasToFieldIndex());
    for (Map.Entry<String, String> entry : customAliases.entrySet()) {
      String normSource = normalizeHeader(entry.getKey());
      String rawTarget =
          entry.getValue() == null ? "" : entry.getValue().trim().toLowerCase(Locale.ROOT);
      if (!ALL_CANONICAL_TARGETS.contains(rawTarget)) {
        // Also allow canonical names with spaces/camelCase normalized via normalizeHeader.
        String fallback = canonical.get(normalizeHeader(entry.getValue()));
        if (fallback == null) {
          throw new IllegalArgumentException(
              "Unknown canonical field in column map: " + entry.getValue());
        }
        rawTarget = fallback;
      }
      canonical.put(normSource, rawTarget);
      Integer idx = MASTER_CANONICAL_INDEX.get(rawTarget);
      if (idx != null) {
        fieldIdx.put(normSource, idx);
      }
    }
    return new ConfigData(Map.copyOf(canonical), Map.copyOf(fieldIdx), base.percentHeaders());
  }

  private record ConfigData(
      Map<String, String> aliasToCanonical,
      Map<String, Integer> aliasToFieldIndex,
      Set<String> percentHeaders) {}

  private static Map<String, Integer> buildMasterCanonicalIndex() {
    Map<String, Integer> m = new HashMap<>();
    m.put("isin", FIELD_ISIN);
    m.put("issue_date", FIELD_ISSUE_DATE);
    m.put("maturity_date", FIELD_MATURITY_DATE);
    m.put("face_value", FIELD_FACE_VALUE);
    m.put("coupon_type", FIELD_COUPON_TYPE);
    m.put("coupon_rate", FIELD_COUPON_RATE);
    m.put("frequency", FIELD_FREQUENCY);
    m.put("day_count", FIELD_DAY_COUNT);
    m.put("roll_convention", FIELD_ROLL_CONVENTION);
    m.put("calendar_id", FIELD_CALENDAR_ID);
    m.put("stub_type", FIELD_STUB_TYPE);
    m.put("currency", FIELD_CURRENCY);
    m.put("discount_curve_id", FIELD_DISCOUNT_CURVE_ID);
    m.put("spread_curve_id", FIELD_SPREAD_CURVE_ID);
    m.put("quote_type", FIELD_QUOTE_TYPE);
    m.put("quote_value", FIELD_QUOTE_VALUE);
    return Map.copyOf(m);
  }

  private static Set<String> buildAllCanonicalTargets() {
    Set<String> s = new HashSet<>(MASTER_CANONICAL_INDEX.keySet());
    s.add(CANONICAL_CLEAN_PRICE);
    s.add(CANONICAL_VALUATION_DATE);
    s.add(CANONICAL_LAST_TRADE_YIELD);
    s.add(CANONICAL_LAST_TRADE_PRICE);
    s.add(CANONICAL_TRADE_COUNT);
    s.add(CANONICAL_TRADED_VALUE);
    s.add(CANONICAL_SECURITY_DESCRIPTION);
    return Set.copyOf(s);
  }
}
