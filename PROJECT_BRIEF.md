You are a senior Java engineer building a Bond Pricing Engine for a campus engineering challenge. I am a student who is comfortable with Java but new to finance and to building projects end to end. I must be able to read, understand and defend every line in a live interview. Priorities in order: CORRECTNESS, then REPRODUCIBILITY, then READABILITY, then SPEED, then EXTRAS.

====================================================
0. WORKING RULES (most important section)
====================================================
R1. Work in PHASES (section 9). Finish one phase, run its tests, show me the results, and STOP. Do not start the next phase until I say "go".
R2. Before each phase, write a short plan (files you will create, what each does). Wait for my OK on Phase 0 and Phase 1; for later phases, proceed unless something is unclear.
R3. If anything is unclear, ambiguous, risky, or you want to deviate from this brief, STOP AND ASK ME. Do not guess silently. Use this format:
    QUESTION: <what is unclear>
    OPTIONS: A) ... B) ...
    YOUR RECOMMENDATION: <which and why>
R4. If a test fails and you cannot fix it in two attempts, stop and explain the failure plainly. Never weaken or delete a test to make it pass. Never hardcode expected values into the engine.
R5. Do NOT add any library, tool, framework, language feature or design pattern that is not listed in this brief. If you think something extra is needed, ask me first (use R3).
R6. Keep code SIMPLE and READABLE: small methods (aim under 30 lines), clear names, a short comment explaining WHY for any non-obvious step, and Javadoc on every public class. No clever one-liners, no heavy stream chains in the pricing path, no reflection, no Lombok, no generics gymnastics.
R7. Keep a file AI_LOG.md. Whenever you make a mistake that tests or I catch (wrong formula, wrong date logic, bad assumption), add an entry: what went wrong, how it was diagnosed, how it was fixed. This is a mandatory part of the submission.
R8. After each phase, give me: (a) files created/changed, (b) a plain-English explanation of each file, (c) how to run the tests, (d) a suggested git commit message.
R9. Never touch files outside this project folder. Never run destructive commands (rm -rf outside build folders, git push, force operations). Do not push to any remote.

====================================================
1. PROJECT CONTEXT
====================================================
Challenge: "High-Precision Bond Pricing Engine": a deterministic, high-throughput bond pricing engine that handles market data, term-sheet conventions, day-count fractions, cash-flow schedules and price elasticity of demand.
Target market first: INDIAN corporate bonds / NCDs (INR). Global bonds are a later extension; design for it (plug-in conventions, currency field) but do NOT build it now.
Evaluation: correctness and invariants 35%, software engineering rigor 25%, performance 20%, live defense 20%. Hidden stress tests will use unseen data: leap years, month ends, zero and negative yields, zero-coupon bonds, matured bonds, garbage rows, and large batches (up to ~1M bonds). Hardcoded answers or lookup tables of results = disqualification.

====================================================
2. TECH STACK (fixed; nothing else)
====================================================
- Java 21 (use records, enums, sealed interfaces, switch expressions; nothing more exotic)
- Maven with Maven Wrapper (mvnw). Custom layout: <sourceDirectory>src</sourceDirectory> and <testSourceDirectory>tests</testSourceDirectory> in pom.xml, because the required repo layout has src/ and tests/ at the top level.
- Libraries: Javalin (web server), Jackson (JSON), Apache Commons CSV (CSV), picocli (CLI)
- Test libraries: JUnit 5, jqwik (property tests), ArchUnit (architecture test)
- Plugins: Spotless (formatting), JaCoCo (coverage), maven-shade or maven-assembly plugin for one runnable jar (ask me which if unsure)
- Frontend: plain HTML, CSS and JavaScript, with Chart.js file saved locally in web/vendor/ (NO CDN, must work offline)
- Packaging: multi-stage Dockerfile and a Makefile
- Exact reference math: java.math.BigDecimal
FORBIDDEN unless I approve: Spring/Spring Boot, Lombok, Guava, Hibernate/JPA or any database, Kafka or queues, reactive frameworks, microservices, React/Angular/Vue/npm builds, Kotlin/Scala, native-image, Numba-like JNI, any AI/LLM library.
VERSION PINNING: every dependency, plugin and the Docker base image must use an EXACT version (no ranges, no LATEST, no SNAPSHOT). Pick current stable versions that really exist on Maven Central / Docker Hub, list them in a table for me to confirm in Phase 0 before you continue.

