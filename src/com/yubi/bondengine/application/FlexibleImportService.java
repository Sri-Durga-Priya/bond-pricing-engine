package com.yubi.bondengine.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yubi.bondengine.adapters.in.InputFormatDetector;
import com.yubi.bondengine.adapters.in.InputFormatDetector.DetectedFormat;
import com.yubi.bondengine.adapters.in.InputFormatDetector.DetectionResult;
import com.yubi.bondengine.adapters.out.csv.AliasMappingResolver;
import com.yubi.bondengine.adapters.out.csv.AliasMappingResolver.FieldMappingDetail;
import com.yubi.bondengine.adapters.out.csv.AliasMappingResolver.MappingResolution;
import com.yubi.bondengine.adapters.out.csv.ColumnMapper;
import com.yubi.bondengine.adapters.out.csv.ColumnMapper.QuoteUnit;
import com.yubi.bondengine.adapters.out.csv.CsvSupport;
import com.yubi.bondengine.adapters.out.csv.CsvSupport.PreparedCsv;
import com.yubi.bondengine.adapters.out.csv.OutputRounding;
import com.yubi.bondengine.adapters.out.json.RunManifest;
import com.yubi.bondengine.adapters.out.json.RunManifestWriter;
import com.yubi.bondengine.adapters.out.json.SavedMappingStore;
import com.yubi.bondengine.application.JoinedBatchService.PriceDiffSummary;
import com.yubi.bondengine.application.JoinedBatchService.QuoteChoice;
import com.yubi.bondengine.domain.dates.HolidayCalendar;
import com.yubi.bondengine.domain.model.BondMaster;
import com.yubi.bondengine.domain.model.CanonicalBond;
import com.yubi.bondengine.domain.model.ErrorCode;
import com.yubi.bondengine.domain.model.ImportResult;
import com.yubi.bondengine.domain.model.MarketObservation;
import com.yubi.bondengine.domain.model.PriceResult;
import com.yubi.bondengine.domain.model.QuoteType;
import com.yubi.bondengine.domain.model.ValidationError;
import com.yubi.bondengine.domain.validation.ImportValidator;
import com.yubi.bondengine.domain.validation.ImportValidator.MasterValidationResult;
import com.yubi.bondengine.domain.validation.ImportValidator.ObservationValidationResult;
import com.yubi.bondengine.domain.validation.ImportValidator.RawMasterFields;
import com.yubi.bondengine.domain.validation.ImportValidator.RawObservationFields;
import com.yubi.bondengine.domain.validation.IsinValidator;
import com.yubi.bondengine.domain.validation.RawBondInput;
import com.yubi.bondengine.domain.validation.ValueParser;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;

/**
 * Staged flexible import orchestrator: detect -> mapping preview -> normalize -> validate -> ISIN
 * join -> eligible/ineligible report -> price eligible bonds only.
 *
 * <p>Never fabricates missing contract fields, treats {@code listingDate} strictly separately from
 * {@code issueDate}, requires explicit {@code settlementLag}, echoes {@code confirmMappings}, and
 * isolates single-row failures so one bad record never halts the batch.
 */
public final class FlexibleImportService {

  private static final ObjectMapper JSON = new ObjectMapper();

  private static final List<String> REQUIRED_TERM_TARGETS =
      List.of(
          "isin",
          "issue_date",
          "maturity_date",
          "face_value",
          "coupon_type",
          "coupon_rate",
          "frequency",
          "day_count",
          "calendar_id");

  private static final List<String> CORE_CONTRACT_TARGETS =
      List.of(
          "issue_date",
          "maturity_date",
          "face_value",
          "coupon_type",
          "coupon_rate",
          "frequency",
          "day_count");

  private static final String OUTPUT_HEADER =
      "row_index,isin,valuation_date,settlement_date,status,error_code,error_detail,"
          + "clean_price,dirty_price,accrued,ytm,modified_duration,convexity,dv01,"
          + "implied_price_from_yield,reported_weighted_price,price_diff\n";

  /** Configuration for one flexible import or preview run. */
  public record ImportConfig(
      String primaryContent,
      String observationsContent,
      String primarySourceName,
      String observationsSourceName,
      String calendarId,
      LocalDate valuationDate,
      boolean overrideValuationDate,
      Integer settlementLag,
      QuoteChoice quoteChoice,
      Map<String, String> confirmMappings,
      Map<String, String> observationConfirmMappings,
      Map<String, QuoteUnit> confirmUnits,
      Map<String, QuoteUnit> observationConfirmUnits,
      boolean previewOnly,
      Path outputCsv,
      Path manifestJson) {

    public ImportConfig(
        String primaryContent,
        String observationsContent,
        String primarySourceName,
        String observationsSourceName,
        String calendarId,
        LocalDate valuationDate,
        boolean overrideValuationDate,
        Integer settlementLag,
        QuoteChoice quoteChoice,
        Map<String, String> confirmMappings,
        Map<String, String> observationConfirmMappings,
        boolean previewOnly,
        Path outputCsv,
        Path manifestJson) {
      this(
          primaryContent,
          observationsContent,
          primarySourceName,
          observationsSourceName,
          calendarId,
          valuationDate,
          overrideValuationDate,
          settlementLag,
          quoteChoice,
          confirmMappings,
          observationConfirmMappings,
          Map.of(),
          Map.of(),
          previewOnly,
          outputCsv,
          manifestJson);
    }
  }

  /** Single priced output row for an eligible {@link CanonicalBond}. */
  public record PricedImportedRow(
      int row,
      String isin,
      String valuationDate,
      String settlementDate,
      String status,
      String errorCode,
      String errorDetail,
      String cleanPrice,
      String dirtyPrice,
      String accrued,
      String ytm,
      String modifiedDuration,
      String convexity,
      String dv01,
      String impliedPriceFromYield,
      String reportedWeightedPrice,
      String priceDiff) {}

