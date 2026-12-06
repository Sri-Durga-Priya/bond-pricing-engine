# AI Assistance Audit Log

Mandatory record of any mistake caught by tests, builds, or human review during development, along with diagnosis and fix.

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
