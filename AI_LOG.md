# AI Assistance Audit Log

Mandatory record of AI development tooling used (LLM pair-programming / coding agent under human review and test gating) and every mistake caught by tests, builds, or user reproduction during development, along with diagnosis and fix.

## Entry Template
- **Date / Phase:** YYYY-MM-DD — Phase X
- **What went wrong:** Brief description of the bug, wrong formula, date logic error, or bad assumption.
- **How it was diagnosed:** Test failure, code review, or command output that revealed the issue.
- **How it was fixed:** Specific code/config change made and verification run.

---

- **2026-12-04 — Phase 4**
  - **What went wrong:** In `RiskCalculatorTest.analyticDurationAndConvexityMatchCentralFiniteDifferences`, using step size `h = 1e-6` for the second-order central finite difference `(P(y+h) - 2*P(y) + P(y-h)) / h^2` produced `17.795006967962507` vs. analytic convexity `17.794841199970808` (error `1.66e-4 > 1e-4`), failing the test.
  - **How it was diagnosed:** The analytic formula in `RiskCalculator` was exact; the `1.66e-4` discrepancy came from IEEE-754 `double` catastrophic cancellation when dividing ~`1e-16` rounding error in `P(y+h) - 2*P(y) + P(y-h)` (`P ~ 100`) by `h^2 = 1e-12`.
  - **How it was fixed:** Switched to the optimal second-derivative step size $h \approx \epsilon_{\text{mach}}^{1/4} = 10^{-4}$ (and $10^{-5}$ for the first derivative) and tightened the convexity finite-difference tolerance from `1e-4` to `1e-6`. Verified all 42 tests pass.

- **2026-12-05 — Phase 8**
  - **What went wrong:** Running the 1M-bond benchmark under `-Xmx256m` threw `OutOfMemoryError: Java heap space`, even though `BenchmarkHarness` had reported `Live After GC: 5.6 MB`.
  - **How it was diagnosed:** Two issues combined: (1) `BenchmarkHarness` measured `Live After GC` *after* `runSinglePass` returned, when `ScheduleCache` was already eligible for GC; (2) `ScheduleCache.DEFAULT_MAX_ENTRIES = 65_536` retained up to ~3M `CashFlow` objects (~250–330 MB live heap across 12-thread concurrent inserts) alongside the 100k-row chunk buffer (~80 MB).
  - **How it was fixed:** Reduced `ScheduleCache.DEFAULT_MAX_ENTRIES` from `65_536` to `4_096` (~10–15 MB ceiling) with an `AtomicInteger` insert gate, and verified `-Xmx256m` completes 1M bonds cleanly.

- **2026-12-06 — Flexible Import Step 6**
  - **What went wrong:** `WebServerE2eTest.flexibleImportPreviewAndExecuteEndpointsEchoConfirmMappingsAndEligibility` failed twice: first with `INVALID_OVERRIDE` because `FlexibleImportService.extractJsonDataset` flattened wrapper-array children without their parent array key (`quote.rate` instead of `instruments.quote.rate`), and then with `eligibleCount expected <1> but was <0>` because top-level `"valuationDate"` in nested JSON failed to map to `valuation_date`.
  - **How it was diagnosed:** Tracing `InputFormatDetector.collectObjectPaths` vs. `FlexibleImportService.extractJsonDataset` showed `extractJsonDataset` omitted `arrayChild.getKey()` when flattening elements, and inspecting `ColumnMapper.normalizeHeader("valuationDate")` (`"valuationdate"`) against `column_aliases.json` revealed `"valuation date"` had no concatenated `"valuationdate"` alias unlike `"tradedate"`, `"issuedate"`, and `"maturitydate"`.
  - **How it was fixed:** Passed `arrayChild.getKey()` as the prefix in `extractJsonDataset` and added missing spaceless camelCase aliases (`"valuationdate"`, `"cleanprice"`, `"dirtyprice"`, `"discountcurveid"`, `"spreadcurveid"`, `"securitydescription"`) to `column_aliases.json`.