  /**
   * Complete staged output including preview, eligible/ineligible splits, pricing, and manifest.
   */
  public record ImportOutcome(
      String status,
      Integer explicitSettlementLag,
      ImportResult importResult,
      List<PricedImportedRow> pricedRows,
      PriceDiffSummary priceDiffSummary,
      RunManifest manifest,
      String csvOutput,
      String summaryMessage,
      boolean priceable,
      List<String> missingTermFields,
      String headerFingerprint,
      boolean usedSavedMappings,
      List<FieldMappingDetail> mappingDetails,
      Map<String, Integer> groupedIneligibleReasons,
      int dataRowsRead) {

    public ImportOutcome {
      missingTermFields = missingTermFields == null ? List.of() : List.copyOf(missingTermFields);
      mappingDetails = mappingDetails == null ? List.of() : List.copyOf(mappingDetails);
      groupedIneligibleReasons =
          groupedIneligibleReasons == null ? Map.of() : Map.copyOf(groupedIneligibleReasons);
    }

    public ImportOutcome(
        String status,
        Integer explicitSettlementLag,
        ImportResult importResult,
        List<PricedImportedRow> pricedRows,
        PriceDiffSummary priceDiffSummary,
        RunManifest manifest,
        String csvOutput,
        String summaryMessage,
        boolean priceable,
        List<String> missingTermFields,
        String headerFingerprint,
        boolean usedSavedMappings,
        List<FieldMappingDetail> mappingDetails,
        Map<String, Integer> groupedIneligibleReasons) {
      this(
          status,
          explicitSettlementLag,
          importResult,
          pricedRows,
          priceDiffSummary,
          manifest,
          csvOutput,
          summaryMessage,
          priceable,
          missingTermFields,
          headerFingerprint,
          usedSavedMappings,
          mappingDetails,
          groupedIneligibleReasons,
          importResult == null
              ? 0
              : importResult.eligible().size() + importResult.ineligible().size());
    }

    public ImportOutcome(
        String status,
        Integer explicitSettlementLag,
        ImportResult importResult,
        List<PricedImportedRow> pricedRows,
        PriceDiffSummary priceDiffSummary,
        RunManifest manifest,
        String csvOutput,
        String summaryMessage) {
      this(
          status,
          explicitSettlementLag,
          importResult,
          pricedRows,
          priceDiffSummary,
          manifest,
          csvOutput,
          summaryMessage,
          importResult != null && !importResult.eligible().isEmpty(),
          List.of(),
          "",
          false,
          List.of(),
          Map.of(),
          importResult == null
              ? 0
              : importResult.eligible().size() + importResult.ineligible().size());
    }
  }

  private final ColumnMapper columnMapper;
  private final InputFormatDetector formatDetector;
  private final AliasMappingResolver mappingResolver;
  private final ImportValidator importValidator;
  private final PricingService pricingService;
  private final HolidayCalendar calendar;
  private final SavedMappingStore savedMappingStore;

  public FlexibleImportService(
      PricingService pricingService, HolidayCalendar calendar, ColumnMapper columnMapper) {
    this(pricingService, calendar, columnMapper, new SavedMappingStore());
  }

  public FlexibleImportService(
      PricingService pricingService,
      HolidayCalendar calendar,
      ColumnMapper columnMapper,
      SavedMappingStore savedMappingStore) {
    this.columnMapper = columnMapper != null ? columnMapper : new ColumnMapper();
    this.formatDetector = new InputFormatDetector(this.columnMapper);
    this.mappingResolver = new AliasMappingResolver(this.columnMapper);
    this.importValidator = new ImportValidator();
    this.pricingService = pricingService;
    this.calendar = calendar;
    this.savedMappingStore =
        savedMappingStore != null ? savedMappingStore : new SavedMappingStore();
  }

