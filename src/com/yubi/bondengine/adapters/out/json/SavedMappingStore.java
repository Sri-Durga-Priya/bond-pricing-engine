package com.yubi.bondengine.adapters.out.json;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.yubi.bondengine.adapters.out.csv.ColumnMapper;
import com.yubi.bondengine.adapters.out.csv.ColumnMapper.QuoteUnit;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Persists and retrieves Layer 4 user-confirmed column/unit mappings keyed by a deterministic
 * SHA-256 fingerprint of sorted normalized headers.
 */
public final class SavedMappingStore {

  public static final Path DEFAULT_STORE_PATH = Path.of("data", "saved_mappings.json");
  private static final ObjectMapper JSON =
      new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

  /** Persisted mapping bundle for a single normalized-header fingerprint. */
  @JsonIgnoreProperties(ignoreUnknown = true)
  public record SavedMappingEntry(
      String fingerprint,
      List<String> normalizedHeaders,
      Map<String, String> mappings,
      Map<String, QuoteUnit> units,
      String updatedAt) {

    public SavedMappingEntry {
      normalizedHeaders = normalizedHeaders == null ? List.of() : List.copyOf(normalizedHeaders);
      mappings = mappings == null ? Map.of() : Map.copyOf(mappings);
      units = units == null ? Map.of() : Map.copyOf(units);
    }
  }

  private final Path storePath;
  private final Map<String, SavedMappingEntry> entries = new LinkedHashMap<>();

  /** Creates an in-memory-only store (useful for isolated unit runs). */
  public SavedMappingStore() {
    this(null);
  }

  /** Creates a store backed by {@code storePath} (loaded if present on disk). */
  public SavedMappingStore(Path storePath) {
    this.storePath = storePath;
    loadIfExists();
  }

  /** Computes a deterministic SHA-256 fingerprint from sorted normalized field headers/paths. */
  public static String fingerprint(List<String> sourceFields) {
    List<String> normalized = normalizeSorted(sourceFields);
    String canonical = String.join("|", normalized);
    try {
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(md.digest(canonical.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 unavailable", ex);
    }
  }

  /** Looks up saved mappings for the normalized-header fingerprint of {@code sourceFields}. */
  public synchronized Optional<SavedMappingEntry> findByHeaders(List<String> sourceFields) {
    if (sourceFields == null || sourceFields.isEmpty()) {
      return Optional.empty();
    }
    return Optional.ofNullable(entries.get(fingerprint(sourceFields)));
  }

  /**
   * Saves confirmed field mappings and optional unit overrides under {@code sourceFields}' header
   * fingerprint (merging with any prior entry for the same fingerprint).
   */
  public synchronized SavedMappingEntry save(
      List<String> sourceFields,
      Map<String, String> confirmedMappingsBySource,
      Map<String, QuoteUnit> confirmedUnitsBySource)
      throws IOException {
    String fp = fingerprint(sourceFields);
    SavedMappingEntry existing = entries.get(fp);

    Map<String, String> mergedMappings = new LinkedHashMap<>();
    Map<String, QuoteUnit> mergedUnits = new LinkedHashMap<>();
    if (existing != null) {
      mergedMappings.putAll(existing.mappings());
      mergedUnits.putAll(existing.units());
    }

    if (confirmedMappingsBySource != null) {
      for (Map.Entry<String, String> e : confirmedMappingsBySource.entrySet()) {
        String normKey = normalizeKey(e.getKey());
        if (!normKey.isEmpty() && e.getValue() != null && !e.getValue().isBlank()) {
          mergedMappings.put(normKey, e.getValue().trim());
        }
      }
    }
    if (confirmedUnitsBySource != null) {
      for (Map.Entry<String, QuoteUnit> e : confirmedUnitsBySource.entrySet()) {
        String normKey = normalizeKey(e.getKey());
        if (!normKey.isEmpty() && e.getValue() != null) {
          mergedUnits.put(normKey, e.getValue());
        }
      }
    }

    SavedMappingEntry entry =
        new SavedMappingEntry(
            fp,
            normalizeSorted(sourceFields),
            mergedMappings,
            mergedUnits,
            Instant.now().toString());
    entries.put(fp, entry);
    persist();
    return entry;
  }

  private void loadIfExists() {
    if (storePath == null || !Files.exists(storePath)) {
      return;
    }
    try {
      SavedMappingFile parsed = JSON.readValue(storePath.toFile(), SavedMappingFile.class);
      if (parsed != null && parsed.entries() != null) {
        for (SavedMappingEntry entry : parsed.entries()) {
          if (entry != null && entry.fingerprint() != null && !entry.fingerprint().isBlank()) {
            entries.put(entry.fingerprint(), entry);
          }
        }
      }
    } catch (IOException ex) {
      throw new IllegalStateException("Failed to load saved mappings store from " + storePath, ex);
    }
  }

  private void persist() throws IOException {
    if (storePath == null) {
      return;
    }
    Path parent = storePath.getParent();
    if (parent != null) {
      Files.createDirectories(parent);
    }
    JSON.writeValue(storePath.toFile(), new SavedMappingFile(List.copyOf(entries.values())));
  }

  public static String normalizeKey(String sourceField) {
    if (sourceField == null) {
      return "";
    }
    int dotIdx = sourceField.lastIndexOf('.');
    String base = (dotIdx >= 0 && dotIdx + 1 < sourceField.length()) ? sourceField : sourceField;
    return ColumnMapper.normalizeHeader(base);
  }

  private static List<String> normalizeSorted(List<String> sourceFields) {
    if (sourceFields == null) {
      return List.of();
    }
    List<String> list = new ArrayList<>(sourceFields.size());
    for (String f : sourceFields) {
      String norm = ColumnMapper.normalizeHeader(f);
      if (!norm.isEmpty()) {
        list.add(norm);
      }
    }
    Collections.sort(list);
    return List.copyOf(list);
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  private record SavedMappingFile(List<SavedMappingEntry> entries) {}
}
