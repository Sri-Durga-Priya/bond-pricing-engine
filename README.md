# Bond Pricing Engine

## What it does
This engine calculates clean price, dirty price, accrued interest, yield to maturity, duration, convexity, and DV01 for fixed-coupon and zero-coupon Indian INR corporate bonds.
It accepts CSV and JSON bond files, resolves varying vendor column names deterministically, and checks market quotes against yield curves and holiday calendars.
Bad rows emit typed error codes in place while valid rows finish in input order with SHA-256 verification.

## Quick start
Run everything end to end inside Docker with one command:

```bash
make run
```

Run the test suite inside Docker (or run locally without Docker):

```bash
make test
make run-local
make test-local
```

Start the local web UI and HTTP API at `http://localhost:8080`:

```bash
make serve
```

## What you get
Running `make run` (or `make run-local`) prices 12 sample bonds in `data/sample/bond_master.csv` using `data/sample/holidays_IN_MUMBAI.csv` and a T+1 settlement lag.
It writes `target/sample_results.csv` with 10 priced rows and 2 error rows (`MATURED` and `BAD_DATE`), keeping exact input row order.
It also writes `target/sample_manifest.json` with engine version, rounding policy, row counts, and SHA-256 hashes of both the input and output files.

## How it works
```text
[CLI (picocli) / Web (Javalin)] -> [BatchJobService / JoinedBatchService / FlexibleImportService]
                                           |                               |
                                  [CsvSupport / ColumnMapper]     [ScheduleCache (4,096)]
                                           |                               |
                                           +---> [PURE DOMAIN (ArchUnit)] <+
                                                 dates, daycount, schedule,
                                                 pricing, solver, risk, curves
                                                       ^
                                                       |
                                             [DecimalOracle (BigDecimal tests)]
```

- **Adapters (`adapters/`):** Read CSV or JSON streams, detect headers/delimiters, map vendor names via `column_aliases.json`, expose the CLI (`BondEngineCli`), and serve HTTP endpoints (`BondWebServer`).
- **Application (`application/`):** Coordinate single-file streaming chunks (`BatchJobService`), ISIN master-quote joins (`JoinedBatchService`), staged flexible imports (`FlexibleImportService`), and bounded schedule caching (`ScheduleCache`).
- **Domain (`domain/`):** Pure Java finance logic enforced by `ArchUnit` with zero file or framework imports, using `StrictMath`, `LocalDate`, `NewtonSolver`, and `BrentSolver`.
- **Reference (`reference/`):** `DecimalOracle` implements slow 34-digit `BigDecimal` pricing strictly inside tests to verify `double` accuracy.

## Supported input formats
See [SUPPORTED_FORMATS.md](SUPPORTED_FORMATS.md) for CSV/JSON schemas, UTF-8 BOM and delimiter handling, the 4-layer mapping engine, and date/number parsing rules.

## Folder map
- `benchmarks/` - 1M-bond benchmark harness (`BenchmarkHarness.java`) and latest saved report (`latest_benchmark.txt`).
- `data/` - Sample bond master, trade/quote JSON, curves, Mumbai holidays (`data/sample/`), and synthetic generator (`data/generator/`).
- `docs/` - Pinned dependency table (`docs/DEPENDENCIES.md`).
- `src/` - Java 21 application source code organized by hexagonal layers.
- `tests/` - Unit, invariant, property, parity, architecture, HTTP E2E tests, and CSV fixtures (`tests/fixtures/`, `tests/resources/`).
- `web/` - Five offline HTML/JS/CSS UI pages plus locally bundled Chart.js (`web/vendor/`).

## Limits
- Rejects bonds missing core terms (`issueDate`, `frequency`, `dayCount`, or `settlementLag`), matured issues, and ambiguous numeric dates (`dd/MM` vs `MM/dd`).
- Does not price floating-rate notes, callable or puttable bonds, or non-`IN_MUMBAI` default calendars.
- Does not include persistent databases, user authentication, or live external market data feeds.

## Benchmarks, verification, and logs
- **Tests:** 117 automated tests passing (`make test-local`).
- **1M benchmark:** 171,958 bonds/sec (2026-12-06, `-Xmx4014m`), output SHA-256 `a2161506df9975bb179bb592ce8baeaa3d0c07de32140b977699d453dcdfe4a8` (`make bench`).
- **References:** See `docs/DEPENDENCIES.md` for pinned versions, `AI_LOG.md` for defects caught and fixed, and `SUBMISSION.md` for the technical write-up.