  /**
   * Runs detect -> mapping preview -> normalize -> validate -> join (and prices if not preview).
   */
  public ImportOutcome execute(ImportConfig config) throws IOException {
    if (config == null || config.primaryContent() == null || config.primaryContent().isBlank()) {
      ValidationError emptyErr =
          new ValidationError(null, "input", ErrorCode.MISSING_FIELD, "Input content is empty.");
      ImportResult res =
          new ImportResult(
              DetectedFormat.UNKNOWN.name(),
              Map.of(),
              safeMap(config == null ? null : config.confirmMappings()),
              List.of(emptyErr),
              List.of(),
              List.of(),
              List.of(),
              List.of());
      return new ImportOutcome(
          "ERR",
          config == null ? null : config.settlementLag(),
          res,
          List.of(),
          new PriceDiffSummary(0, 0, 0),
          null,
          "",
          emptyErr.message(),
          false,
          REQUIRED_TERM_TARGETS,
          "",
          false,
          List.of(),
          Map.of());
    }

    DetectionResult primaryDetection = formatDetector.detect(config.primaryContent());
    boolean hasSeparateObs =
        config.observationsContent() != null && !config.observationsContent().isBlank();

    if (!primaryDetection.validSyntax()) {
      ValidationError err =
          primaryDetection.error() != null
              ? primaryDetection.error()
              : new ValidationError(
                  null, "input", ErrorCode.UNSUPPORTED_FORMAT, primaryDetection.summaryMessage());
      ImportResult res =
          new ImportResult(
              primaryDetection.format().name(),
              Map.of(),
              safeMap(config.confirmMappings()),
              List.of(err),
              List.of(),
              List.of(),
              List.of(),
              List.of());
      return new ImportOutcome(
          "ERR",
          config.settlementLag(),
          res,
          List.of(),
          new PriceDiffSummary(0, 0, 0),
          null,
          "",
          primaryDetection.summaryMessage(),
          false,
          REQUIRED_TERM_TARGETS,
          "",
          false,
          List.of(),
          Map.of());
    }

    ExtractedDataset primaryData =
        extractRecords(
            primaryDetection.format() == DetectedFormat.UNKNOWN
                ? DetectedFormat.GENERIC_CSV
                : primaryDetection.format(),
            config.primaryContent());
    int primaryRowsRead = primaryData.records().size();
    Map<String, List<String>> primarySamples = sampleValuesBySource(primaryData, 100);
    MappingResolution primaryMapping =
        mappingResolver.resolve(
            primaryData.fieldNames(),
            primarySamples,
            calendar,
            config.confirmMappings(),
            config.confirmUnits(),
            savedMappingStore);

    if (primaryRowsRead == 0) {
      List<String> missingTerms = computeMissingTermFields(primaryMapping.targetToSource());
      String zeroMsg = "0 rows read from input: file contains headers only or zero data records.";
      ValidationError zeroErr =
          new ValidationError(null, "input", ErrorCode.MISSING_FIELD, zeroMsg);
      ImportResult zeroRes =
          new ImportResult(
              primaryDetection.format().name(),
              primaryMapping.sourceToTarget(),
              primaryMapping.confirmedMappings(),
              List.of(zeroErr),
              List.of(),
              List.of(),
              List.of(),
              List.of());
      return new ImportOutcome(
          "ERR",
          config.settlementLag(),
          zeroRes,
          List.of(),
          new PriceDiffSummary(0, 0, 0),
          null,
          "",
          zeroMsg,
          false,
          missingTerms,
          primaryMapping.headerFingerprint(),
          primaryMapping.usedSavedMappings(),
          primaryMapping.details(),
          Map.of(),
          0);
    }

    QuoteChoice quoteChoice =
        config.quoteChoice() != null ? config.quoteChoice() : QuoteChoice.WEIGHTED_AVERAGE_YIELD;

    if (!hasSeparateObs && primaryDetection.format() == DetectedFormat.TRADE_SHEET_CSV) {
      List<String> missingTerms = computeMissingTermFields(primaryMapping.targetToSource());
      String notPriceableMsg =
          "Not priceable: "
              + primaryDetection.summaryMessage()
              + " Missing bond terms: "
              + String.join(", ", missingTerms);
      ValidationError schemaErr =
          new ValidationError(null, "input", ErrorCode.NO_BOND_MASTER, notPriceableMsg);
      ImportResult rowEvaluated =
          normalizeSingleSource(
              primaryDetection.format().name(),
              primaryData,
              primaryMapping,
              config.valuationDate(),
              config.overrideValuationDate(),
              config.settlementLag(),
              quoteChoice);
      List<CanonicalBond> forcedIneligible =
          forceIneligibleWithSchemaError(rowEvaluated, List.of(schemaErr));
      ImportResult res =
          new ImportResult(
              primaryDetection.format().name(),
              primaryMapping.sourceToTarget(),
              primaryMapping.confirmedMappings(),
              List.of(schemaErr),
              List.of(),
              forcedIneligible,
              List.of(),
              List.of());
      return new ImportOutcome(
          "ERR",
          config.settlementLag(),
          res,
          List.of(),
          new PriceDiffSummary(0, 0, 0),
          null,
          "",
          notPriceableMsg,
          false,
          missingTerms,
          primaryMapping.headerFingerprint(),
          primaryMapping.usedSavedMappings(),
          primaryMapping.details(),
          groupIneligibleReasons(forcedIneligible),
          primaryRowsRead);
    }

    String primaryFormatLabel =
        primaryDetection.format() == DetectedFormat.UNKNOWN
            ? DetectedFormat.GENERIC_CSV.name()
            : primaryDetection.format().name();

    if (!hasSeparateObs
        && (primaryMapping.hasErrors() || hasNoContractTerms(primaryMapping.targetToSource()))) {
      List<String> missingTerms = computeMissingTermFields(primaryMapping.targetToSource());
      ImportResult rowEvaluated =
          normalizeSingleSource(
              primaryFormatLabel,
              primaryData,
              primaryMapping,
              config.valuationDate(),
              config.overrideValuationDate(),
              config.settlementLag(),
              quoteChoice);

      List<CanonicalBond> forcedIneligible = new ArrayList<>(rowEvaluated.ineligible());
      List<ValidationError> schemaErrors =
          primaryMapping.hasErrors()
              ? primaryMapping.errors()
              : List.of(
                  new ValidationError(
                      null,
                      "input",
                      primaryDetection.format() == DetectedFormat.UNKNOWN
                          ? ErrorCode.UNSUPPORTED_FORMAT
                          : ErrorCode.NO_BOND_MASTER,
                      "Not priceable: no bond contract terms found; missing fields: "
                          + String.join(", ", missingTerms)));

      if (!rowEvaluated.eligible().isEmpty()) {
        for (CanonicalBond cb : rowEvaluated.eligible()) {
          forcedIneligible.add(
              new CanonicalBond(
                  cb.row(),
                  cb.isin(),
                  cb.master(),
                  cb.observation(),
                  cb.valuationDate(),
                  cb.settlementLag(),
                  false,
                  cb.missingFields(),
                  schemaErrors));
        }
      }

      ImportResult blocked =
          new ImportResult(
              primaryDetection.format().name(),
              primaryMapping.sourceToTarget(),
              primaryMapping.confirmedMappings(),
              schemaErrors,
              List.of(),
              forcedIneligible,
              List.of(),
              List.of());
      String msg =
          primaryMapping.hasErrors()
              ? primaryMapping.errors().get(0).message()
              : "Not priceable: no bond contract terms found; missing fields: "
                  + String.join(", ", missingTerms);
      return new ImportOutcome(
          "ERR",
          config.settlementLag(),
          blocked,
          List.of(),
          new PriceDiffSummary(0, 0, 0),
          null,
          "",
          msg,
          false,
          missingTerms,
          primaryMapping.headerFingerprint(),
          primaryMapping.usedSavedMappings(),
          primaryMapping.details(),
          groupIneligibleReasons(forcedIneligible),
          primaryRowsRead);
    }

    if (primaryMapping.hasErrors()) {
      List<String> missingTerms = computeMissingTermFields(primaryMapping.targetToSource());
      ImportResult blocked =
          new ImportResult(
              primaryDetection.format().name(),
              primaryMapping.sourceToTarget(),
              primaryMapping.confirmedMappings(),
              primaryMapping.errors(),
              List.of(),
              List.of(),
              List.of(),
              List.of());
      return new ImportOutcome(
          "ERR",
          config.settlementLag(),
          blocked,
          List.of(),
          new PriceDiffSummary(0, 0, 0),
          null,
          "",
          primaryMapping.errors().get(0).message(),
          false,
          missingTerms,
          primaryMapping.headerFingerprint(),
          primaryMapping.usedSavedMappings(),
          primaryMapping.details(),
          Map.of(),
          primaryRowsRead);
    }

    if ((config.confirmMappings() != null && !config.confirmMappings().isEmpty())
        || (config.confirmUnits() != null && !config.confirmUnits().isEmpty())) {
      savedMappingStore.save(
          primaryData.fieldNames(), config.confirmMappings(), config.confirmUnits());
    }

    ImportResult importResult;
    boolean usedObsDates;
    List<FieldMappingDetail> allMappingDetails = new ArrayList<>(primaryMapping.details());
    boolean usedSavedMappings = primaryMapping.usedSavedMappings();
    String combinedFingerprint = primaryMapping.headerFingerprint();
    List<String> missingTermFields = computeMissingTermFields(primaryMapping.targetToSource());

    if (hasSeparateObs) {
      DetectionResult obsDetection = formatDetector.detect(config.observationsContent());
      if (!obsDetection.validSyntax()) {
        ValidationError err =
            obsDetection.error() != null
                ? obsDetection.error()
                : new ValidationError(
                    null,
                    "observations",
                    ErrorCode.UNSUPPORTED_FORMAT,
                    obsDetection.summaryMessage());
        ImportResult res =
            new ImportResult(
                obsDetection.format().name(),
                primaryMapping.sourceToTarget(),
                primaryMapping.confirmedMappings(),
                List.of(err),
                List.of(),
                List.of(),
                List.of(),
                List.of());
        return new ImportOutcome(
            "ERR",
            config.settlementLag(),
            res,
            List.of(),
            new PriceDiffSummary(0, 0, 0),
            null,
            "",
            obsDetection.summaryMessage(),
            false,
            missingTermFields,
            combinedFingerprint,
            usedSavedMappings,
            allMappingDetails,
            Map.of());
      }
      ExtractedDataset obsData =
          extractRecords(
              obsDetection.format() == DetectedFormat.UNKNOWN
                  ? DetectedFormat.GENERIC_CSV
                  : obsDetection.format(),
              config.observationsContent());
      if (obsData.records().isEmpty()) {
        String zeroObsMsg =
            "0 rows read from observations input: file contains headers only or zero data records.";
        ValidationError zeroObsErr =
            new ValidationError(null, "observations", ErrorCode.MISSING_FIELD, zeroObsMsg);
        ImportResult zeroRes =
            new ImportResult(
                obsDetection.format().name(),
                primaryMapping.sourceToTarget(),
                primaryMapping.confirmedMappings(),
                List.of(zeroObsErr),
                List.of(),
                List.of(),
                List.of(),
                List.of());
        return new ImportOutcome(
            "ERR",
            config.settlementLag(),
            zeroRes,
            List.of(),
            new PriceDiffSummary(0, 0, 0),
            null,
            "",
            zeroObsMsg,
            false,
            missingTermFields,
            combinedFingerprint,
            usedSavedMappings,
            allMappingDetails,
            Map.of(),
            0);
      }
      Map<String, List<String>> obsSamples = sampleValuesBySource(obsData, 100);
      Map<String, String> obsConfirms =
          config.observationConfirmMappings() != null
                  && !config.observationConfirmMappings().isEmpty()
              ? config.observationConfirmMappings()
              : Map.of();
      Map<String, QuoteUnit> obsConfirmUnits =
          config.observationConfirmUnits() != null ? config.observationConfirmUnits() : Map.of();
      MappingResolution obsMapping =
          mappingResolver.resolve(
              obsData.fieldNames(),
              obsSamples,
              calendar,
              obsConfirms,
              obsConfirmUnits,
              savedMappingStore);
      allMappingDetails.addAll(obsMapping.details());
      usedSavedMappings = usedSavedMappings || obsMapping.usedSavedMappings();
      String obsFormatLabel =
          obsDetection.format() == DetectedFormat.UNKNOWN
              ? DetectedFormat.GENERIC_CSV.name()
              : obsDetection.format().name();
      if (obsMapping.hasErrors()) {
        ImportResult blocked =
            new ImportResult(
                primaryFormatLabel + "+" + obsFormatLabel,
                mergeMappings(primaryMapping.sourceToTarget(), obsMapping.sourceToTarget()),
                mergeMappings(primaryMapping.confirmedMappings(), obsMapping.confirmedMappings()),
                obsMapping.errors(),
                List.of(),
                List.of(),
                List.of(),
                List.of());
        return new ImportOutcome(
            "ERR",
            config.settlementLag(),
            blocked,
            List.of(),
            new PriceDiffSummary(0, 0, 0),
            null,
            "",
            obsMapping.errors().get(0).message(),
            false,
            missingTermFields,
            combinedFingerprint,
            usedSavedMappings,
            allMappingDetails,
            Map.of());
      }
      if (!obsConfirms.isEmpty() || !obsConfirmUnits.isEmpty()) {
        savedMappingStore.save(obsData.fieldNames(), obsConfirms, obsConfirmUnits);
      }
      importResult =
          normalizeAndJoinTwoSources(
              primaryFormatLabel + "+" + obsFormatLabel,
              primaryData,
              primaryMapping,
              obsData,
              obsMapping,
              config.valuationDate(),
              config.overrideValuationDate(),
              config.settlementLag(),
              quoteChoice);
      usedObsDates = obsMapping.targetToSource().containsKey(ColumnMapper.CANONICAL_VALUATION_DATE);
    } else {
      importResult =
          normalizeSingleSource(
              primaryFormatLabel,
              primaryData,
              primaryMapping,
              config.valuationDate(),
              config.overrideValuationDate(),
              config.settlementLag(),
              quoteChoice);
      usedObsDates =
          primaryMapping.targetToSource().containsKey(ColumnMapper.CANONICAL_VALUATION_DATE);
    }

    Map<String, Integer> groupedReasons = groupIneligibleReasons(importResult.ineligible());
    boolean priceable = !importResult.eligible().isEmpty();

    if (config.previewOnly()) {
      String summary =
          priceable
              ? String.format(
                  Locale.ROOT,
                  "Preview (%s): eligible=%d, ineligible=%d, unquotedMasters=%d, unmatchedObservations=%d",
                  importResult.detectedFormat(),
                  importResult.eligible().size(),
                  importResult.ineligible().size(),
                  importResult.unquotedMasterIsins().size(),
                  importResult.unmatchedObservationIsins().size())
              : String.format(
                  Locale.ROOT,
                  "Not priceable (%s): eligible=0, ineligible=%d; missing fields: %s",
                  importResult.detectedFormat(),
                  importResult.ineligible().size(),
                  missingTermFields.isEmpty()
                      ? String.join(", ", groupedReasons.keySet())
                      : String.join(", ", missingTermFields));
      return new ImportOutcome(
          "OK",
          config.settlementLag(),
          importResult,
          List.of(),
          new PriceDiffSummary(0, 0, 0),
          null,
          "",
          summary,
          priceable,
          missingTermFields,
          combinedFingerprint,
          usedSavedMappings,
          allMappingDetails,
          groupedReasons);
    }

    return priceEligibleAndBuildOutcome(
        importResult,
        config,
        usedObsDates,
        priceable,
        missingTermFields,
        combinedFingerprint,
        usedSavedMappings,
        allMappingDetails,
        groupedReasons);
  }