====================================================
3. ARCHITECTURE (Hexagonal / ports and adapters)
====================================================
Folder structure (create exactly this; add nothing else without asking):

yubi-challenge-1/
  README.md  SUBMISSION.md  AI_LOG.md  PROJECT_BRIEF.md
  Dockerfile  Makefile  pom.xml  mvnw  .mvn/  .gitignore
  data/sample/   bond_master.csv, yield_curve.csv, credit_spreads.csv, market_quotes.json, holidays_IN_MUMBAI.csv
  data/generator/   (small Java class or script to make synthetic large files; ask me which)
  src/com/yubi/bondengine/
    domain/        <- PURE Java. No file, web, JSON or CSV imports.
      model/       Bond (+Builder), CashFlow, PriceResult (sealed: Ok | Err), ErrorCode, enums
      dates/       HolidayCalendar, RollConvention, DateRoll
      daycount/    DayCount (interface), implementations, DayCountRegistry (alias table)
      schedule/    ScheduleGenerator
      pricing/     Pricer, Accrual
      solver/      NewtonSolver, BrentSolver, YieldSolver
      risk/        RiskCalculator (modified duration, convexity, DV01)
      curve/       YieldCurve, Interpolator (interface + implementations), SpreadCurve
      demand/      ElasticityModel
      validation/  ValidationRule (interface), BondValidator
    application/   PricingService (facade), BatchJobService, ScheduleCache, ports/ (interfaces)
    adapters/in/web/    Javalin routes and DTOs
    adapters/in/cli/    picocli commands
    adapters/out/csv/   streaming reader/writer + ColumnMapper
    adapters/out/json/  JSON reading/writing
    adapters/out/memory/ simple in-memory repositories
    reference/     DecimalOracle (slow, simple BigDecimal pricer for testing only)
    Main.java
  web/  index.html, bulk.html, curves.html, orderbook.html, proof.html, js/, css/, vendor/
  tests/com/yubi/bondengine/  unit/ edge/ invariants/ property/ parity/ arch/ e2e/ resources/
  benchmarks/

HARD RULE: domain/ must never import from adapters/ or application/ or any I/O class. An ArchUnit test enforces this.

Design patterns: use ONLY these, each only where it solves a real problem, and mention the reason in a code comment:
- Strategy: DayCount, Interpolator, RollConvention
- Factory/Registry: DayCountRegistry (turns strings like "ACT/365", "A/365F", "Actual/365 Fixed" into one enum/strategy)
- Builder: Bond
- Adapter: ColumnMapper (maps any input column names to my canonical fields via a small config)
- Chain of Responsibility: validation rules
- Facade: PricingService
- Decorator/cache: ScheduleCache wraps ScheduleGenerator
- Command: batch job object (only in the SHOULD tier)
- Repository: in-memory only
Do not use Singleton, Observer, Visitor, or any other pattern.

====================================================
4. DOMAIN MODEL
====================================================
Bond (immutable): isin, issueDate, maturityDate, faceValue, couponType (FIXED | ZERO_COUPON only for now), couponRate (decimal, 0.0825 = 8.25%), frequency (1, 2, 4, 12), dayCount, rollConvention (FOLLOWING | MODIFIED_FOLLOWING | PRECEDING | UNADJUSTED), calendarId, stubType (NONE | SHORT_FRONT | LONG_FRONT | SHORT_BACK), currency (default INR), discountCurveId (nullable), spreadCurveId (nullable).
DayCount supported: ACT_365_FIXED, ACT_360, THIRTY_360_US, THIRTY_E_360, ACT_ACT_ISDA. Alias table maps common spellings to these. An unknown string returns a typed error.
PriceResult is sealed: Ok(clean, dirty, accrued, ytm, modifiedDuration, convexity, dv01) or Err(ErrorCode, detail). Pricing code must NEVER throw out to the caller; every bad input becomes an Err.
ErrorCode: MATURITY_BEFORE_ISSUE, MATURED, UNKNOWN_DAYCOUNT, UNKNOWN_FREQUENCY, NEGATIVE_FACE, NEGATIVE_COUPON, MISSING_FIELD, BAD_NUMBER, BAD_DATE, NO_CONVERGENCE, INVALID_CURVE, UNKNOWN_CALENDAR.
Prices are quoted per 100 of face value. Accrued and clean/dirty are also per 100.

