# Technical Submission: High-Precision Bond Pricing Engine

- **Author:** `<TO BE FILLED BY AUTHOR>`
- **Institution / Role:** `<TO BE FILLED BY AUTHOR>`
- **Email / GitHub:** `<TO BE FILLED BY AUTHOR>`

---

## 1. Problem Definition
Institutional Indian corporate bond and NCD desks (`INR`) require a deterministic, audit-grade fixed-income valuation engine capable of converting term sheets and market quotes (yield or clean/dirty price) into clean/dirty prices, accrued interest, yield to maturity, and interest-rate sensitivities (`modifiedDuration`, `convexity`, `dv01`). Production batches up to 1,000,000 bonds contain messy vendor headers, leap-year/month-end schedules, zero/negative yields, zero-coupon instruments, matured bonds, and ~30% malformed rows, yet must execute reproducibly across machines without crashing or reordering outputs.

## 2. Solution Approach with Use Case
We compute all pricing math dynamically from input term sheets using IEEE-754 `double` and `StrictMath`, applying `HALF_UP` rounding (6 decimals prices/risk, 8 decimals yields) solely during output serialization. A `RawBondInput` record flows through a Chain-of-Responsibility validator into an immutable `Bond`, preventing exceptions from escaping.
**Use case:** A treasury risk analyst runs `make run` on `data/sample/bond_master.csv` (`12` mixed INR NCDs) against `data/sample/holidays_IN_MUMBAI.csv` (`T+1` settlement). Ten valid bonds (including `CLEAN_PRICE` quotes, `SHORT_FRONT`/`LONG_FRONT`/`SHORT_BACK` stubs, `ZERO_COUPON`, zero/negative yields) price accurately, while matured (`MATURED`) and invalid-date (`BAD_DATE`) rows emit typed error rows alongside a SHA-256 manifest.

## 3. UI Design
A five-page offline institutional web UI (`web/index.html`, `bulk.html`, `curves.html`, `orderbook.html`, `proof.html`) is served by Javalin `6.7.0` (`make serve` on port `8080`) using semantic HTML/CSS (`:user-invalid`, `focus-visible`, 44px+ targets) and locally bundled Chart.js `4.4.8` (`web/vendor/chart.umd.min.js`, zero CDN). Views cover single-bond pricing & cash-flow charts (`/api/price`), CSV batch uploads & sample manifest (`/api/batch`, `/api/batch/sample`), yield/spread curve exploration (`/api/curves`), `ASSUMPTION_BASED` order-book elasticity (`/api/orderbooks/analyze`), and live reproducibility diagnostics (`/api/proof`).

## 4. System Architecture and Technical Approach
The system uses **Hexagonal (Ports & Adapters)** architecture in Java 21 with zero unapproved frameworks:
- **`domain/` (pure Java):** `DayCount` strategy + `DayCountRegistry` (`ACT/365`, `ACT/360`, `30/360 US`, `30E/360`, `ACT/ACT ISDA`), `HolidayCalendar` + `RollConvention` + EOM-preserving `DateRoll`, backward/stub `ScheduleGenerator`, `Pricer`/`Accrual`, analytic-derivative `NewtonSolver` with bracketed `BrentSolver` (`[-0.5, 5.0]`, tol `1e-12`, max 100 iterations), `RiskCalculator`, and `BondValidator` chain returning sealed `PriceResult` (`Ok | Err`).
- **`application/`:** `PricingService` facade (`INTERNAL_ERROR` safety net), bounded `ScheduleCache` decorator (`4,096` entries), and `BatchJobService`.
- **`adapters/`:** `ColumnMapper` adapter (header-to-index `int[16]`, zero per-row `Map`), streaming Apache Commons CSV chunk reader/writer, `CsvHolidayCalendarLoader` (verified 2024–2026 NSE/NCL Debt Segment holidays + programmatic Sat/Sun weekends), Jackson `RunManifestWriter`, and `picocli` CLI.

## 5. Invariants, Concurrency, and Edge Conditions
- **Invariants (`76` passing tests):** `DecimalOracle` (`34`-digit `BigDecimal` with Taylor `ln`/`exp`) matches `Pricer` within `1e-9` across `10,000` random bonds (`4.76 s`); `jqwik` proves yield monotonicity, `price->yield->price` round-trip (`< 1e-9`), and zero-coupon closed form; `ArchUnit` enforces pure `domain/` boundaries; `EdgeCasesTest` verifies `29 Feb`, EOM, zero/negative yields, matured bonds, and 100-year (`400`-period) bonds.
- **Concurrency & Determinism:** Chunks of `100,000` rows split across disjoint index ranges `[from, to)` written lock-free into preallocated `PriceResult[]`, then serialized strictly in input order. Single-thread and 8-thread runs produce byte-identical SHA-256 hashes; 30% garbage rows (`300/1,000`) complete without halting.

## 6. Empirical Benchmarks
Measured on **Windows 11 (`amd64`), 12-core Intel64 CPU, 16,052 MB RAM, Java 21.0.2** using `SyntheticBondGenerator` (`1,000,000` bonds, seed `20261205`, 70% `YIELD` / 30% `CLEAN_PRICE`, `920,975 OK` / `79,025 ERR`, 10 chunks of 100k, 12 threads, after 20k-row JIT warmup):
- **Baseline:** `8.962 s` (`111,582 bonds/sec`, `p50=612.18 ms`, `p99=1394.00 ms`); `Format+Write` dominated at `49.0%` (`4.393 s`, 7M `BigDecimal` allocations).
- **Optimized (`make bench`, `-Xmx4014m`):** **`4.936 s` (`202,603 bonds/sec`, `p50=252.03 ms`, `p99=613.25 ms`)**; `Format+Write` dropped 7.8x to `0.566 s` (`11.5%`) via an allocation-free rounding fast path + single-pass `StrictMath.pow` risk accumulation.
- **Bounded Memory (`-Xmx256m`):** **`6.001 s` (`166,630 bonds/sec`, live heap after GC `4.8 MB`)**, identical output SHA-256 `a2161506df9975bb179bb592ce8baeaa3d0c07de32140b977699d453dcdfe4a8`.

## 7. Trade-offs and 10x Scalability Limits
At `10M+` rows, single-threaded `CsvBatchReader` (`32.5–35.8%`) and `CsvBatchWriter` (`~10%`) become the ceiling, and `100k`-row `RawBondInput` string chunks consume ~80 MB transient heap. Scaling 10x further would replace Commons CSV string allocation with byte-slice parsing and shard output files across workers before concatenation.

## 8. AI Assistance Audit Log
Developed with AI coding assistance under human review and test verification. Two real mistakes caught and fixed (`AI_LOG.md`):
1. **Phase 4:** `RiskCalculatorTest` finite-difference convexity step `h = 1e-6` suffered `1.66e-4` catastrophic cancellation in `double`; fixed using optimal $h = 10^{-4}$ ($\epsilon^{1/4}$) and tightened tolerance to `1e-6`.
2. **Phase 8:** `ScheduleCache.DEFAULT_MAX_ENTRIES = 65_536` caused `OutOfMemoryError` at `-Xmx256m` (~3M cached `CashFlow` objects); capped to `4,096` with an `AtomicInteger` gate.