  private ImportResult normalizeSingleSource(
      String formatLabel,
      ExtractedDataset data,
      MappingResolution mapping,
      LocalDate fallbackValDate,
      boolean overrideValDate,
      Integer explicitLag,
      QuoteChoice quoteChoice) {
    List<CanonicalBond> eligible = new ArrayList<>();
    List<CanonicalBond> ineligible = new ArrayList<>();
    Map<String, String> masterSignaturesByIsin = new HashMap<>();
    Set<String> conflictingIsins = new HashSet<>();
    List<MasterValidationResult> masterResults = new ArrayList<>(data.records().size());
    List<String> rowIsins = new ArrayList<>(data.records().size());

    // Pass 1: validate master terms and detect all ISINs with conflicting duplicates across rows.
    for (ExtractedRecord rec : data.records()) {
      RawMasterFields rawMaster = toRawMasterFields(rec.values(), mapping);
      MasterValidationResult masterRes =
          importValidator.validateMaster(rec.row(), rawMaster, calendar);
      masterResults.add(masterRes);
      String normIsin = IsinValidator.normalize(rawMaster.isin());
      rowIsins.add(normIsin);
      if (!normIsin.isEmpty() && masterRes.isValid()) {
        String sig = signature(masterRes.master());
        String prev = masterSignaturesByIsin.putIfAbsent(normIsin, sig);
        if (prev != null && !prev.equals(sig)) {
          conflictingIsins.add(normIsin);
        }
      }
    }

    // Pass 2: assemble eligible vs ineligible preserving exact input order and 1:1 row accounting.
    for (int i = 0; i < data.records().size(); i++) {
      ExtractedRecord rec = data.records().get(i);
      MasterValidationResult masterRes = masterResults.get(i);
      String normIsin = rowIsins.get(i);
      RawObservationFields rawObs = toRawObservationFields(rec.values(), mapping, quoteChoice);
      String obsIsin = IsinValidator.normalize(rawObs.isin());
      String effectiveIsin = !normIsin.isEmpty() ? normIsin : obsIsin;

      if (!normIsin.isEmpty() && conflictingIsins.contains(normIsin)) {
        ineligible.add(
            new CanonicalBond(
                rec.row(),
                effectiveIsin,
                null,
                null,
                fallbackValDate,
                explicitLag,
                false,
                List.of(),
                List.of(
                    new ValidationError(
                        rec.row(),
                        "isin",
                        ErrorCode.DUPLICATE_BOND_MASTER,
                        "Conflicting duplicate contract terms for ISIN " + normIsin))));
        continue;
      }

      ObservationValidationResult obsRes = importValidator.validateObservation(rec.row(), rawObs);
      CanonicalBond bond =
          importValidator
              .assembleAndValidate(
                  rec.row(),
                  masterRes,
                  obsRes,
                  fallbackValDate,
                  overrideValDate,
                  explicitLag,
                  calendar)
              .withIsin(effectiveIsin);
      if (bond.eligible()) {
        eligible.add(bond);
      } else {
        ineligible.add(bond);
      }
    }

    return new ImportResult(
        formatLabel,
        mapping.sourceToTarget(),
        mapping.confirmedMappings(),
        mapping.errors(),
        eligible,
        ineligible,
        List.of(),
        List.of());
  }