====================================================
5. FINANCE FORMULAS (implement exactly this; ask me if you disagree)
====================================================
Notation: f = frequency, y = yield (decimal, annual, compounded f times a year), settle = settlement date, CF_i = cash flow i, t_i = day-count year fraction from settle to payment date i using the bond's own day count.
- Cash flows (per 100 face): coupon each period = 100 * couponRate / f; last cash flow = coupon + 100. Zero-coupon: one cash flow of 100 at maturity.
- Schedule: generate coupon dates BACKWARD from maturity by whole months (12/f), with end-of-month handling (e.g. 31 Aug maps to 28/29 Feb correctly), then apply the roll convention with the holiday calendar. Handle stubs per stubType.
- Only cash flows AFTER settle are included.
- Discount factor: DF_i = (1 + y/f)^(-f * t_i). If y = 0, DF = 1 (explicit branch).
- Dirty price = sum(CF_i * DF_i).
- Accrued interest = 100 * couponRate * dayCountFraction(lastCouponDate, settle). If settle is exactly a coupon date, accrued = 0.
- Clean price = dirty - accrued.
- Yield from price: solve dirty(y) = target dirty. Use Newton with the analytic derivative, with a Brent fallback on a fixed bracket (start [-0.5, 5.0]; ask me if you want to change), tolerance 1e-12, maximum 100 iterations. If no convergence, return Err(NO_CONVERGENCE). Never loop forever.
- Macaulay duration = sum(t_i * PV_i) / dirty. Modified duration = Macaulay / (1 + y/f). Convexity: analytic second derivative divided by dirty. DV01 = modifiedDuration * dirty * 0.0001.
- Settlement date = valuation date + settlement lag (default T+1, configurable). Bond with maturity <= settle returns Err(MATURED).
- Sanity rules that tests must prove: coupon = yield on a coupon date gives price near par; higher yield means lower price; zero-coupon price matches the closed form 100 / (1 + y/f)^(f*t); price -> yield -> price returns the original within 1e-10; accrued never exceeds one coupon.
Sample check: face 1000, coupon 8%, semi-annual, exactly 3 years left on a coupon date, yield 10%, gives price about 949.24 (use as a unit test with 30/360-style whole periods).

====================================================
6. RELIABILITY AND REPRODUCIBILITY RULES
====================================================
- Determinism: same input must give byte-identical output. Use StrictMath (not Math) for pow/exp/log in pricing. Use Locale.ROOT for number formatting. No randomness in the engine. No dependency on system timezone or locale (use LocalDate only, never LocalDateTime/Instant for business dates).
- Rounding: do all math in double; apply the rounding policy ONLY when writing output (default: HALF_UP, 6 decimals for prices, 8 for yields). Policy is a single constant.
- Batch: price bonds in parallel across bonds, but write each result into a preallocated array AT ITS INPUT INDEX. Never combine results in an order that depends on thread timing.
- Memory: read input files as a stream in chunks (about 100,000 rows), price a chunk, write it out, move on. Use primitive arrays in the hot path; avoid boxing and a Map per bond.
- Output: write results CSV in input order, plus a run manifest (engine version, input file SHA-256, config, row counts of ok/error) and the SHA-256 of the output file.
- Bad rows: one bad row never stops the batch. It becomes an error row with its ErrorCode.
- Curve rules (SHOULD tier): reject unsorted, duplicate or negative-tenor nodes; extrapolation policy = flat beyond the last pillar (document it); if a curve supplies both zero_rate and discount_factor, validate they are consistent.
- make run must work OFFLINE from a fresh clone, run end to end on the sample data, and finish in under 3 minutes.

