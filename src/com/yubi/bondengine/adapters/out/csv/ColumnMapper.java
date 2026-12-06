package com.yubi.bondengine.adapters.out.csv;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yubi.bondengine.domain.validation.RawBondInput;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.commons.csv.CSVRecord;

/**
 * Adapter mapping arbitrary CSV header column names and JSON field paths to canonical fields.
 *
 * <p>Adapter pattern: loads normalized header aliases, ambiguous-alias rules, and percentage-unit
 * headers strictly from the packaged {@code column_aliases.json} classpath resource (failing fast
 * with no silent defaults if missing or malformed) and resolves headers into O(1) index arrays once
 * per CSV file.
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
  public static final String CANONICAL_DIRTY_PRICE = "dirty_price";
  public static final String CANONICAL_VALUATION_DATE = "valuation_date";
  public static final String CANONICAL_SETTLEMENT_DATE = "settlement_date";
  public static final String CANONICAL_LISTING_DATE = "listing_date";
  public static final String CANONICAL_LAST_TRADE_YIELD = "last_trade_yield";
  public static final String CANONICAL_LAST_TRADE_PRICE = "last_trade_price";
  public static final String CANONICAL_LAST_TRADE_VALUE = "last_trade_value";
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
  private static final Pattern CAMEL_LOWER_TO_UPPER = Pattern.compile("([a-z0-9])([A-Z])");
  private static final Pattern CAMEL_ACRONYM = Pattern.compile("([A-Z]+)([A-Z][a-z])");
  private static final Pattern HTML_NUMERIC_ENTITY = Pattern.compile("&#(x[0-9a-fA-F]+|\\d+);");
  private static final Set<String> TRAILING_UNITS =
      Set.of("rs", "inr", "in", "pct", "percent", "percentage", "lacs", "lakhs", "cr", "crs");

  private static final Map<String, Integer> MASTER_CANONICAL_INDEX = buildMasterCanonicalIndex();
  private static final Set<String> ALL_CANONICAL_TARGETS = buildAllCanonicalTargets();

  private final Map<String, String> aliasToCanonical;
  private final Map<String, Integer> aliasToFieldIndex;
  private final Map<String, List<String>> ambiguousAliases;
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
    this.ambiguousAliases = merged.ambiguousAliases();
    this.percentHeaders = merged.percentHeaders();
  }

  private ColumnMapper(ConfigData config) {
    this.aliasToCanonical = config.aliasToCanonical();
    this.aliasToFieldIndex = config.aliasToFieldIndex();
    this.ambiguousAliases = config.ambiguousAliases();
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
   * Decodes common HTML named and numeric entities (e.g. {@code &nbsp;}, {@code &amp;}, {@code
   * &#37;}, {@code &#x20;}) into plain characters before header normalization and unit detection.
   */
  public static String decodeHtmlEntities(String raw) {
    if (raw == null || raw.indexOf('&') < 0) {
      return raw == null ? "" : raw;
    }
    String decoded =
        raw.replace("&nbsp;", " ")
            .replace("&NBSP;", " ")
            .replace("&amp;", "&")
            .replace("&AMP;", "&")
            .replace("&quot;", "\"")
            .replace("&QUOT;", "\"")
            .replace("&apos;", "'")
            .replace("&APOS;", "'")
            .replace("&lt;", "<")
            .replace("&LT;", "<")
            .replace("&gt;", ">")
            .replace("&GT;", ">")
            .replace("&percent;", "%")
            .replace("&PERCENT;", "%");
    Matcher matcher = HTML_NUMERIC_ENTITY.matcher(decoded);
    StringBuilder sb = new StringBuilder(decoded.length());
    while (matcher.find()) {
      String token = matcher.group(1);
      int codePoint;
      try {
        codePoint =
            token.startsWith("x") || token.startsWith("X")
                ? Integer.parseInt(token.substring(1), 16)
                : Integer.parseInt(token, 10);
      } catch (NumberFormatException ex) {
        codePoint = ' ';
      }
      String replacement =
          (codePoint >= 32 && codePoint <= 0x10FFFF && Character.isValidCodePoint(codePoint))
              ? Character.toString(codePoint)
              : " ";
      matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
    }
    matcher.appendTail(sb);
    return sb.toString();
  }

  /**
   * Normalizes CSV headers and JSON keys by decoding HTML entities, splitting camelCase boundaries,
   * trimming, lowercasing, replacing punctuation and underscores with spaces, collapsing spaces,
   * and stripping trailing unit markers.
   */
  public static String normalizeHeader(String raw) {
    if (raw == null) {
      return "";
    }
    String s = decodeHtmlEntities(raw).trim();
    s = CAMEL_ACRONYM.matcher(s).replaceAll("$1 $2");
    s = CAMEL_LOWER_TO_UPPER.matcher(s).replaceAll("$1 $2");
    s = s.toLowerCase(Locale.ROOT);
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

  /**
   * Resolves a flat header or nested dot-path (e.g. {@code "terms.couponRate"}) to a canonical
   * target, checking the full path first and falling back to the leaf segment.
   */
  public String canonicalFieldForPath(String rawHeaderOrPath) {
    String direct = canonicalFieldForHeader(rawHeaderOrPath);
    if (direct != null) {
      return direct;
    }
    if (rawHeaderOrPath != null) {
      int dotIdx = rawHeaderOrPath.lastIndexOf('.');
      if (dotIdx >= 0 && dotIdx + 1 < rawHeaderOrPath.length()) {
        return canonicalFieldForHeader(rawHeaderOrPath.substring(dotIdx + 1));
      }
    }
    return null;
  }

  /**
   * Returns candidate canonical targets when a single ambiguous header/leaf matches multiple
   * targets (e.g. {@code "rate" -> ["coupon_rate", "quote_value"]}), or empty if unambiguous.
   */
  public List<String> ambiguousTargetsForPath(String rawHeaderOrPath) {
    if (rawHeaderOrPath == null) {
      return List.of();
    }
    String directNorm = normalizeHeader(rawHeaderOrPath);
    if (aliasToCanonical.containsKey(directNorm)) {
      return List.of();
    }
    List<String> directAmbig = ambiguousAliases.get(directNorm);
    if (directAmbig != null) {
      return directAmbig;
    }
    int dotIdx = rawHeaderOrPath.lastIndexOf('.');
    if (dotIdx >= 0 && dotIdx + 1 < rawHeaderOrPath.length()) {
      String leaf = rawHeaderOrPath.substring(dotIdx + 1);
      String leafNorm = normalizeHeader(leaf);
      if (aliasToCanonical.containsKey(leafNorm)) {
        return List.of();
      }
      List<String> leafAmbig = ambiguousAliases.get(leafNorm);
      if (leafAmbig != null) {
        return leafAmbig;
      }
    }
    return List.of();
  }

  /** Returns {@code true} iff {@code rawTarget} names a known canonical target field. */
  public boolean isKnownTarget(String rawTarget) {
    return rawTarget != null
        && ALL_CANONICAL_TARGETS.contains(rawTarget.trim().toLowerCase(Locale.ROOT));
  }

  /** Result of Layer 2 fuzzy header token-overlap matching. */
  public record FuzzyCandidate(String target, String matchedAlias, double score) {}

  /** Best candidate and any competing candidates from fuzzy header token overlap. */
  public record FuzzyMatchResult(
      String bestTarget, double bestScore, String matchedAlias, List<FuzzyCandidate> candidates) {}

  /** Resolves a flat header or nested dot-path via Layer 2 fuzzy token overlap against aliases. */
  public FuzzyMatchResult fuzzyMatchForPath(String rawHeaderOrPath) {
    if (rawHeaderOrPath == null || rawHeaderOrPath.isBlank()) {
      return new FuzzyMatchResult(null, 0.0, null, List.of());
    }
    FuzzyMatchResult direct = fuzzyMatchSingleHeader(rawHeaderOrPath);
    int dotIdx = rawHeaderOrPath.lastIndexOf('.');
    if (dotIdx >= 0 && dotIdx + 1 < rawHeaderOrPath.length()) {
      FuzzyMatchResult leaf = fuzzyMatchSingleHeader(rawHeaderOrPath.substring(dotIdx + 1));
      if (leaf.bestScore() > direct.bestScore()) {
        return leaf;
      }
    }
    return direct;
  }

  private FuzzyMatchResult fuzzyMatchSingleHeader(String rawHeader) {
    String norm = normalizeHeader(rawHeader);
    if (norm.isEmpty()) {
      return new FuzzyMatchResult(null, 0.0, null, List.of());
    }
    Set<String> headerTokens = Set.of(norm.split(" "));
    Map<String, FuzzyCandidate> bestByTarget = new HashMap<>();

    for (Map.Entry<String, String> entry : aliasToCanonical.entrySet()) {
      String aliasNorm = entry.getKey();
      String target = entry.getValue();
      if (aliasNorm.isEmpty()) {
        continue;
      }
      Set<String> aliasTokens = Set.of(aliasNorm.split(" "));
      Set<String> overlap = new HashSet<>();
      for (String tok : headerTokens) {
        if (aliasTokens.contains(tok)) {
          overlap.add(tok);
        }
      }
      if (overlap.isEmpty()) {
        continue;
      }
      double f1 = (2.0 * overlap.size()) / (headerTokens.size() + aliasTokens.size());

      // Never auto-pick one target if the ONLY overlapping word is a known ambiguous root.
      if (overlap.size() == 1) {
        String only = overlap.iterator().next();
        List<String> ambigTargets = ambiguousAliases.get(only);
        if (ambigTargets != null && !ambigTargets.isEmpty()) {
          for (String ambTarget : ambigTargets) {
            bestByTarget.merge(
                ambTarget,
                new FuzzyCandidate(ambTarget, only, f1),
                (a, b) -> b.score() > a.score() ? b : a);
          }
          continue;
        }
      }

      bestByTarget.merge(
          target,
          new FuzzyCandidate(target, aliasNorm, f1),
          (a, b) -> b.score() > a.score() ? b : a);
    }

    if (bestByTarget.isEmpty()) {
      return new FuzzyMatchResult(null, 0.0, null, List.of());
    }
    List<FuzzyCandidate> sorted = new ArrayList<>(bestByTarget.values());
    sorted.sort((a, b) -> {
      int cmp = Double.compare(b.score(), a.score());
      return cmp != 0 ? cmp : a.target().compareTo(b.target());
    });
    FuzzyCandidate top = sorted.get(0);
    return new FuzzyMatchResult(top.target(), top.score(), top.matchedAlias(), List.copyOf(sorted));
  }

  /** Returns {@code true} when {@code rawHeader} explicitly declares '%' or 'decimal' unit. */
  public static boolean hasExplicitUnitMarker(String rawHeader) {
    if (rawHeader == null || rawHeader.isBlank()) {
      return false;
    }
    String decoded = decodeHtmlEntities(rawHeader).toLowerCase(Locale.ROOT);
    if (decoded.contains("%")) {
      return true;
    }
    String spaced = NON_ALNUM.matcher(decoded).replaceAll(" ").trim();
    for (String tok : spaced.split("\\s+")) {
      if ("pct".equals(tok)
          || "percent".equals(tok)
          || "percentage".equals(tok)
          || "decimal".equals(tok)
          || "dec".equals(tok)) {
        return true;
      }
    }
    return false;
  }

  /** Returns {@link QuoteUnit#PERCENT} when {@code rawHeader} (or leaf path) denotes percentage. */
  public QuoteUnit unitForHeader(String rawHeader) {
    if (rawHeader == null) {
      return QuoteUnit.DECIMAL;
    }
    String decoded = decodeHtmlEntities(rawHeader);
    if (decoded.contains("%")) {
      return QuoteUnit.PERCENT;
    }
    String norm = normalizeHeader(decoded);
    if (percentHeaders.contains(norm)) {
      return QuoteUnit.PERCENT;
    }
    int dotIdx = decoded.lastIndexOf('.');
    if (dotIdx >= 0 && dotIdx + 1 < decoded.length()) {
      String leafNorm = normalizeHeader(decoded.substring(dotIdx + 1));
      if (percentHeaders.contains(leafNorm)) {
        return QuoteUnit.PERCENT;
      }
    }
    return QuoteUnit.DECIMAL;
  }

  /**
   * Extracts a scalar value from nested {@link JsonNode} by dot-separated path (e.g. {@code a.b}).
   */
  public static String extractNestedJsonValue(JsonNode root, String dotPath) {
    if (root == null || dotPath == null || dotPath.isBlank()) {
      return "";
    }
    JsonNode cursor = root;
    String[] segments = dotPath.split("\\.");
    for (String seg : segments) {
      if (cursor == null || cursor.isNull() || cursor.isMissingNode()) {
        return "";
      }
      cursor = cursor.get(seg);
    }
    if (cursor == null
        || cursor.isNull()
        || cursor.isMissingNode()
        || cursor.isObject()
        || cursor.isArray()) {
      return "";
    }
    return cursor.asText("");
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

    Map<String, List<String>> ambiguousAliases = parseAmbiguousAliases(root, sourceName);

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
        Map.copyOf(aliasToCanonical),
        Map.copyOf(aliasToFieldIndex),
        Map.copyOf(ambiguousAliases),
        Set.copyOf(percentHeaders));
  }

  private static Map<String, List<String>> parseAmbiguousAliases(JsonNode root, String sourceName) {
    Map<String, List<String>> result = new HashMap<>();
    if (!root.has("ambiguousAliases")) {
      return result;
    }
    JsonNode node = root.get("ambiguousAliases");
    if (!node.isObject()) {
      throw new IllegalStateException(
          "Startup failed: 'ambiguousAliases' in '" + sourceName + "' must be a JSON object");
    }
    Iterator<Map.Entry<String, JsonNode>> entries = node.properties().iterator();
    while (entries.hasNext()) {
      Map.Entry<String, JsonNode> entry = entries.next();
      if (!entry.getValue().isArray() || entry.getValue().size() < 2) {
        throw new IllegalStateException(
            "Startup failed: ambiguousAliases entry '"
                + entry.getKey()
                + "' must list at least 2 candidate targets");
      }
      List<String> targets = new ArrayList<>();
      for (JsonNode item : entry.getValue()) {
        if (!item.isTextual()) {
          throw new IllegalStateException(
              "Startup failed: ambiguousAliases candidate must be string in '" + sourceName + "'");
        }
        String target = item.asText().trim().toLowerCase(Locale.ROOT);
        if (!ALL_CANONICAL_TARGETS.contains(target)) {
          throw new IllegalStateException(
              "Startup failed: unknown ambiguousAliases target '" + target + "'");
        }
        targets.add(target);
      }
      result.put(normalizeHeader(entry.getKey()), List.copyOf(targets));
    }
    return result;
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
    return new ConfigData(
        Map.copyOf(canonical),
        Map.copyOf(fieldIdx),
        base.ambiguousAliases(),
        base.percentHeaders());
  }

  private record ConfigData(
      Map<String, String> aliasToCanonical,
      Map<String, Integer> aliasToFieldIndex,
      Map<String, List<String>> ambiguousAliases,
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
    s.add(CANONICAL_DIRTY_PRICE);
    s.add(CANONICAL_VALUATION_DATE);
    s.add(CANONICAL_SETTLEMENT_DATE);
    s.add(CANONICAL_LISTING_DATE);
    s.add(CANONICAL_LAST_TRADE_YIELD);
    s.add(CANONICAL_LAST_TRADE_PRICE);
    s.add(CANONICAL_LAST_TRADE_VALUE);
    s.add(CANONICAL_TRADE_COUNT);
    s.add(CANONICAL_TRADED_VALUE);
    s.add(CANONICAL_SECURITY_DESCRIPTION);
    return Set.copyOf(s);
  }
}