  private static List<CanonicalBond> forceIneligibleWithSchemaError(
      ImportResult rowEvaluated, List<ValidationError> schemaErrors) {
    List<CanonicalBond> allIneligible = new ArrayList<>();
    allIneligible.addAll(rowEvaluated.ineligible());
    for (CanonicalBond cb : rowEvaluated.eligible()) {
      allIneligible.add(
          new CanonicalBond(
              cb.row(),
              cb.isin(),
              cb.master(),
              cb.observation(),
              cb.valuationDate(),
              cb.settlementLag(),
              false,
              cb.missingFields(),
              schemaErrors));
    }
    allIneligible.sort(
        java.util.Comparator.comparingInt(cb -> cb.row() == null ? Integer.MAX_VALUE : cb.row()));
    return allIneligible;
  }

  private ImportResult normalizeAndJoinTwoSources(
      String formatLabel,
      ExtractedDataset masterData,
      MappingResolution masterMapping,
      ExtractedDataset obsData,
      MappingResolution obsMapping,
      LocalDate fallbackValDate,
      boolean overrideValDate,
      Integer explicitLag,
      QuoteChoice quoteChoice) {

    Map<String, IndexedMaster> masterIndex = new LinkedHashMap<>();
    Set<String> validMasterIsins = new TreeSet<>();
    Set<String> conflictingIsins = new TreeSet<>();
    List<CanonicalBond> ineligible = new ArrayList<>();

    for (ExtractedRecord rec : masterData.records()) {
      RawMasterFields rawMaster = toRawMasterFields(rec.values(), masterMapping);
      MasterValidationResult masterRes =
          importValidator.validateMaster(rec.row(), rawMaster, calendar);
      String normIsin = IsinValidator.normalize(rawMaster.isin());

      if (normIsin.isEmpty()) {
        continue;
      }

      if (!masterRes.isValid()) {
        // Store invalid master reason so matching observations report it once without double
        // counting.
        masterIndex.putIfAbsent(normIsin, new IndexedMaster(masterRes, null, false));
        continue;
      }

      String sig = signature(masterRes.master());
      IndexedMaster existing = masterIndex.get(normIsin);
      if (existing == null || !existing.masterResult().isValid()) {
        masterIndex.put(normIsin, new IndexedMaster(masterRes, sig, false));
        validMasterIsins.add(normIsin);
      } else if (!existing.conflict() && !sig.equals(existing.signature())) {
        masterIndex.put(normIsin, new IndexedMaster(existing.masterResult(), sig, true));
        validMasterIsins.remove(normIsin);
        conflictingIsins.add(normIsin);
      }
    }

    List<CanonicalBond> eligible = new ArrayList<>();
    Set<String> matchedMasterIsins = new HashSet<>();
    Set<String> unmatchedObsIsins = new TreeSet<>();

    for (ExtractedRecord rec : obsData.records()) {
      RawObservationFields rawObs = toRawObservationFields(rec.values(), obsMapping, quoteChoice);
      ObservationValidationResult obsRes = importValidator.validateObservation(rec.row(), rawObs);
      String normIsin = IsinValidator.normalize(rawObs.isin());

      if (normIsin.isEmpty()) {
        ineligible.add(
            new CanonicalBond(
                rec.row(),
                null,
                null,
                fallbackValDate,
                explicitLag,
                false,
                obsRes.missingFields(),
                obsRes.errors()));
        continue;
      }

      IndexedMaster indexed = masterIndex.get(normIsin);
      if (indexed == null) {
        unmatchedObsIsins.add(normIsin);
        List<ValidationError> errs = new ArrayList<>(obsRes.errors());
        errs.add(
            0,
            new ValidationError(
                rec.row(),
                "isin",
                ErrorCode.NO_BOND_MASTER,
                "No bond master found for ISIN " + normIsin));
        ineligible.add(
            new CanonicalBond(
                rec.row(),
                normIsin,
                null,
                obsRes.observation(),
                fallbackValDate,
                explicitLag,
                false,
                obsRes.missingFields(),
                errs));
        continue;
      }

      if (indexed.conflict()) {
        List<ValidationError> errs = new ArrayList<>();
        errs.add(
            new ValidationError(
                rec.row(),
                "isin",
                ErrorCode.DUPLICATE_BOND_MASTER,
                "Conflicting duplicate contract terms in bond master for ISIN " + normIsin));
        errs.addAll(obsRes.errors());
        ineligible.add(
            new CanonicalBond(
                rec.row(),
                normIsin,
                null,
                obsRes.observation(),
                fallbackValDate,
                explicitLag,
                false,
                obsRes.missingFields(),
                errs));
        continue;
      }

      matchedMasterIsins.add(normIsin);
      CanonicalBond joined =
          importValidator
              .assembleAndValidate(
                  rec.row(),
                  indexed.masterResult(),
                  obsRes,
                  fallbackValDate,
                  overrideValDate,
                  explicitLag,
                  calendar)
              .withIsin(normIsin);
      if (joined.eligible()) {
        eligible.add(joined);
      } else {
        ineligible.add(joined);
      }
    }

    List<String> unquotedMasters = new ArrayList<>();
    for (String validIsin : validMasterIsins) {
      if (!matchedMasterIsins.contains(validIsin)) {
        unquotedMasters.add(validIsin);
      }
    }

    return new ImportResult(
        formatLabel,
        mergeMappings(masterMapping.sourceToTarget(), obsMapping.sourceToTarget()),
        mergeMappings(masterMapping.confirmedMappings(), obsMapping.confirmedMappings()),
        List.of(),
        eligible,
        ineligible,
        unquotedMasters,
        List.copyOf(unmatchedObsIsins));
  }