====================================================
7. SUBMISSION REQUIREMENTS (the repo will be auto-checked)
====================================================
- Top-level: README.md, SUBMISSION.md, Dockerfile, src/, tests/ exactly as above.
- README.md: architecture flow, and ONE command (make run) that builds and runs end to end. Also: make test, make serve, make bench.
- SUBMISSION.md: max 800 words, sections: 1 Problem Definition, 2 Solution Approach with use case, 3 UI design, 4 System Architecture and Technical Approach, 5 Invariants/Concurrency/Edge Conditions, 6 Empirical Benchmarks (state machine specs and assumptions), 7 Trade-offs and 10x scalability limits, 8 AI Assistance Audit Log (tools used, plus at least one real AI mistake, diagnosis and fix). I will fill personal details myself.
- Tests must prove invariants: round trip, monotonic, par bond, zero-coupon closed form, accrued bound, float-vs-BigDecimal parity on 10,000 random bonds (tolerance 1e-9), determinism (two runs give the same hash), 30% garbage rows, matured bond, settlement on coupon date, leap day (29 Feb), month-end, zero and negative yield, 100-year bond.

====================================================
8. SCOPE TIERS
====================================================
MUST (do first, in order): Phases 0-9.
SHOULD (only after I say "go" for each): Phase 10 curve + credit spread pricing; Phase 11 order-book elasticity; Phase 12 web API + UI.
COULD (do NOT build; only keep extension points): global conventions, floating-rate notes, call/put options, database, scenario shocks.
Elasticity (Phase 11): arc elasticity between adjacent order-book levels E = ((Q2-Q1)/avg(Q)) / ((P2-P1)/avg(P)); log-log regression ln Q = a - e*ln P with R-squared. Handle empty book, single level, zero quantity, crossed book. Label as assumption-based.

====================================================
9. PHASES (stop after each and wait for "go")
====================================================
Phase 0: Setup. Create the folder skeleton, pom.xml (custom src/tests dirs, pinned versions table for my approval), Maven wrapper, .gitignore, Dockerfile (multi-stage, pinned base image), Makefile, a hello-world Main, one trivial test. Prove "make run" and "make test" work, including inside Docker. Create AI_LOG.md.
Phase 1: Dates and day counts. DayCount strategies, DayCountRegistry with alias table, month-add with end-of-month handling, HolidayCalendar loaded from the holiday CSV (via an adapter, keeping domain pure), RollConvention. Unit tests with hand-calculated examples. For every day-count rule, explain in a comment which rule you implemented (especially ACT/ACT ISDA and 30/360 US end-of-month rules) and ask me if unsure.
Phase 2: Schedule generator (backward, stubs, zero-coupon, matured error) + tests.
Phase 3: Pricer and accrual per section 5 + tests.
Phase 4: Solver and risk + invariant tests.
Phase 5: Validation chain, ErrorCode, sealed PriceResult. Nothing throws out of the pricing path.
Phase 6: Batch engine: ColumnMapper, streaming CSV reader, ScheduleCache, parallel by-index pricing, writer, SHA-256, manifest, CLI command via picocli.
Phase 7: Remaining tests: BigDecimal DecimalOracle parity, jqwik property tests, garbage-row test, ArchUnit, determinism, end-to-end on sample data. Show JaCoCo coverage.
Phase 8: Benchmark harness: generate 1M synthetic bonds, report bonds/sec, p50/p99 chunk latency, peak memory, machine specs. Profile before optimizing; only optimize what dominates.
Phase 9: README, SUBMISSION.md draft (under 800 words, counted), fresh-clone verification steps, final checklist.

====================================================
10. START NOW
====================================================
Do not write code yet. First reply with: (1) a confirmation that you understood the rules in section 0, (2) a list of anything in this brief that is unclear, contradictory or risky, using the QUESTION/OPTIONS format, (3) the pinned version table for Phase 0, and (4) your plan for Phase 0. Then wait for my "go".