- **2026-12-06 — Flexible Import Step 7**
  - **What went wrong:** The Step 7 fixture suite (`FlexibleImportFixturesTest`) caught two edge-case defects: (1) `schema2_camel_array.json` produced `eligibleCount = 0` because camelCase JSON keys `parValue` and `paymentsPerYear` did not match spaced aliases `"par value"` and `"payments per year"`; (2) `edge_malformed.csv` (unclosed quote) threw an uncaught `UncheckedIOException` wrapping `CSVException` instead of returning `DetectedFormat.UNKNOWN`.
  - **How it was diagnosed:** Running `FlexibleImportFixturesTest` surfaced `UncheckedIOException: EOF reached before encapsulated token finished` at `CsvFileProfiler.profile` (`catch` only handled `IllegalArgumentException | IllegalStateException`) and showed `ColumnMapper.normalizeHeader` did not insert word boundaries on camelCase identifiers.
  - **How it was fixed:** Added `CAMEL_ACRONYM` and `CAMEL_LOWER_TO_UPPER` word-boundary splitting in `ColumnMapper.normalizeHeader` before lowercasing, and added `UncheckedIOException` handling in `CsvFileProfiler.profile`.

- **2026-12-06 — Web Upload Limit & Invalid-Row ISIN Preservation**
  - **What went wrong:** Uploading larger real-world bond CSVs failed with HTTP `413 PAYLOAD_TOO_LARGE`, and invalid rows in preview/eligibility tables rendered blank `ISIN` cells even when the source file included valid ISIN values.
  - **How it was diagnosed:** Javalin's default multipart/request size cap rejected multi-megabyte uploads before reaching `/api/import/preview`, and `CanonicalBond` only fell back to `master.isin()` / `observation.isin()`, which were `null` whenever row validation failed.
  - **How it was fixed:** Raised `BondWebServer.DEFAULT_MAX_REQUEST_SIZE_BYTES` to `50L * 1024 * 1024` (`50 MiB`) and added an explicit normalized `isin` field plus `CanonicalBond.withIsin(...)` in `FlexibleImportService` so rejected rows preserve their ISIN in eligibility reports; verified via `WebServerE2eTest` and `make test-local` (`110` tests passing).

- **2026-12-06 — Master-Only Preview `0 / 0 / 0 / 0` Bug**
  - **What went wrong:** Uploading a bond-master CSV shaped `(ISIN, Company Name, Face Value, Total Bonds, Listing Date, Maturity Date, Next Interest Payment Date)` rendered the 7-column mapping table in the UI while showing `ELIGIBLE 0, INELIGIBLE 0, UNQUOTED MASTERS 0, UNMATCHED OBSERVATIONS 0` and an empty ineligible table.
  - **How it was diagnosed:** CLI and live `POST /api/import/preview` reproduction showed `Next Interest Payment Date` triggered Layer 3 date-shape `AMBIGUOUS_MAPPING`, causing `FlexibleImportService.execute` to short-circuit with `HTTP 400 ERR` before calling `normalizeSingleSource`, returning `eligibleCount: 0, ineligibleCount: 0, ineligible: []`, while `bulk.js` caught the `400` payload and displayed default zeros.
  - **How it was fixed:** Scoped Layer 3 blocking date-shape `AMBIGUOUS_MAPPING` to opaque/generic headers (`colN`, `date`, `dt`) while keeping descriptive unrecognized dates (`Next Interest Payment Date`) unmapped with full evidence; enforced row-level evaluation (`eligible + ineligible == dataRowsRead`) across all non-empty single-source imports and explicit `"0 rows read"` diagnostics for header-only inputs; gated UI Unit dropdowns to rate/yield/price targets, wrapped full evidence text (`evidence-cell`), and cleared stale/default counts on fatal API errors.