  private ImportOutcome priceEligibleAndBuildOutcome(
      ImportResult importResult,
      ImportConfig config,
      boolean usedObsDates,
      boolean priceable,
      List<String> missingTermFields,
      String headerFingerprint,
      boolean usedSavedMappings,
      List<FieldMappingDetail> mappingDetails,
      Map<String, Integer> groupedReasons)
      throws IOException {
    List<PricedImportedRow> pricedRows = new ArrayList<>(importResult.eligible().size());
    long okCount = 0L;
    long errCount = 0L;
    long within005 = 0L;
    long between005And05 = 0L;
    long above05 = 0L;
    Map<ErrorCode, Long> errorBreakdown = new EnumMap<>(ErrorCode.class);

    // Count ineligible reasons cleanly in manifest accounting as errors, while pricing ONLY
    // eligible.
    for (CanonicalBond bad : importResult.ineligible()) {
      errCount++;
      if (!bad.errors().isEmpty()) {
        errorBreakdown.merge(bad.errors().get(0).code(), 1L, Long::sum);
      }
    }

    StringBuilder csvSb = new StringBuilder();
    csvSb.append(OUTPUT_HEADER);

    for (CanonicalBond cb : importResult.eligible()) {
      int lag = cb.settlementLag();
      LocalDate valDate = cb.valuationDate();
      LocalDate settleDate =
          calendar != null
              ? com.yubi.bondengine.domain.validation.BondValidator.computeSettlementDate(
                  valDate, lag, calendar)
              : valDate;

      BondMaster master = cb.master();
      MarketObservation obs = cb.observation();
      PriceResult priceRes = pricingService.price(toRawBondInput(master, obs), valDate, lag);

      if (priceRes instanceof PriceResult.Err err) {
        errCount++;
        errorBreakdown.merge(err.errorCode(), 1L, Long::sum);
        PricedImportedRow row =
            new PricedImportedRow(
                cb.row(),
                master.isin(),
                valDate.toString(),
                settleDate.toString(),
                "ERR",
                err.errorCode().name(),
                err.detail(),
                "",
                "",
                "",
                "",
                "",
                "",
                "",
                "",
                obs.reportedWeightedPrice() == null
                    ? ""
                    : OutputRounding.formatPrice(obs.reportedWeightedPrice()),
                "");
        pricedRows.add(row);
        appendCsvRow(csvSb, row);
        continue;
      }

      PriceResult.Ok ok = (PriceResult.Ok) priceRes;
      okCount++;
      String impliedPrice = OutputRounding.formatPrice(ok.clean());
      String reportedStr =
          obs.reportedWeightedPrice() == null
              ? ""
              : OutputRounding.formatPrice(obs.reportedWeightedPrice());
      String diffStr = "";
      if (obs.reportedWeightedPrice() != null) {
        double diff = ok.clean() - obs.reportedWeightedPrice();
        diffStr = OutputRounding.formatPrice(diff);
        double absDiff = Math.abs(diff);
        if (absDiff <= 0.05) {
          within005++;
        } else if (absDiff <= 0.5) {
          between005And05++;
        } else {
          above05++;
        }
      }

      PricedImportedRow row =
          new PricedImportedRow(
              cb.row(),
              master.isin(),
              valDate.toString(),
              settleDate.toString(),
              "OK",
              "",
              "",
              OutputRounding.formatPrice(ok.clean()),
              OutputRounding.formatPrice(ok.dirty()),
              OutputRounding.formatPrice(ok.accrued()),
              OutputRounding.formatYield(ok.ytm()),
              OutputRounding.formatPrice(ok.modifiedDuration()),
              OutputRounding.formatPrice(ok.convexity()),
              OutputRounding.formatPrice(ok.dv01()),
              impliedPrice,
              reportedStr,
              diffStr);
      pricedRows.add(row);
      appendCsvRow(csvSb, row);
    }

    String csvOut = csvSb.toString();
    if (config.outputCsv() != null) {
      Path parent = config.outputCsv().getParent();
      if (parent != null) {
        Files.createDirectories(parent);
      }
      Files.writeString(config.outputCsv(), csvOut, StandardCharsets.UTF_8);
    }

    String datePolicy =
        config.overrideValuationDate()
            ? "UI_OVERRIDE_PLUS_LAG"
            : (usedObsDates ? "TRADE_DATE_PLUS_LAG" : "BATCH_VALUATION_DATE_PLUS_LAG");
    String manifestValDate =
        config.valuationDate() != null ? config.valuationDate().toString() : "PER_ROW_TRADE_DATE";

    RunManifest manifest =
        new RunManifest(
            BatchJobService.ENGINE_VERSION,
            manifestValDate,
            config.settlementLag() != null ? config.settlementLag() : 0,
            BatchJobService.DEFAULT_CHUNK_SIZE,
            1,
            OutputRounding.policySummary(),
            config.calendarId() != null ? config.calendarId() : "IN_MUMBAI",
            config.primarySourceName() != null ? config.primarySourceName() : "inline",
            sha256String(config.primaryContent()),
            config.outputCsv() != null
                ? config.outputCsv().toString().replace('\\', '/')
                : "inline",
            sha256String(csvOut),
            okCount + errCount,
            okCount,
            errCount,
            errorBreakdown,
            datePolicy,
            config.overrideValuationDate(),
            importResult.confirmedMappings());

    if (config.manifestJson() != null) {
      RunManifestWriter.write(config.manifestJson(), manifest);
    }

    String summary =
        String.format(
            Locale.ROOT,
            "Imported %s: eligible=%d (pricedOk=%d, pricingErr=%d), ineligible=%d, unquotedMasters=%d",
            importResult.detectedFormat(),
            importResult.eligible().size(),
            okCount,
            errCount - importResult.ineligible().size(),
            importResult.ineligible().size(),
            importResult.unquotedMasterIsins().size());

    return new ImportOutcome(
        "OK",
        config.settlementLag(),
        importResult,
        List.copyOf(pricedRows),
        new PriceDiffSummary(within005, between005And05, above05),
        manifest,
        csvOut,
        summary,
        priceable,
        missingTermFields,
        headerFingerprint,
        usedSavedMappings,
        mappingDetails,
        groupedReasons);
  }

  private static Map<String, List<String>> sampleValuesBySource(
      ExtractedDataset data, int maxRows) {
    Map<String, List<String>> samples = new LinkedHashMap<>();
    if (data == null || data.fieldNames() == null) {
      return Map.of();
    }
    for (String field : data.fieldNames()) {
      samples.put(field, new ArrayList<>());
    }
    int count = 0;
    for (ExtractedRecord rec : data.records()) {
      if (count >= maxRows) {
        break;
      }
      for (String field : data.fieldNames()) {
        samples.get(field).add(rec.values().getOrDefault(field, ""));
      }
      count++;
    }
    return samples;
  }

  private static List<String> computeMissingTermFields(Map<String, String> targetToSource) {
    List<String> missing = new ArrayList<>();
    for (String req : REQUIRED_TERM_TARGETS) {
      if (targetToSource == null || !targetToSource.containsKey(req)) {
        missing.add(req);
      }
    }
    return List.copyOf(missing);
  }

  private static boolean hasNoContractTerms(Map<String, String> targetToSource) {
    if (targetToSource == null || targetToSource.isEmpty()) {
      return true;
    }
    for (String core : CORE_CONTRACT_TARGETS) {
      if (targetToSource.containsKey(core)) {
        return false;
      }
    }
    return true;
  }

  private static Map<String, Integer> groupIneligibleReasons(List<CanonicalBond> ineligible) {
    Map<String, Integer> grouped = new LinkedHashMap<>();
    if (ineligible == null) {
      return Map.of();
    }
    for (CanonicalBond bad : ineligible) {
      if (bad.errors().isEmpty()) {
        grouped.merge("INELIGIBLE", 1, Integer::sum);
        continue;
      }
      for (ValidationError err : bad.errors()) {
        String key =
            err.field() == null || err.field().isBlank()
                ? err.code().name()
                : err.code().name() + " (" + err.field() + ")";
        grouped.merge(key, 1, Integer::sum);
      }
    }
    return Map.copyOf(grouped);
  }

