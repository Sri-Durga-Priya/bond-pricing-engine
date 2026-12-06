package com.yubi.bondengine.adapters.out.csv;

import com.yubi.bondengine.adapters.out.csv.ColumnMapper.FuzzyCandidate;
import com.yubi.bondengine.adapters.out.csv.ColumnMapper.FuzzyMatchResult;
import com.yubi.bondengine.adapters.out.csv.ColumnMapper.QuoteUnit;
import com.yubi.bondengine.adapters.out.json.SavedMappingStore;
import com.yubi.bondengine.adapters.out.json.SavedMappingStore.SavedMappingEntry;
import com.yubi.bondengine.domain.dates.HolidayCalendar;
import com.yubi.bondengine.domain.daycount.DayCountRegistry;
import com.yubi.bondengine.domain.model.ErrorCode;
import com.yubi.bondengine.domain.model.ValidationError;
import com.yubi.bondengine.domain.validation.ImportValidator;
import com.yubi.bondengine.domain.validation.IsinValidator;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Resolves input CSV headers or nested JSON paths into canonical fields using four deterministic
 * layers in order: (1) exact alias match, (2) fuzzy header token overlap, (3) content inference on
 * sample values, and (4) saved mappings keyed by normalized-header fingerprint.
 *
 * <p>Never picks silently on ambiguity ({@link ErrorCode#AMBIGUOUS_MAPPING}), never fabricates or
 * auto-infers {@code issue_date}, {@code frequency}, {@code day_count}, or {@code settlementLag},
 * and flags unit ambiguity on rate/yield columns lacking an explicit '%'/'decimal' header cue when
 * values suggest percentage units.
 */
public final class AliasMappingResolver {

  public static final String TARGET_IGNORE = "IGNORE";
  private static final double FUZZY_HIGH_THRESHOLD = 0.75;
  private static final double FUZZY_MEDIUM_THRESHOLD = 0.45;
  private static final double FUZZY_MARGIN = 0.15;
  private static final double CONTENT_HIGH_THRESHOLD = 0.80;
  private static final java.util.regex.Pattern OPAQUE_HEADER_PATTERN =
      java.util.regex.Pattern.compile("^(?:col|column|field|attr|var|f|c)(?:\\s*\\d+|\\d+)$");
  private static final Set<String> RATE_OR_YIELD_TARGETS =
      Set.of("coupon_rate", "quote_value", ColumnMapper.CANONICAL_LAST_TRADE_YIELD);
  private static final Set<String> KNOWN_CURRENCIES = Set.of("INR", "USD", "EUR", "GBP", "JPY");

  /** Deterministic layer that produced a column's mapping or suggestion. */
  public enum MappingLayer {
    CONFIRMED_OVERRIDE,
    EXACT_ALIAS,
    FUZZY_HEADER,
    CONTENT_INFERENCE,
    SAVED_MAPPING,
    UNMAPPED
  }

  /** Per-column mapping telemetry, confidence score/badge, evidence, and unit status. */
  public record FieldMappingDetail(
      int columnIndex,
      String sourceField,
      String canonicalTarget,
      MappingLayer layer,
      double confidenceScore,
      String confidenceBadge,
      String evidence,
      List<String> candidates,
      QuoteUnit unit,
      boolean unitAmbiguous,
      boolean requiresConfirmation) {

    public FieldMappingDetail {
      candidates = candidates == null ? List.of() : List.copyOf(candidates);
      unit = unit == null ? QuoteUnit.DECIMAL : unit;
    }
  }

  /** Outcome of resolving source fields/paths with optional confirmation overrides. */
  public record MappingResolution(
      Map<String, String> sourceToTarget,
      Map<String, String> targetToSource,
      Map<String, String> confirmedMappings,
      Map<String, QuoteUnit> sourceUnits,
      List<ValidationError> errors,
      List<FieldMappingDetail> details,
      String headerFingerprint,
      boolean usedSavedMappings) {

    public MappingResolution {
      sourceToTarget = sourceToTarget == null ? Map.of() : Map.copyOf(sourceToTarget);
      targetToSource = targetToSource == null ? Map.of() : Map.copyOf(targetToSource);
      confirmedMappings = confirmedMappings == null ? Map.of() : Map.copyOf(confirmedMappings);
      sourceUnits = sourceUnits == null ? Map.of() : Map.copyOf(sourceUnits);
      errors = errors == null ? List.of() : List.copyOf(errors);
      details = details == null ? List.of() : List.copyOf(details);
    }

    public MappingResolution(
        Map<String, String> sourceToTarget,
        Map<String, String> targetToSource,
        Map<String, String> confirmedMappings,
        Map<String, QuoteUnit> sourceUnits,
        List<ValidationError> errors) {
      this(
          sourceToTarget,
          targetToSource,
          confirmedMappings,
          sourceUnits,
          errors,
          List.of(),
          "",
          false);
    }

    public boolean hasErrors() {
      return !errors.isEmpty();
    }
  }

  private record ContentInference(
      String autoTarget,
      double confidence,
      String badge,
      String evidence,
      List<String> suggestedCandidates,
      boolean requiresConfirmation) {}

  private record UnitCheck(boolean ambiguous, String evidence) {}

  private final ColumnMapper columnMapper;

  public AliasMappingResolver() {
    this(new ColumnMapper());
  }

  public AliasMappingResolver(ColumnMapper columnMapper) {
    this.columnMapper = columnMapper;
  }

  /** Backward-compatible 2-arg resolver without sample values or saved mapping store. */
  public MappingResolution resolve(List<String> sourceFields, Map<String, String> confirmMappings) {
    return resolve(sourceFields, Map.of(), null, confirmMappings, Map.of(), null);
  }

  /** Full 4-layer resolver supporting sample content inference, unit checks, and saved reuse. */
  public MappingResolution resolve(
      List<String> sourceFields,
      Map<String, List<String>> sampleValuesBySource,
      HolidayCalendar calendar,
      Map<String, String> confirmMappings,
      Map<String, QuoteUnit> confirmUnits,
      SavedMappingStore savedStore) {
    List<String> safeSources = sourceFields == null ? List.of() : sourceFields;
    Map<String, List<String>> safeSamples =
        sampleValuesBySource == null ? Map.of() : sampleValuesBySource;
    Map<String, String> safeConfirms = confirmMappings == null ? Map.of() : confirmMappings;
    Map<String, QuoteUnit> safeConfirmUnits = confirmUnits == null ? Map.of() : confirmUnits;
    String fingerprint = SavedMappingStore.fingerprint(safeSources);

    Map<String, String> exactByNormalized = new LinkedHashMap<>();
    for (String src : safeSources) {
      if (src != null) {
        exactByNormalized.putIfAbsent(ColumnMapper.normalizeHeader(src), src);
      }
    }

    List<ValidationError> errors = new ArrayList<>();
    Map<String, String> activeOverridesByExactSource = new LinkedHashMap<>();
    Map<String, QuoteUnit> explicitUnitByExactSource = new LinkedHashMap<>();
    Map<String, String> echoedConfirms = new LinkedHashMap<>();

    parseExplicitOverrides(
        safeConfirms,
        safeConfirmUnits,
        safeSources,
        exactByNormalized,
        errors,
        activeOverridesByExactSource,
        explicitUnitByExactSource,
        echoedConfirms);

    Optional<SavedMappingEntry> savedOpt =
        savedStore == null ? Optional.empty() : savedStore.findByHeaders(safeSources);
    boolean usedSavedMappings = false;

    Map<String, String> provisionalSourceToTarget = new LinkedHashMap<>();
    Map<String, QuoteUnit> sourceUnits = new LinkedHashMap<>();
    Map<String, List<String>> candidatesByTarget = new LinkedHashMap<>();
    Map<String, FieldMappingDetail> detailBySource = new LinkedHashMap<>();

    int colIdx = 0;
    for (String src : safeSources) {
      if (src == null) {
        continue;
      }
      colIdx++;
      List<String> samples = safeSamples.getOrDefault(src, List.of());

      QuoteUnit unit = explicitUnitByExactSource.get(src);
      boolean hasExplicitUnit = unit != null;
      if (!hasExplicitUnit && savedOpt.isPresent()) {
        QuoteUnit savedUnit = savedOpt.get().units().get(SavedMappingStore.normalizeKey(src));
        if (savedUnit != null) {
          unit = savedUnit;
          hasExplicitUnit = true;
          usedSavedMappings = true;
        }
      }
      if (unit == null) {
        unit = columnMapper.unitForHeader(src);
      }
      sourceUnits.put(src, unit);

      String explicitOverride = activeOverridesByExactSource.get(src);
      if (explicitOverride != null) {
        if (TARGET_IGNORE.equals(explicitOverride)) {
          detailBySource.put(
              src,
              new FieldMappingDetail(
                  colIdx,
                  src,
                  TARGET_IGNORE,
                  MappingLayer.CONFIRMED_OVERRIDE,
                  1.0,
                  "CONFIRMED",
                  "Explicitly ignored by user override",
                  List.of(),
                  unit,
                  false,
                  false));
          continue;
        }
        provisionalSourceToTarget.put(src, explicitOverride);
        candidatesByTarget.computeIfAbsent(explicitOverride, k -> new ArrayList<>()).add(src);
        UnitCheck uc = checkUnitAmbiguity(src, explicitOverride, samples, hasExplicitUnit, errors);
        detailBySource.put(
            src,
            new FieldMappingDetail(
                colIdx,
                src,
                explicitOverride,
                MappingLayer.CONFIRMED_OVERRIDE,
                1.0,
                uc.ambiguous() ? "AMBIGUOUS" : "CONFIRMED",
                uc.ambiguous() ? uc.evidence() : "Confirmed override -> " + explicitOverride,
                List.of(),
                unit,
                uc.ambiguous(),
                uc.ambiguous()));
        continue;
      }

      // Layer 1: Exact alias match & known ambiguous roots
      List<String> oneToMany = columnMapper.ambiguousTargetsForPath(src);
      String exactTarget = oneToMany.isEmpty() ? columnMapper.canonicalFieldForPath(src) : null;

      // Layer 2: Fuzzy header token overlap (when Layer 1 has no match)
      FuzzyMatchResult fuzzy =
          (exactTarget == null && oneToMany.isEmpty()) ? columnMapper.fuzzyMatchForPath(src) : null;

      // Layer 3: Content inference (when Layers 1 & 2 did not reach a unique high-confidence match)
      boolean fuzzyResolved =
          fuzzy != null
              && fuzzy.bestScore() >= FUZZY_HIGH_THRESHOLD
              && competingFuzzyTargets(fuzzy).size() == 1;
      ContentInference inferred =
          (exactTarget == null && oneToMany.isEmpty() && !fuzzyResolved)
              ? inferFromSamples(colIdx, src, samples, calendar)
              : null;

      // Layer 4: Saved mapping reuse (keyed by normalized-header fingerprint)
      String savedTarget =
          savedOpt.isPresent()
              ? savedOpt.get().mappings().get(SavedMappingStore.normalizeKey(src))
              : null;
      if (savedTarget != null && !savedTarget.isBlank()) {
        String normSaved = savedTarget.trim();
        if (TARGET_IGNORE.equalsIgnoreCase(normSaved)) {
          usedSavedMappings = true;
          echoedConfirms.putIfAbsent(src, TARGET_IGNORE);
          detailBySource.put(
              src,
              new FieldMappingDetail(
                  colIdx,
                  src,
                  TARGET_IGNORE,
                  MappingLayer.SAVED_MAPPING,
                  1.0,
                  "SAVED",
                  "Saved IGNORE reused (header fingerprint " + shortFp(fingerprint) + ")",
                  List.of(),
                  unit,
                  false,
                  false));
          continue;
        }
        if (columnMapper.isKnownTarget(normSaved)) {
          String canonSaved = normSaved.toLowerCase(Locale.ROOT);
          usedSavedMappings = true;
          echoedConfirms.putIfAbsent(src, canonSaved);
          provisionalSourceToTarget.put(src, canonSaved);
          candidatesByTarget.computeIfAbsent(canonSaved, k -> new ArrayList<>()).add(src);
          UnitCheck uc = checkUnitAmbiguity(src, canonSaved, samples, hasExplicitUnit, errors);
          detailBySource.put(
              src,
              new FieldMappingDetail(
                  colIdx,
                  src,
                  canonSaved,
                  MappingLayer.SAVED_MAPPING,
                  1.0,
                  uc.ambiguous() ? "AMBIGUOUS" : "SAVED",
                  uc.ambiguous()
                      ? uc.evidence()
                      : "Reused saved mapping (fingerprint " + shortFp(fingerprint) + ")",
                  List.of(),
                  unit,
                  uc.ambiguous(),
                  uc.ambiguous()));
          continue;
        }
      }

      // Emit result from Layers 1 -> 2 -> 3
      if (!oneToMany.isEmpty()) {
        errors.add(
            new ValidationError(
                null,
                src,
                ErrorCode.AMBIGUOUS_MAPPING,
                "Source field '"
                    + src
                    + "' matches multiple targets "
                    + oneToMany
                    + ". Confirm mapping explicitly via confirmMappings/--column-map."));
        detailBySource.put(
            src,
            new FieldMappingDetail(
                colIdx,
                src,
                null,
                MappingLayer.EXACT_ALIAS,
                0.5,
                "AMBIGUOUS",
                "Ambiguous alias '" + ColumnMapper.normalizeHeader(src) + "' -> " + oneToMany,
                oneToMany,
                unit,
                false,
                true));
        continue;
      }

      if (exactTarget != null) {
        provisionalSourceToTarget.put(src, exactTarget);
        candidatesByTarget.computeIfAbsent(exactTarget, k -> new ArrayList<>()).add(src);
        UnitCheck uc = checkUnitAmbiguity(src, exactTarget, samples, hasExplicitUnit, errors);
        detailBySource.put(
            src,
            new FieldMappingDetail(
                colIdx,
                src,
                exactTarget,
                MappingLayer.EXACT_ALIAS,
                1.0,
                uc.ambiguous() ? "AMBIGUOUS" : "HIGH",
                uc.ambiguous()
                    ? uc.evidence()
                    : "Exact alias match '" + ColumnMapper.normalizeHeader(src) + "'",
                List.of(),
                unit,
                uc.ambiguous(),
                uc.ambiguous()));
        continue;
      }

      if (fuzzyResolved) {
        String target = fuzzy.bestTarget();
        provisionalSourceToTarget.put(src, target);
        candidatesByTarget.computeIfAbsent(target, k -> new ArrayList<>()).add(src);
        UnitCheck uc = checkUnitAmbiguity(src, target, samples, hasExplicitUnit, errors);
        detailBySource.put(
            src,
            new FieldMappingDetail(
                colIdx,
                src,
                target,
                MappingLayer.FUZZY_HEADER,
                roundScore(fuzzy.bestScore()),
                uc.ambiguous() ? "AMBIGUOUS" : "HIGH",
                uc.ambiguous()
                    ? uc.evidence()
                    : String.format(
                        Locale.ROOT,
                        "Fuzzy header overlap %.2f with '%s'",
                        fuzzy.bestScore(),
                        fuzzy.matchedAlias()),
                List.of(),
                unit,
                uc.ambiguous(),
                uc.ambiguous()));
        continue;
      }

      if (fuzzy != null && fuzzy.bestScore() >= FUZZY_MEDIUM_THRESHOLD) {
        List<String> competing = competingFuzzyTargets(fuzzy);
        if (competing.size() >= 2) {
          errors.add(
              new ValidationError(
                  null,
                  src,
                  ErrorCode.AMBIGUOUS_MAPPING,
                  "Source field '"
                      + src
                      + "' fuzzy-matches multiple targets "
                      + competing
                      + ". Confirm mapping explicitly."));
          detailBySource.put(
              src,
              new FieldMappingDetail(
                  colIdx,
                  src,
                  null,
                  MappingLayer.FUZZY_HEADER,
                  roundScore(fuzzy.bestScore()),
                  "AMBIGUOUS",
                  String.format(
                      Locale.ROOT,
                      "Competing fuzzy header candidates %s (score %.2f)",
                      competing,
                      fuzzy.bestScore()),
                  competing,
                  unit,
                  false,
                  true));
          continue;
        }
      }

      if (inferred != null) {
        if (inferred.autoTarget() != null) {
          provisionalSourceToTarget.put(src, inferred.autoTarget());
          candidatesByTarget
              .computeIfAbsent(inferred.autoTarget(), k -> new ArrayList<>())
              .add(src);
          detailBySource.put(
              src,
              new FieldMappingDetail(
                  colIdx,
                  src,
                  inferred.autoTarget(),
                  MappingLayer.CONTENT_INFERENCE,
                  roundScore(inferred.confidence()),
                  inferred.badge(),
                  inferred.evidence(),
                  List.of(),
                  unit,
                  false,
                  false));
          continue;
        }
        // Layer 3 date-shape or opaque/numeric multi-candidate requiring confirmation.
        if (inferred.requiresConfirmation() && inferred.suggestedCandidates().size() > 1) {
          errors.add(
              new ValidationError(null, src, ErrorCode.AMBIGUOUS_MAPPING, inferred.evidence()));
          detailBySource.put(
              src,
              new FieldMappingDetail(
                  colIdx,
                  src,
                  null,
                  MappingLayer.CONTENT_INFERENCE,
                  roundScore(inferred.confidence()),
                  "AMBIGUOUS",
                  inferred.evidence(),
                  inferred.suggestedCandidates(),
                  unit,
                  false,
                  true));
          continue;
        }
        detailBySource.put(
            src,
            new FieldMappingDetail(
                colIdx,
                src,
                null,
                MappingLayer.CONTENT_INFERENCE,
                roundScore(inferred.confidence()),
                inferred.badge(),
                inferred.evidence(),
                inferred.suggestedCandidates(),
                unit,
                false,
                inferred.requiresConfirmation()));
        continue;
      }

      // Low confidence / unmapped
      String lowEvidence =
          (fuzzy != null && fuzzy.bestScore() >= FUZZY_MEDIUM_THRESHOLD)
              ? String.format(
                  Locale.ROOT,
                  "Low-confidence fuzzy match '%s' (score %.2f); left unmapped",
                  fuzzy.bestTarget(),
                  fuzzy.bestScore())
              : "No confident alias or content signal; unmapped";
      detailBySource.put(
          src,
          new FieldMappingDetail(
              colIdx,
              src,
              null,
              MappingLayer.UNMAPPED,
              fuzzy != null ? roundScore(fuzzy.bestScore()) : 0.0,
              "LOW",
              lowEvidence,
              (fuzzy != null && fuzzy.bestTarget() != null)
                  ? List.of(fuzzy.bestTarget())
                  : List.of(),
              unit,
              false,
              false));
    }

    Map<String, String> finalSourceToTarget = new LinkedHashMap<>();
    Map<String, String> finalTargetToSource = new LinkedHashMap<>();

    for (Map.Entry<String, List<String>> entry : candidatesByTarget.entrySet()) {
      String target = entry.getKey();
      List<String> candidates = entry.getValue();
      if (candidates.size() == 1) {
        String winner = candidates.get(0);
        finalSourceToTarget.put(winner, target);
        finalTargetToSource.put(target, winner);
        continue;
      }

      List<String> confirmedWinners = new ArrayList<>();
      for (String cand : candidates) {
        if (target.equals(activeOverridesByExactSource.get(cand))
            || target.equals(echoedConfirms.get(cand))) {
          confirmedWinners.add(cand);
        }
      }
      if (confirmedWinners.size() == 1) {
        String winner = confirmedWinners.get(0);
        finalSourceToTarget.put(winner, target);
        finalTargetToSource.put(target, winner);
      } else {
        errors.add(
            new ValidationError(
                null,
                String.join(", ", candidates),
                ErrorCode.AMBIGUOUS_MAPPING,
                "Multiple source fields "
                    + candidates
                    + " match canonical target '"
                    + target
                    + "'. Confirm one via confirmMappings/--column-map (or map extras to IGNORE)."));
        for (String cand : candidates) {
          FieldMappingDetail prev = detailBySource.get(cand);
          if (prev != null) {
            detailBySource.put(
                cand,
                new FieldMappingDetail(
                    prev.columnIndex(),
                    prev.sourceField(),
                    null,
                    prev.layer(),
                    prev.confidenceScore(),
                    "AMBIGUOUS",
                    "Collides with " + candidates + " for target '" + target + "'",
                    List.of(target),
                    prev.unit(),
                    prev.unitAmbiguous(),
                    true));
          }
        }
      }
    }

    return new MappingResolution(
        Map.copyOf(finalSourceToTarget),
        Map.copyOf(finalTargetToSource),
        Map.copyOf(echoedConfirms),
        Map.copyOf(sourceUnits),
        List.copyOf(errors),
        List.copyOf(detailBySource.values()),
        fingerprint,
        usedSavedMappings);
  }

  private void parseExplicitOverrides(
      Map<String, String> safeConfirms,
      Map<String, QuoteUnit> safeConfirmUnits,
      List<String> safeSources,
      Map<String, String> exactByNormalized,
      List<ValidationError> errors,
      Map<String, String> activeOverridesByExactSource,
      Map<String, QuoteUnit> explicitUnitByExactSource,
      Map<String, String> echoedConfirms) {
    for (Map.Entry<String, String> entry : safeConfirms.entrySet()) {
      String rawSrc = entry.getKey();
      String rawTarget = entry.getValue();
      String matchedSource = resolveExistingSource(rawSrc, safeSources, exactByNormalized);
      if (matchedSource == null) {
        errors.add(
            new ValidationError(
                null,
                rawSrc,
                ErrorCode.INVALID_OVERRIDE,
                "Override names non-existent source field: " + rawSrc));
        continue;
      }
      String trimmed = rawTarget == null ? "" : rawTarget.trim();
      QuoteUnit inlineUnit = null;
      int colonIdx = trimmed.indexOf(':');
      if (colonIdx > 0 && colonIdx + 1 < trimmed.length()) {
        String unitPart = trimmed.substring(colonIdx + 1).trim().toUpperCase(Locale.ROOT);
        if ("PERCENT".equals(unitPart) || "DECIMAL".equals(unitPart)) {
          inlineUnit = QuoteUnit.valueOf(unitPart);
          trimmed = trimmed.substring(0, colonIdx).trim();
        }
      }

      if (TARGET_IGNORE.equalsIgnoreCase(trimmed)) {
        activeOverridesByExactSource.put(matchedSource, TARGET_IGNORE);
        echoedConfirms.put(matchedSource, TARGET_IGNORE);
        continue;
      }
      if (!columnMapper.isKnownTarget(trimmed)) {
        errors.add(
            new ValidationError(
                null,
                matchedSource,
                ErrorCode.INVALID_OVERRIDE,
                "Override targets unknown canonical field '"
                    + rawTarget
                    + "' for source '"
                    + matchedSource
                    + "'"));
        continue;
      }
      String canonicalTarget = trimmed.toLowerCase(Locale.ROOT);
      activeOverridesByExactSource.put(matchedSource, canonicalTarget);
      echoedConfirms.put(matchedSource, canonicalTarget);
      if (inlineUnit != null) {
        explicitUnitByExactSource.put(matchedSource, inlineUnit);
      }
    }

    for (Map.Entry<String, QuoteUnit> unitEntry : safeConfirmUnits.entrySet()) {
      String rawSrc = unitEntry.getKey();
      QuoteUnit u = unitEntry.getValue();
      if (u == null) {
        continue;
      }
      String matchedSource = resolveExistingSource(rawSrc, safeSources, exactByNormalized);
      if (matchedSource == null) {
        errors.add(
            new ValidationError(
                null,
                rawSrc,
                ErrorCode.INVALID_OVERRIDE,
                "Unit override names non-existent source field: " + rawSrc));
        continue;
      }
      explicitUnitByExactSource.put(matchedSource, u);
    }
  }

  private UnitCheck checkUnitAmbiguity(
      String src,
      String target,
      List<String> samples,
      boolean hasExplicitUnit,
      List<ValidationError> errors) {
    if (!RATE_OR_YIELD_TARGETS.contains(target)
        || hasExplicitUnit
        || ColumnMapper.hasExplicitUnitMarker(src)
        || samples.isEmpty()) {
      return new UnitCheck(false, "");
    }
    int numericCount = 0;
    int decimalScaleCount = 0;
    int percentScaleCount = 0;
    for (String v : samples) {
      if (v == null || v.isBlank() || "-".equals(v.trim())) {
        continue;
      }
      try {
        double d = Double.parseDouble(v.trim());
        if (!Double.isFinite(d) || d <= 0.0) {
          continue;
        }
        numericCount++;
        if (d <= 1.0) {
          decimalScaleCount++;
        } else if (d <= 100.0) {
          percentScaleCount++;
        }
      } catch (NumberFormatException ignored) {
        // Row-level number errors are handled by ImportValidator.
      }
    }
    if (numericCount == 0) {
      return new UnitCheck(false, "");
    }
    if (percentScaleCount > 0) {
      String reason =
          decimalScaleCount > 0
              ? String.format(
                  Locale.ROOT,
                  "Unit ambiguity on '%s' (%s): values mix (0,1] (%d) and (1,100] (%d) without '%%'/decimal header marker. Confirm DECIMAL or PERCENT.",
                  src,
                  target,
                  decimalScaleCount,
                  percentScaleCount)
              : String.format(
                  Locale.ROOT,
                  "Unit ambiguity on '%s' (%s): %d/%d values sit in (1, 100] without '%%'/decimal header marker. Confirm DECIMAL or PERCENT.",
                  src,
                  target,
                  percentScaleCount,
                  numericCount);
      errors.add(new ValidationError(null, src, ErrorCode.AMBIGUOUS_MAPPING, reason));
      return new UnitCheck(true, reason);
    }
    return new UnitCheck(false, "");
  }

  private static ContentInference inferFromSamples(
      int colIdx, String src, List<String> samples, HolidayCalendar calendar) {
    int nonBlank = 0;
    int isinValid = 0;
    int calMatch = 0;
    int dayCountMatch = 0;
    int freqIntMatch = 0;
    int dateMatch = 0;
    int couponTypeMatch = 0;
    int quoteTypeMatch = 0;
    int currencyMatch = 0;
    int percentLike = 0;

    for (String raw : samples) {
      if (raw == null || raw.isBlank() || "-".equals(raw.trim())) {
        continue;
      }
      String trimmed = raw.trim();
      nonBlank++;

      if (IsinValidator.validate(1, "isin", trimmed).isEmpty()) {
        isinValid++;
      }
      if (calendar != null && trimmed.equalsIgnoreCase(calendar.calendarId())) {
        calMatch++;
      }
      if (DayCountRegistry.find(trimmed).isPresent()) {
        dayCountMatch++;
      }
      try {
        int freq = Integer.parseInt(trimmed);
        if (freq == 1 || freq == 2 || freq == 4 || freq == 12) {
          freqIntMatch++;
        }
      } catch (NumberFormatException ignored) {
        // Not an integer frequency.
      }
      try {
        ImportValidator.parseImportDate(trimmed);
        dateMatch++;
      } catch (RuntimeException ignored) {
        // Not a supported date.
      }
      String upper = trimmed.toUpperCase(Locale.ROOT);
      if ("FIXED".equals(upper) || "ZERO".equals(upper)) {
        couponTypeMatch++;
      }
      if ("YIELD".equals(upper)
          || "CLEAN_PRICE".equals(upper)
          || "DIRTY_PRICE".equals(upper)
          || "CURVE".equals(upper)) {
        quoteTypeMatch++;
      }
      if (KNOWN_CURRENCIES.contains(upper)) {
        currencyMatch++;
      }
      try {
        double d = Double.parseDouble(trimmed);
        if (Double.isFinite(d) && d > 0.0 && d <= 100.0) {
          percentLike++;
        }
      } catch (NumberFormatException ignored) {
        // Not numeric.
      }
    }

    if (nonBlank == 0) {
      return null;
    }

    // 1) Auto-map unambiguous structural signals: ISIN checksum & calendarId.
    double isinRatio = (double) isinValid / nonBlank;
    if (isinRatio >= CONTENT_HIGH_THRESHOLD) {
      return new ContentInference(
          "isin",
          isinRatio,
          "HIGH",
          evidenceMsg(colIdx, src, isinValid, nonBlank, "pass ISIN checksum"),
          List.of("isin"),
          false);
    }

    double calRatio = (double) calMatch / nonBlank;
    if (calRatio >= CONTENT_HIGH_THRESHOLD && calendar != null) {
      return new ContentInference(
          "calendar_id",
          calRatio,
          "HIGH",
          evidenceMsg(colIdx, src, calMatch, nonBlank, "match calendar " + calendar.calendarId()),
          List.of("calendar_id"),
          false);
    }

    // 2) Never auto-infer issue_date, frequency, day_count, or settlementLag -> surface evidence!
    double dayCountRatio = (double) dayCountMatch / nonBlank;
    if (dayCountRatio >= CONTENT_HIGH_THRESHOLD) {
      return new ContentInference(
          null,
          dayCountRatio,
          "MEDIUM",
          evidenceMsg(
              colIdx, src, dayCountMatch, nonBlank, "match day-count text (confirm day_count)"),
          List.of("day_count"),
          true);
    }

    double freqRatio = (double) freqIntMatch / nonBlank;
    if (freqRatio >= CONTENT_HIGH_THRESHOLD) {
      return new ContentInference(
          null,
          freqRatio,
          "MEDIUM",
          evidenceMsg(
              colIdx,
              src,
              freqIntMatch,
              nonBlank,
              "are integers in {1,2,4,12} (confirm frequency)"),
          List.of("frequency"),
          true);
    }

    double dateRatio = (double) dateMatch / nonBlank;
    if (dateRatio >= CONTENT_HIGH_THRESHOLD) {
      if (isOpaqueOrGenericDateHeader(src)) {
        return new ContentInference(
            null,
            dateRatio,
            "AMBIGUOUS",
            evidenceMsg(
                colIdx,
                src,
                dateMatch,
                nonBlank,
                "match date shapes (confirm issue_date / maturity_date / valuation_date / settlement_date)"),
            List.of("issue_date", "maturity_date", "valuation_date", "settlement_date"),
            true);
      }
      return new ContentInference(
          null,
          dateRatio,
          "MEDIUM",
          evidenceMsg(
              colIdx,
              src,
              dateMatch,
              nonBlank,
              "match date shapes (unmapped informational date; never mapped to issue_date)"),
          List.of("valuation_date", "settlement_date", "maturity_date", "issue_date"),
          false);
    }

    double ctRatio = (double) couponTypeMatch / nonBlank;
    if (ctRatio >= CONTENT_HIGH_THRESHOLD) {
      return new ContentInference(
          null,
          ctRatio,
          "MEDIUM",
          evidenceMsg(colIdx, src, couponTypeMatch, nonBlank, "match couponType values"),
          List.of("coupon_type"),
          true);
    }

    double qtRatio = (double) quoteTypeMatch / nonBlank;
    if (qtRatio >= CONTENT_HIGH_THRESHOLD) {
      return new ContentInference(
          null,
          qtRatio,
          "MEDIUM",
          evidenceMsg(colIdx, src, quoteTypeMatch, nonBlank, "match quoteType values"),
          List.of("quote_type"),
          true);
    }

    double ccyRatio = (double) currencyMatch / nonBlank;
    if (ccyRatio >= CONTENT_HIGH_THRESHOLD) {
      return new ContentInference(
          null,
          ccyRatio,
          "MEDIUM",
          evidenceMsg(colIdx, src, currencyMatch, nonBlank, "match currency codes"),
          List.of("currency"),
          true);
    }

    double pctRatio = (double) percentLike / nonBlank;
    if (pctRatio >= CONTENT_HIGH_THRESHOLD) {
      return new ContentInference(
          null,
          pctRatio,
          "AMBIGUOUS",
          evidenceMsg(
              colIdx,
              src,
              percentLike,
              nonBlank,
              "are percent-like numbers in (0, 100] (confirm coupon_rate or quote_value)"),
          List.of("coupon_rate", "quote_value"),
          true);
    }

    return null;
  }

  private static boolean isOpaqueOrGenericDateHeader(String rawHeader) {
    String norm = ColumnMapper.normalizeHeader(rawHeader);
    return OPAQUE_HEADER_PATTERN.matcher(norm).matches()
        || "date".equals(norm)
        || "dt".equals(norm);
  }

  private static List<String> competingFuzzyTargets(FuzzyMatchResult fuzzy) {
    List<String> out = new ArrayList<>();
    double cutoff = Math.max(FUZZY_MEDIUM_THRESHOLD, fuzzy.bestScore() - FUZZY_MARGIN);
    for (FuzzyCandidate cand : fuzzy.candidates()) {
      if (cand.score() >= cutoff) {
        out.add(cand.target());
      }
    }
    return out;
  }

  private static String evidenceMsg(
      int colIdx, String src, int matched, int total, String predicate) {
    int pct = (int) Math.round(100.0 * matched / total);
    return String.format(
        Locale.ROOT,
        "column %d ('%s'): %d%% (%d/%d) of values %s",
        colIdx,
        src,
        pct,
        matched,
        total,
        predicate);
  }

  private static double roundScore(double v) {
    return Math.round(v * 100.0) / 100.0;
  }

  private static String shortFp(String fp) {
    return fp.length() >= 8 ? fp.substring(0, 8) : fp;
  }

  private static String resolveExistingSource(
      String rawSrc, List<String> sources, Map<String, String> exactByNormalized) {
    if (rawSrc == null) {
      return null;
    }
    if (sources.contains(rawSrc)) {
      return rawSrc;
    }
    return exactByNormalized.get(ColumnMapper.normalizeHeader(rawSrc));
  }
}
