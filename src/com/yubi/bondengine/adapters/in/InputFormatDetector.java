package com.yubi.bondengine.adapters.in;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yubi.bondengine.adapters.in.CsvFileProfiler.FileKind;
import com.yubi.bondengine.adapters.in.CsvFileProfiler.FileProfile;
import com.yubi.bondengine.adapters.out.csv.ColumnMapper;
import com.yubi.bondengine.adapters.out.csv.CsvSupport;
import com.yubi.bondengine.domain.model.ErrorCode;
import com.yubi.bondengine.domain.model.ValidationError;
import java.io.IOException;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Classifies incoming payloads into {@link DetectedFormat} across JSON objects, JSON arrays, nested
 * JSON documents, NSE {@code cbm_trd} trade-sheet CSVs, and generic CSVs with recognized headers.
 *
 * <p>Does not invent or guess undocumented layouts (such as unverified NSE bond master CSV
 * schemas); unrecognized inputs return {@link DetectedFormat#UNKNOWN} with discovered
 * headers/paths.
 */
public final class InputFormatDetector {

  /** Supported structural input formats detected before alias resolution and normalization. */
  public enum DetectedFormat {
    JSON_OBJECT,
    JSON_ARRAY,
    NESTED_JSON,
    TRADE_SHEET_CSV,
    GENERIC_CSV,
    UNKNOWN
  }

  /** Immutable structural detection outcome. */
  public record DetectionResult(
      DetectedFormat format,
      FileKind csvFileKind,
      long recordCount,
      List<String> discoveredFields,
      List<String> recognizedCanonicalFields,
      boolean validSyntax,
      ValidationError error,
      String summaryMessage) {}

  private static final ObjectMapper JSON = new ObjectMapper();
  private final ColumnMapper columnMapper;
  private final CsvFileProfiler csvProfiler;

  public InputFormatDetector() {
    this(new ColumnMapper());
  }

  public InputFormatDetector(ColumnMapper columnMapper) {
    this.columnMapper = columnMapper;
    this.csvProfiler = new CsvFileProfiler(columnMapper);
  }

  /** Detects the format, record count, and discovered fields/paths of raw {@code content}. */
  public DetectionResult detect(String content) throws IOException {
    String clean = CsvSupport.stripBom(content);
    if (clean == null || clean.isBlank()) {
      String msg = "Input payload is empty.";
      return new DetectionResult(
          DetectedFormat.UNKNOWN,
          FileKind.UNKNOWN,
          0L,
          List.of(),
          List.of(),
          false,
          new ValidationError(null, "input", ErrorCode.MISSING_FIELD, msg),
          msg);
    }

    String trimmed = clean.trim();
    if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
      return detectJson(trimmed);
    }
    if (looksLikeMarkupOrHtml(trimmed)) {
      String msg = "Unsupported HTML/XML input; expected JSON or CSV.";
      return new DetectionResult(
          DetectedFormat.UNKNOWN,
          FileKind.UNKNOWN,
          0L,
          List.of(),
          List.of(),
          false,
          new ValidationError(null, "input", ErrorCode.UNSUPPORTED_FORMAT, msg),
          msg);
    }
    return detectCsv(clean);
  }

  private DetectionResult detectJson(String trimmedJson) {
    JsonNode root;
    try {
      root = JSON.readTree(trimmedJson);
    } catch (JsonProcessingException ex) {
      String msg = "Malformed JSON input: " + ex.getOriginalMessage();
      return new DetectionResult(
          DetectedFormat.UNKNOWN,
          null,
          0L,
          List.of(),
          List.of(),
          false,
          new ValidationError(null, "body", ErrorCode.UNSUPPORTED_FORMAT, msg),
          msg);
    }

    if (root == null || (!root.isObject() && !root.isArray())) {
      String msg = "JSON input must be an object or an array of objects.";
      return new DetectionResult(
          DetectedFormat.UNKNOWN,
          null,
          0L,
          List.of(),
          List.of(),
          false,
          new ValidationError(null, "body", ErrorCode.UNSUPPORTED_FORMAT, msg),
          msg);
    }

    Set<String> discoveredPaths = new LinkedHashSet<>();
    Set<String> recognized = new LinkedHashSet<>();
    boolean nested = false;
    long count;

    if (root.isObject()) {
      nested = hasNestedStructure(root);
      collectObjectPaths("", root, discoveredPaths);
      count = estimateObjectRecordCount(root);
      DetectedFormat fmt = nested ? DetectedFormat.NESTED_JSON : DetectedFormat.JSON_OBJECT;
      matchCanonicalPaths(discoveredPaths, recognized);
      String msg =
          fmt.name()
              + " detected with "
              + count
              + " record(s) and "
              + recognized.size()
              + " recognized field(s).";
      return new DetectionResult(
          fmt, null, count, List.copyOf(discoveredPaths), List.copyOf(recognized), true, null, msg);
    }

    // JSON array
    count = root.size();
    for (JsonNode elem : root) {
      if (elem.isObject()) {
        if (hasNestedStructure(elem)) {
          nested = true;
        }
        collectObjectPaths("", elem, discoveredPaths);
      } else if (!elem.isNull()) {
        nested = true;
      }
    }
    DetectedFormat fmt = nested ? DetectedFormat.NESTED_JSON : DetectedFormat.JSON_ARRAY;
    matchCanonicalPaths(discoveredPaths, recognized);
    String msg =
        fmt.name()
            + " detected with "
            + count
            + " record(s) and "
            + recognized.size()
            + " recognized field(s).";
    return new DetectionResult(
        fmt, null, count, List.copyOf(discoveredPaths), List.copyOf(recognized), true, null, msg);
  }

  private DetectionResult detectCsv(String content) throws IOException {
    FileProfile profile = csvProfiler.profileString(content);
    Set<String> recognized = new LinkedHashSet<>();
    for (String rawHeader : profile.rawHeaders()) {
      String canonical = columnMapper.canonicalFieldForHeader(rawHeader);
      if (canonical != null) {
        recognized.add(canonical);
      }
    }

    return switch (profile.kind()) {
      case TRADE_REPORT ->
          new DetectionResult(
              DetectedFormat.TRADE_SHEET_CSV,
              FileKind.TRADE_REPORT,
              profile.dataRows(),
              profile.rawHeaders(),
              List.copyOf(recognized),
              true,
              null,
              profile.summaryMessage());
      case BOND_MASTER, MARKET_QUOTES ->
          new DetectionResult(
              DetectedFormat.GENERIC_CSV,
              profile.kind(),
              profile.dataRows(),
              profile.rawHeaders(),
              List.copyOf(recognized),
              true,
              null,
              profile.summaryMessage());
      case UNKNOWN -> {
        Optional<String> headerErr =
            profile.rawHeaders().isEmpty()
                ? Optional.empty()
                : CsvSupport.validateHeaders(profile.rawHeaders());
        boolean syntaxValid = !profile.rawHeaders().isEmpty() && headerErr.isEmpty();
        String msg = headerErr.orElse(profile.summaryMessage());
        yield new DetectionResult(
            DetectedFormat.UNKNOWN,
            FileKind.UNKNOWN,
            profile.dataRows(),
            profile.rawHeaders(),
            List.copyOf(recognized),
            syntaxValid,
            new ValidationError(null, "csv", ErrorCode.UNSUPPORTED_FORMAT, msg),
            msg);
      }
    };
  }

  private void matchCanonicalPaths(Set<String> paths, Set<String> recognized) {
    for (String path : paths) {
      String direct = columnMapper.canonicalFieldForHeader(path);
      if (direct != null) {
        recognized.add(direct);
        continue;
      }
      int dotIdx = path.lastIndexOf('.');
      if (dotIdx >= 0 && dotIdx + 1 < path.length()) {
        String leaf = path.substring(dotIdx + 1);
        String leafMatch = columnMapper.canonicalFieldForHeader(leaf);
        if (leafMatch != null) {
          recognized.add(leafMatch);
        }
      }
    }
  }

  private static boolean hasNestedStructure(JsonNode objectNode) {
    Iterator<Map.Entry<String, JsonNode>> fields = objectNode.properties().iterator();
    while (fields.hasNext()) {
      JsonNode value = fields.next().getValue();
      if (value != null && (value.isObject() || value.isArray())) {
        return true;
      }
    }
    return false;
  }

  private static long estimateObjectRecordCount(JsonNode root) {
    long maxArrayCount = 0L;
    Iterator<Map.Entry<String, JsonNode>> fields = root.properties().iterator();
    while (fields.hasNext()) {
      JsonNode val = fields.next().getValue();
      if (val != null && val.isArray() && val.size() > 0 && val.get(0).isObject()) {
        maxArrayCount = Math.max(maxArrayCount, val.size());
      }
    }
    return maxArrayCount > 0 ? maxArrayCount : 1L;
  }

  private static void collectObjectPaths(String prefix, JsonNode node, Set<String> out) {
    if (node == null || node.isNull()) {
      return;
    }
    if (node.isObject()) {
      Iterator<Map.Entry<String, JsonNode>> fields = node.properties().iterator();
      while (fields.hasNext()) {
        Map.Entry<String, JsonNode> entry = fields.next();
        String path = prefix.isEmpty() ? entry.getKey() : prefix + "." + entry.getKey();
        JsonNode val = entry.getValue();
        if (val != null && (val.isObject() || val.isArray())) {
          collectObjectPaths(path, val, out);
        } else {
          out.add(path);
        }
      }
      return;
    }
    if (node.isArray()) {
      for (JsonNode item : node) {
        if (item != null && (item.isObject() || item.isArray())) {
          collectObjectPaths(prefix, item, out);
        } else if (!prefix.isEmpty()) {
          out.add(prefix);
        }
      }
    }
  }

  private static boolean looksLikeMarkupOrHtml(String trimmed) {
    String lower = trimmed.substring(0, Math.min(trimmed.length(), 64)).toLowerCase(Locale.ROOT);
    return lower.startsWith("<!doctype") || lower.startsWith("<html") || lower.startsWith("<?xml");
  }
}