  private RawMasterFields toRawMasterFields(Map<String, String> values, MappingResolution mapping) {
    Map<String, String> targetToSource = mapping.targetToSource();
    String rawCoupon = getMappedValue(values, targetToSource, "coupon_rate");
    String couponSrc = targetToSource.get("coupon_rate");
    boolean couponPercent =
        couponSrc != null
            && mapping.sourceUnits().getOrDefault(couponSrc, QuoteUnit.DECIMAL)
                == QuoteUnit.PERCENT;
    return new RawMasterFields(
        getMappedValue(values, targetToSource, "isin"),
        getMappedValue(values, targetToSource, "issue_date"),
        getMappedValue(values, targetToSource, ColumnMapper.CANONICAL_LISTING_DATE),
        getMappedValue(values, targetToSource, "maturity_date"),
        getMappedValue(values, targetToSource, "face_value"),
        getMappedValue(values, targetToSource, "coupon_type"),
        couponPercent ? percentToDecimalString(rawCoupon) : rawCoupon,
        getMappedValue(values, targetToSource, "frequency"),
        getMappedValue(values, targetToSource, "day_count"),
        getMappedValue(values, targetToSource, "roll_convention"),
        getMappedValue(values, targetToSource, "calendar_id"),
        getMappedValue(values, targetToSource, "stub_type"),
        getMappedValue(values, targetToSource, "currency"),
        getMappedValue(values, targetToSource, "discount_curve_id"),
        getMappedValue(values, targetToSource, "spread_curve_id"));
  }

  private static String percentToDecimalString(String raw) {
    if (ValueParser.isMissingToken(raw)) {
      return raw == null ? "" : raw.trim();
    }
    ValueParser.ParsedNumber parsed = ValueParser.parseNumber(raw, true);
    if (parsed == null) {
      return raw;
    }
    if (parsed.hasPercentSuffix()) {
      return parsed.decimalValue().stripTrailingZeros().toPlainString();
    }
    return parsed
        .decimalValue()
        .divide(BigDecimal.valueOf(100))
        .stripTrailingZeros()
        .toPlainString();
  }

  private RawObservationFields toRawObservationFields(
      Map<String, String> values, MappingResolution mapping, QuoteChoice choice) {
    Map<String, String> targetToSource = mapping.targetToSource();
    String isin = getMappedValue(values, targetToSource, "isin");
    String obsDate = getMappedValue(values, targetToSource, ColumnMapper.CANONICAL_VALUATION_DATE);
    String reportedWap = getMappedValue(values, targetToSource, ColumnMapper.CANONICAL_CLEAN_PRICE);

    String explicitQuoteType = getMappedValue(values, targetToSource, "quote_type");
    String quoteSourceKey = null;
    String effectiveQuoteType = explicitQuoteType;

    if (explicitQuoteType != null && !explicitQuoteType.isBlank()) {
      String normQt = explicitQuoteType.trim().toUpperCase(Locale.ROOT);
      if ("CLEAN_PRICE".equals(normQt) && !targetToSource.containsKey("quote_value")) {
        quoteSourceKey = targetToSource.get(ColumnMapper.CANONICAL_CLEAN_PRICE);
      } else if ("DIRTY_PRICE".equals(normQt) && !targetToSource.containsKey("quote_value")) {
        quoteSourceKey = targetToSource.get(ColumnMapper.CANONICAL_DIRTY_PRICE);
      } else {
        quoteSourceKey = targetToSource.get("quote_value");
      }
    } else {
      switch (choice) {
        case LAST_TRADE_YIELD -> {
          quoteSourceKey = targetToSource.get(ColumnMapper.CANONICAL_LAST_TRADE_YIELD);
          effectiveQuoteType = QuoteType.YIELD.name();
        }
        case WEIGHTED_AVERAGE_PRICE -> {
          quoteSourceKey = targetToSource.get(ColumnMapper.CANONICAL_CLEAN_PRICE);
          effectiveQuoteType = QuoteType.CLEAN_PRICE.name();
        }
        case WEIGHTED_AVERAGE_YIELD -> {
          if (targetToSource.containsKey("quote_value")) {
            quoteSourceKey = targetToSource.get("quote_value");
            effectiveQuoteType = QuoteType.YIELD.name();
          } else if (targetToSource.containsKey(ColumnMapper.CANONICAL_CLEAN_PRICE)) {
            quoteSourceKey = targetToSource.get(ColumnMapper.CANONICAL_CLEAN_PRICE);
            effectiveQuoteType = QuoteType.CLEAN_PRICE.name();
          } else if (targetToSource.containsKey(ColumnMapper.CANONICAL_DIRTY_PRICE)) {
            quoteSourceKey = targetToSource.get(ColumnMapper.CANONICAL_DIRTY_PRICE);
            effectiveQuoteType = QuoteType.DIRTY_PRICE.name();
          }
        }
      }
    }

    String rawQuoteVal = quoteSourceKey != null ? values.getOrDefault(quoteSourceKey, "") : "";
    boolean isPercent =
        quoteSourceKey != null
            && mapping.sourceUnits().getOrDefault(quoteSourceKey, QuoteUnit.DECIMAL)
                == QuoteUnit.PERCENT;

    return new RawObservationFields(
        isin, effectiveQuoteType, rawQuoteVal, isPercent, obsDate, reportedWap);
  }

  private static String getMappedValue(
      Map<String, String> values, Map<String, String> targetToSource, String target) {
    String src = targetToSource.get(target);
    return src == null ? "" : values.getOrDefault(src, "");
  }

  private static RawBondInput toRawBondInput(BondMaster m, MarketObservation obs) {
    return new RawBondInput(
        m.isin(),
        m.issueDate().toString(),
        m.maturityDate().toString(),
        Double.toString(m.faceValue()),
        m.couponType().name(),
        Double.toString(m.couponRate()),
        Integer.toString(m.frequency()),
        m.dayCount().name(),
        m.rollConvention().name(),
        m.calendarId(),
        m.stubType().name(),
        m.currency(),
        m.discountCurveId(),
        m.spreadCurveId(),
        obs.quoteType().name(),
        Double.toString(obs.quoteValue()));
  }

  private ExtractedDataset extractRecords(DetectedFormat format, String content)
      throws IOException {
    if (format == DetectedFormat.JSON_OBJECT
        || format == DetectedFormat.JSON_ARRAY
        || format == DetectedFormat.NESTED_JSON) {
      return extractJsonDataset(content);
    }
    return extractCsvDataset(content);
  }

  private ExtractedDataset extractCsvDataset(String content) throws IOException {
    List<String> headers = List.of();
    List<ExtractedRecord> records = new ArrayList<>();
    try (PreparedCsv prepared = CsvSupport.openString(content);
        CSVParser parser = prepared.format().parse(prepared.reader())) {
      headers = List.copyOf(parser.getHeaderNames());
      Optional<String> headerErr = CsvSupport.validateHeaders(headers);
      if (headerErr.isPresent()) {
        throw new IllegalArgumentException(headerErr.get());
      }
      int rowNum = 1;
      for (CSVRecord rec : parser) {
        if (CsvSupport.isEffectivelyBlankRecord(rec)) {
          continue;
        }
        Map<String, String> rowMap = new LinkedHashMap<>();
        for (int i = 0; i < headers.size() && i < rec.size(); i++) {
          String val = rec.get(i);
          rowMap.put(headers.get(i), val == null ? "" : val);
        }
        records.add(new ExtractedRecord(rowNum++, rowMap));
      }
    }
    return new ExtractedDataset(headers, records);
  }

