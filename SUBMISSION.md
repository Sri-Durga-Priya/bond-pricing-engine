# Technical Submission: High-Precision Bond Pricing Engine

- **Submission Header:** `<Problem Number> – High-Precision Bond Pricing Engine`
- **Candidate Name:** `<Full Name>`
- **Institution & Roll Identifier:** `<College Name | Roll Number>`
- **GitHub Repository Link:** `https://github.com/Sri-Durga-Priya/bond-pricing-engine`
- **Target Commit Hash:** `<Exact 7-to-40 character SHA>`

---

## 1. Problem Definition
Institutional Indian corporate bond and NCD desks (`INR`) require a deterministic, audit-grade fixed-income valuation engine converting heterogeneous term sheets and market quotes into clean/dirty prices, accrued interest, yield to maturity, and rate sensitivities (`modifiedDuration`, `convexity`, `dv01`). Production feeds (up to 1,000,000 bonds) arrive with arbitrary CSV/JSON vendor headers, leap-year/month-end schedules, zero/negative yields, zero-coupon instruments, matured bonds, missing terms, and ~30% malformed rows, requiring reproducible outputs without crashing, fabricating missing terms, or reordering rows.

## 2. Solution Approach with Use Case
Pricing executes dynamically in IEEE-754 `double` with `StrictMath`, applying `HALF_UP` rounding (`6` decimals prices/risk, `8` decimals yields) solely during serialization. A `RawBondInput` / `CanonicalBond` flows through non-throwing validators into an immutable `Bond`, surfacing typed errors (`ErrorCode` / `ValidationError`) rather than exceptions.
**Use case:** Running `make run` processes `data/sample/bond_master.csv` (`12` INR NCDs) against `data/sample/holidays_IN_MUMBAI.csv` (`T+1` lag): `10` valid bonds (`CLEAN_PRICE`, stubs, `ZERO_COUPON`, zero/negative yields) price accurately while matured/bad-date rows emit typed errors and SHA-256 manifests. Arbitrarily named CSV/JSON uploads map deterministically through a 4-layer resolver before valuation.

## 3. User Interface Design
A five-page offline institutional UI (`web/index.html`, `bulk.html`, `curves.html`, `orderbook.html`, `proof.html`) served by Javalin `6.7.0` (`make serve`, port `8080`, `50 MiB` upload cap) uses semantic HTML/CSS (`:user-invalid`, `focus-visible`, 44px+ targets) and local Chart.js `4.4.8` (zero CDN). Views support single-bond pricing (`/api/price`), multi-file flexible CSV/JSON preview/mapping/batch execution (`/api/import/preview`, `/api/import/execute`, `/api/batch`), yield/spread curves (`/api/curves`), `ASSUMPTION_BASED` order-book elasticity (`/api/orderbooks/analyze`), and reproducibility proofs (`/api/proof`).

## 4. System Architecture & Technical Approach
**Hexagonal (Ports & Adapters)** architecture in Java 21 with pinned dependencies:
- **`domain/` (pure Java):** `DayCountRegistry` (`ACT/365`, `ACT/360`, `30/360 US`, `30E/360`, `ACT/ACT ISDA`), `HolidayCalendar` + EOM-preserving `DateRoll`, backward/stub `ScheduleGenerator`, `Pricer`/`Accrual`, analytic-derivative `NewtonSolver` + bracketed `BrentSolver` (`[-0.5, 5.0]`, tol `1e-12`, max `100` iterations), `RiskCalculator`, `IsinValidator` (Luhn), `BondValidator`, and `ImportValidator` (refusing to fabricate `issueDate`, `frequency`, `dayCount`, or `settlementLag`).
- **`application/`:** `PricingService`, bounded `ScheduleCache` (`4,096` entries), `BatchJobService`, and `FlexibleImportService` (master-quote ISIN joins).
- **`adapters/`:** Zero-`Map` hot-path `ColumnMapper` (`int[16]`), deterministic 4-layer `AliasMappingResolver` (exact alias JSON, fuzzy token overlap, content inference, header-fingerprint `SavedMappingStore`), streaming Commons CSV reader/writer, Jackson manifests, `picocli` CLI, and `Javalin` routes.

## 5. Invariants, Concurrency & Edge Conditions
- **Invariants (`110` passing tests):** `DecimalOracle` (`34`-digit `BigDecimal` Taylor `ln`/`exp`) matches `Pricer` within `1e-9` across `10,000` random bonds; `jqwik` verifies yield monotonicity, `price->yield->price` round-trip (`< 1e-9`), and zero-coupon closed form; `ArchUnit` enforces pure `domain/` boundaries; `EdgeCasesTest` covers `29 Feb`, EOM, zero/negative yields, matured, and 100-year bonds; flexible-import tests verify 4-layer mapping, unmapped missing-term detection, and `eligible + ineligible == dataRowsRead`.
- **Concurrency:** `100,000`-row chunks execute lock-free into preallocated disjoint `PriceResult[]` indices, serialized strictly in input order (`30%` garbage-row resilient; single/multi-thread hashes identical).

## 6. Empirical Benchmarks & Performance Metrics
Measured on **Windows 11 (`amd64`), 12-core Intel64 CPU, 16,052 MB RAM, Java 21.0.2** using `SyntheticBondGenerator` (`1,000,000` bonds, seed `20261205`, 70% `YIELD` / 30% `CLEAN_PRICE`, `920,975 OK` / `79,025 ERR`, 10 chunks of 100k, 12 threads, 20k warmup):
- **Post-Phase-8 Optimization:** Baseline `8.962 s` (`111,582 bonds/sec`) improved to `4.936 s` (`202,603 bonds/sec`) via allocation-free rounding and single-pass `StrictMath.pow` risk accumulation; bounded `-Xmx256m` completed in `6.001 s` (`166,630 bonds/sec`, `4.8 MB` live heap).
- **Current `make bench` (`-Xmx4014m`):** **`6.382 s` (`156,679 bonds/sec`, `p50=328.93 ms`, `p99=572.84 ms`, live heap after GC `6.1 MB`)**, byte-identical output SHA-256 `a2161506df9975bb179bb592ce8baeaa3d0c07de32140b977699d453dcdfe4a8`.

## 7. Trade-Off Analysis & Scalability Limits
At `10M+` rows, single-threaded `CsvBatchReader` (`35.2%`) and `CsvBatchWriter` (`12.7%`) cap throughput, and `100k`-row `RawBondInput` string chunks retain transient heap. Scaling `10x` requires byte-slice mmap/NIO tokenization and worker-sharded CSV outputs merged sequentially.

## 8. AI Assistance Audit Log
Developed using AI coding assistance (LLM pair-programming agent) under strict human specification and automated test gating. Real flaws caught and documented in `AI_LOG.md`:
1. **Finite-Difference Cancellation (Phase 4):** `RiskCalculatorTest` step `h = 1e-6` suffered `1.66e-4` error; fixed with $h = 10^{-4}$ ($\epsilon^{1/4}$).
2. **Bounded-Heap OOM (Phase 8):** `ScheduleCache` (`65,536`) exceeded `-Xmx256m`; capped to `4,096`.
3. **Preview Short-Circuit Bug:** Unrecognized `Next Interest Payment Date` triggered blocking Layer 3 `AMBIGUOUS_MAPPING` (`HTTP 400`), returning `0` eligible/ineligible counts until scoped to opaque headers with explicit `eligible + ineligible == dataRowsRead` enforcement.
