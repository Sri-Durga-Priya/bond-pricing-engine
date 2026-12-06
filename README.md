# High-Precision Bond Pricing Engine

Deterministic, high-throughput bond pricing, yield-to-maturity solver, interest-rate risk, and streaming batch engine targeting Indian corporate bonds / NCDs (`INR`), built in **Java 21** using **Hexagonal (Ports & Adapters)** architecture.

---

## One-Command End-to-End Execution

```bash
make run
```

This builds the multi-stage Docker image (`eclipse-temurin:21.0.13_9-jdk-noble` -> `eclipse-temurin:21.0.13_9-jre-noble`) and executes the engine end-to-end on `data/sample/bond_master.csv` with `data/sample/holidays_IN_MUMBAI.csv` (completes in well under 3 minutes), producing `target/sample_results.csv` and `target/sample_manifest.json` with input/output SHA-256 digests.

### All `Makefile` Commands

| Command | Description |
|---|---|
| `make run` | Build multi-stage Docker image (`-DskipTests`) and run end-to-end on sample data inside Docker |
| `make test` | Run the full JUnit 5, jqwik, BigDecimal parity, and ArchUnit test suite inside Docker |
| `make run-local` | Build shaded JAR via Maven Wrapper (`./mvnw` / `mvnw.cmd`) and run locally on sample data |
| `make test-local` | Run the full test suite and JaCoCo coverage report locally |
| `make bench` | Generate 1,000,000 synthetic bonds (`seed=20261205`) and run `benchmarks/BenchmarkHarness.java` |
| `make format` | Apply Spotless Java formatting across `src/` and `tests/` |
| `make serve` | Package shaded JAR and launch offline-capable Javalin Web API & UI on `http://localhost:8080` |
| `make clean` | Clean build artifacts |

### Custom CLI Batch Invocation

```bash
java -jar target/bond-engine.jar price-batch \
  --input data/sample/bond_master.csv \
  --output target/sample_results.csv \
  --manifest target/sample_manifest.json \
  --calendar data/sample/holidays_IN_MUMBAI.csv \
  --calendar-id IN_MUMBAI \
  --valuation-date 2026-03-16 \
  --lag 1

java -jar target/bond-engine.jar serve --port 8080 --web-dir web --data-dir data
```

### Extended Modules (Phases 10–12 & Flexible Import)
- **Phase 10 (Yield & Spread Curves):** `YieldCurve`, `SpreadCurve`, `LinearInterpolator`, `LogDiscountInterpolator`, continuous zero-rate normalization, bps-to-decimal boundary conversion, and `QuoteType.CURVE`.
- **Phase 11 (Order-Book Elasticity):** `OrderBook` + `ElasticityModel` (`ASSUMPTION_BASED` midpoint demand curve, arc elasticity, OLS log-log regression) and `MarketQuotesReader` for `data/sample/market_quotes.json`.
- **Phase 12 (Offline Web API & UI):** `BondWebServer` (Javalin `6.7.0` `/api/*` endpoints, `50 MiB` request cap) + five offline pages in `web/` powered by local Chart.js `4.4.8` (`web/vendor/chart.umd.min.js`, zero external CDN).
- **Flexible Import Layer (see `SUPPORTED_FORMATS.md`):** Deterministic 4-layer schema resolver (`AliasMappingResolver`, `InputFormatDetector`, `SavedMappingStore`, `ImportValidator`, `FlexibleImportService`) supporting heterogeneous CSV/JSON masters, NSE trade reports, ISIN joins, and strict non-fabrication of missing bond terms.

---

## Architecture Flow

```text
  [CLI (picocli)] ──▶ [BatchJobService] ──▶ [PricingService (Facade)]
                            │                         │
                            ▼                         ▼
                  [CsvBatchReader/Writer]    [BondValidator (Chain)]
                  [ColumnMapper (Adapter)]            │
                  [RunManifestWriter (JSON)]          ▼
                                             [ScheduleCache (Decorator)]
                                                      │
                                                      ▼
                            ┌─────────────────── PURE DOMAIN ───────────────────┐
                            │ model (Bond, CashFlow, PriceResult, ErrorCode)    │
                            │ dates (HolidayCalendar, RollConvention, DateRoll) │
                            │ daycount (Strategy + DayCountRegistry)            │
                            │ schedule (ScheduleGenerator: backward, stubs, ZCB)│
                            │ pricing (Pricer, Accrual)                         │
                            │ solver (NewtonSolver -> BrentSolver [-0.5, 5.0])  │
                            │ risk (RiskCalculator: ModDur, Convexity, DV01)    │
                            └───────────────────────────────────────────────────┘
                                                      ▲
                                                      │ (Test-only parity oracle)
                                            [DecimalOracle (BigDecimal)]
```

- **Hard Boundary (`ArchUnit` enforced):** `domain/` has zero imports from `application/`, `adapters/`, `reference/`, `java.io`, `java.nio`, Jackson, Commons CSV, or picocli.
- **Determinism:** All pricing math uses `StrictMath`, `LocalDate` (no timezone/clock dependency), `Locale.ROOT`, parallel worker writes exclusively to disjoint preallocated `results[i]` indices, and output-only `HALF_UP` rounding (`6` decimals for prices/risk, `8` for yields).

---

## Strict Dependency & Base Image Pinning

Every dependency, Maven plugin, wrapper distribution, and Docker base image uses an exact pinned version (no ranges, `LATEST`, or `SNAPSHOT`):

| Component | Exact Pinned Artifact / Tag |
|---|---|
| Docker Builder / Runtime | `eclipse-temurin:21.0.13_9-jdk-noble` / `eclipse-temurin:21.0.13_9-jre-noble` |
| Maven Wrapper / Maven | `maven-wrapper-distribution:3.3.4` / `apache-maven:3.9.16` |
| Build & Quality Plugins | `compiler:3.16.0`, `surefire:3.6.1`, `jar:3.5.1`, `shade:3.6.2`, `jacoco:0.8.14`, `spotless:3.11.0` |
| Runtime Libraries | `jackson-databind:2.23.0`, `jackson-datatype-jsr310:2.23.0`, `commons-csv:1.14.1`, `picocli:4.7.7`, `javalin:6.7.0`, `slf4j-simple:2.0.20` |
| Frontend Assets | Local `Chart.js 4.4.8` (`web/vendor/chart.umd.min.js`, zero CDN) |
| Test Libraries | `junit-bom:5.14.5`, `jqwik:1.10.2`, `archunit-junit5:1.5.1` |

---

## Verification Summary

- **110 automated tests** (`make test-local`: `0` failures, `0` errors, `0` skipped) across unit, edge (`29 Feb`, EOM, zero/negative yields, 100-year bond, matured), invariant (`eligible + ineligible == dataRowsRead`), `jqwik` property tests, `DecimalOracle` `BigDecimal` parity (`10,000` random bonds within `1e-9`), `ArchUnit` hexagonal rules, 30%-garbage-row resilience, cross-thread SHA-256 determinism, curve/spread pricing, order-book elasticity, 4-layer flexible-import fixtures, and Javalin HTTP/UI E2E verification.
- **1M-bond benchmark (`make bench`):** `156,679 bonds/sec` (`6.382 s`, `p50 = 328.93 ms`, `p99 = 572.84 ms` on 12-core Windows 11, `-Xmx4014m`), output SHA-256 `a2161506df9975bb179bb592ce8baeaa3d0c07de32140b977699d453dcdfe4a8`. See `AI_LOG.md` for the mandatory AI mistake & fix audit log.