  private ExtractedDataset extractJsonDataset(String content) throws IOException {
    JsonNode root = JSON.readTree(content);
    List<Map<String, String>> rawMaps = new ArrayList<>();
    Set<String> allFieldNames = new LinkedHashSet<>();

    if (root.isArray()) {
      for (JsonNode item : root) {
        Map<String, String> flat = new LinkedHashMap<>();
        flattenJson("", item, flat);
        rawMaps.add(flat);
        allFieldNames.addAll(flat.keySet());
      }
    } else if (root.isObject()) {
      Map.Entry<String, JsonNode> arrayChild = findObjectArrayChild(root);
      if (arrayChild != null) {
        Map<String, String> topScalars = new LinkedHashMap<>();
        Iterator<Map.Entry<String, JsonNode>> rootFields = root.properties().iterator();
        while (rootFields.hasNext()) {
          Map.Entry<String, JsonNode> entry = rootFields.next();
          if (entry.getValue() != null
              && !entry.getValue().isObject()
              && !entry.getValue().isArray()) {
            topScalars.put(entry.getKey(), entry.getValue().asText(""));
          } else if (entry.getValue() != null && entry.getValue().isObject()) {
            flattenJson(entry.getKey(), entry.getValue(), topScalars);
          }
        }
        String arrayPrefix = arrayChild.getKey();
        for (JsonNode elem : arrayChild.getValue()) {
          Map<String, String> combined = new LinkedHashMap<>(topScalars);
          flattenJson(arrayPrefix, elem, combined);
          rawMaps.add(combined);
          allFieldNames.addAll(combined.keySet());
        }
      } else {
        Map<String, String> flat = new LinkedHashMap<>();
        flattenJson("", root, flat);
        rawMaps.add(flat);
        allFieldNames.addAll(flat.keySet());
      }
    }

    List<ExtractedRecord> records = new ArrayList<>(rawMaps.size());
    for (int i = 0; i < rawMaps.size(); i++) {
      records.add(new ExtractedRecord(i + 1, rawMaps.get(i)));
    }
    return new ExtractedDataset(List.copyOf(allFieldNames), records);
  }

  private static Map.Entry<String, JsonNode> findObjectArrayChild(JsonNode root) {
    Iterator<Map.Entry<String, JsonNode>> fields = root.properties().iterator();
    while (fields.hasNext()) {
      Map.Entry<String, JsonNode> entry = fields.next();
      JsonNode val = entry.getValue();
      if (val != null && val.isArray() && val.size() > 0 && val.get(0).isObject()) {
        return entry;
      }
    }
    return null;
  }

  private static void flattenJson(String prefix, JsonNode node, Map<String, String> out) {
    if (node == null || node.isNull()) {
      return;
    }
    if (node.isObject()) {
      Iterator<Map.Entry<String, JsonNode>> fields = node.properties().iterator();
      while (fields.hasNext()) {
        Map.Entry<String, JsonNode> entry = fields.next();
        String key = prefix.isEmpty() ? entry.getKey() : prefix + "." + entry.getKey();
        JsonNode val = entry.getValue();
        if (val == null || val.isNull()) {
          out.put(key, "");
        } else if (val.isObject()) {
          flattenJson(key, val, out);
        } else if (!val.isArray()) {
          out.put(key, val.asText(""));
        }
      }
    }
  }

  private static String signature(BondMaster m) {
    return m.issueDate()
        + "|"
        + m.maturityDate()
        + "|"
        + BigDecimal.valueOf(m.faceValue()).stripTrailingZeros().toPlainString()
        + "|"
        + m.couponType()
        + "|"
        + BigDecimal.valueOf(m.couponRate()).stripTrailingZeros().toPlainString()
        + "|"
        + m.frequency()
        + "|"
        + m.dayCount()
        + "|"
        + m.rollConvention()
        + "|"
        + m.calendarId().toUpperCase(Locale.ROOT)
        + "|"
        + m.stubType()
        + "|"
        + m.currency()
        + "|"
        + (m.discountCurveId() == null ? "" : m.discountCurveId())
        + "|"
        + (m.spreadCurveId() == null ? "" : m.spreadCurveId());
  }

  private static Map<String, String> mergeMappings(Map<String, String> a, Map<String, String> b) {
    Map<String, String> merged = new LinkedHashMap<>();
    if (a != null) {
      merged.putAll(a);
    }
    if (b != null) {
      merged.putAll(b);
    }
    return Map.copyOf(merged);
  }

  private static Map<String, String> safeMap(Map<String, String> m) {
    return m == null ? Map.of() : Map.copyOf(m);
  }

  private static String sha256String(String s) {
    try {
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      return HexFormat.of()
          .formatHex(md.digest((s == null ? "" : s).getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 unavailable", ex);
    }
  }

  private static void appendCsvRow(StringBuilder sb, PricedImportedRow r) {
    sb.append(r.row()).append(',');
    appendCsvCell(sb, r.isin());
    sb.append(',');
    appendCsvCell(sb, r.valuationDate());
    sb.append(',');
    appendCsvCell(sb, r.settlementDate());
    sb.append(',');
    appendCsvCell(sb, r.status());
    sb.append(',');
    appendCsvCell(sb, r.errorCode());
    sb.append(',');
    appendCsvCell(sb, r.errorDetail());
    sb.append(',');
    appendCsvCell(sb, r.cleanPrice());
    sb.append(',');
    appendCsvCell(sb, r.dirtyPrice());
    sb.append(',');
    appendCsvCell(sb, r.accrued());
    sb.append(',');
    appendCsvCell(sb, r.ytm());
    sb.append(',');
    appendCsvCell(sb, r.modifiedDuration());
    sb.append(',');
    appendCsvCell(sb, r.convexity());
    sb.append(',');
    appendCsvCell(sb, r.dv01());
    sb.append(',');
    appendCsvCell(sb, r.impliedPriceFromYield());
    sb.append(',');
    appendCsvCell(sb, r.reportedWeightedPrice());
    sb.append(',');
    appendCsvCell(sb, r.priceDiff());
    sb.append('\n');
  }

  private static void appendCsvCell(StringBuilder sb, String value) {
    if (value == null || value.isEmpty()) {
      return;
    }
    if (value.indexOf(',') < 0 && value.indexOf('"') < 0 && value.indexOf('\n') < 0) {
      sb.append(value);
      return;
    }
    sb.append('"');
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      if (c == '"') {
        sb.append("\"\"");
      } else {
        sb.append(c);
      }
    }
    sb.append('"');
  }

  private record ExtractedRecord(int row, Map<String, String> values) {}

  private record ExtractedDataset(List<String> fieldNames, List<ExtractedRecord> records) {}

  private record IndexedMaster(
      MasterValidationResult masterResult, String signature, boolean conflict) {}
}
