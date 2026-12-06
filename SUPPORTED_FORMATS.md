# Supported Input Formats & Normalization Rules

The input-normalization layer sits in front of the High-Precision Bond Pricing Engine (`FlexibleImportService` / `InputFormatDetector` / `AliasMappingResolver` / `ImportValidator`). It does **not** support arbitrary unknown schemas and will never guess missing contract terms or invent undocumented exchange layouts.

---

## 1. Supported Structural Formats (`DetectedFormat`)

| Format | Description | Required / Recognized Structure |
|---|---|---|
| `JSON_OBJECT` | Flat JSON object | Single instrument object with scalar key-value pairs. |
| `JSON_ARRAY` | Flat JSON array of objects | Array of flat instrument objects (`[{...}, {...}]`). |
| `NESTED_JSON` | Nested JSON object or array | Hierarchical keys flattened with dot notation (e.g. `terms.issueDate`, `quote.rate`), or an envelope object containing top-level metadata (e.g. `valuationDate`) plus an object array child (`instruments[i].security.isin`, etc.). |
| `TRADE_SHEET_CSV` | Verified NSE `cbm_trd` trade-report CSV | Trade report containing `Trade Date`, `ISIN`, `Last Trade Price (in Rs.)`, `Last Trade Value (Rs. in lacs)`, `Total Trade Value (Rs. in lacs)`, `Last Trade Yield (YTM) (Annualized) (%)`, `Weighted Average Price  (Rs.)`, and `Weighted Average Yield (YTM) (%)` (plus standard NSE trade-report header variants). **Contains market observations only — requires a Bond Master CSV/JSON to price.** |
| `GENERIC_CSV` | CSV with recognized header aliases | Flat CSV whose normalized headers match canonical contract terms (`BOND_MASTER`) or quote columns (`MARKET_QUOTES`) defined in `column_aliases.json`. |
| `UNKNOWN` | Unrecognized, empty, HTML/XML, or malformed payloads | Produces a clear `UNSUPPORTED_FORMAT` / `MISSING_FIELD` validation error or mapping preview listing discovered fields without inventing mappings. |

> **Important Limitation — NSE Bond Master CSV:** Undocumented layouts (such as an unverified NSE bond master CSV schema) are **not** guessed or hardcoded. Only CSV files matching the verified canonical/vendor aliases in `column_aliases.json` or explicitly confirmed via `confirmMappings` / `--column-map` are imported.

---

## 2. Four-Layer Deterministic Mapping Engine & Ambiguity Rules

Headers and nested JSON paths are resolved deterministically without LLMs in four ordered layers (`ColumnMapper`, `AliasMappingResolver`, `SavedMappingStore`):

1. **Layer 1 — Exact Alias Match:** Normalizes headers (HTML entities decoded, camelCase boundaries split, lowercase, punctuation collapsed, trailing unit tokens stripped) against `src/com/yubi/bondengine/adapters/out/csv/column_aliases.json` (`EXACT_ALIAS`, confidence `1.0` `HIGH`).
2. **Layer 2 — Fuzzy Header Token Overlap:** Computes token-overlap F1 scores against known aliases (`FUZZY_HEADER`). Unique high-confidence (`>= 0.75`) matches are accepted; competing targets (`>= 0.45`) raise `AMBIGUOUS_MAPPING`; low-confidence candidates remain unmapped (`LOW`).
3. **Layer 3 — Sample-Value Content Inference (`CONTENT_INFERENCE`):** Inspects up to 100 sample rows per unmapped column and emits verifiable evidence (e.g. `column 1: 100% (3/3) of values pass ISIN checksum`):
   - **Auto-mapped when high confidence & unique:** ISO 6166 ISINs passing Luhn checksum, and loaded `calendarId` tokens (`IN_MUMBAI`).
   - **Suggested with evidence (never auto-inferred):** date shapes (`issue_date` vs `maturity_date` vs `valuation_date` vs `settlement_date`), `{1, 2, 4, 12}` integers (`frequency`), day-count strings (`day_count`), and percent-like numbers (`coupon_rate` vs `quote_value`).
   - **Unit ambiguity check:** Rate/yield columns without `%`, `pct`, `percent`, or `decimal` in their header whose values fall in `(1, 100]` (or mix `(0, 1]` and `(1, 100]`) trigger `AMBIGUOUS_MAPPING` (`unitAmbiguous = true`) until confirmed as `DECIMAL` or `PERCENT`.
4. **Layer 4 — Saved Mappings (`SAVED_MAPPING`):** Confirmed column and unit overrides (`confirmMappings` / `confirmUnits` / `--column-map`) are stored keyed by a SHA-256 fingerprint of sorted normalized headers (`data/saved_mappings.json` for CLI/server), automatically reused on subsequent uploads with matching headers, and recorded in `RunManifest.confirmedMappings`.

### Strict Override & Non-Priceable Rules
- Passing an override for a non-existent source field or unknown canonical target fails with `INVALID_OVERRIDE`.
- Files containing no contract terms (e.g. trade reports without a Bond Master, or files lacking required master columns) are marked **`priceable: false`** (`"Not priceable"`) with exact `missingTermFields`.
- Missing or malformed `column_aliases.json` fails startup immediately with zero silent defaults.

### Web UI Pages
- Separate dedicated pages in the top navigation bar: **Single Pricer** (`/index.html`), **Bulk Batch** (`/bulk.html`, featuring multi-file/paste drop zone, valuation date & explicit `settlementLag` settings, detected format & `Not Priceable` callout, editable 4-layer mapping table with confidence badges and unit selectors only on rate/yield/price columns, grouped ineligible reasons, and priced output `per Rs.100 face` / `%` YTM + SHA-256 hashes), **Curves & Spreads** (`/curves.html`), **Order Book Elasticity** (`/orderbook.html`), and **Proof & Benchmarks** (`/proof.html`).

---

## 3. Canonical Separation & Validation Rules (`ImportValidator`)

Contract terms (`BondMaster`) and market observations (`MarketObservation`) are kept strictly separate.

### Required Contract Terms (`BondMaster`) — Never Fabricated or Defaulted
- `isin` — normalized (`trim().toUpperCase(Locale.ROOT)`), validated for ISO 6166 shape `[A-Z]{2}[A-Z0-9]{9}[0-9]` (`INVALID_ISIN_FORMAT`) and Luhn check digit (`INVALID_ISIN_CHECKSUM`).
- `issue_date` (`issueDate`) — **never defaulted**. `listing_date` (`listingDate`) is tracked separately and explicitly rejected as a substitute for `issueDate`.
- `maturity_date` (`maturityDate`) — must be strictly after `issueDate` and `settlementDate`.
- `face_value` (`faceValue`) — finite positive number (`> 0`).
- `coupon_type` (`couponType`) — `FIXED` or `ZERO` (etc., matching `CouponType`).
- `coupon_rate` (`couponRate`) — finite number (`>= 0`, decimal e.g. `0.0825`).
- `frequency` — supported coupon payments per year (`1`, `2`, `4`, `12`); **never defaulted**.
- `day_count` (`dayCount`) — supported `DayCountRegistry` convention (`ACT/365`, `ACT/ACT`, `30/360`, etc.); **never defaulted**.
- `calendar_id` (`calendarId`) — must match loaded holiday calendar (e.g. `IN_MUMBAI`).
- Optional convention fields if omitted from contract terms use core domain conventions: `roll_convention` (`MODIFIED_FOLLOWING`), `stub_type` (`NONE`), `currency` (`INR`), `discount_curve_id`, `spread_curve_id`.

### Market Observation Fields (`MarketObservation`)
- `quote_type` (`quoteType`) & `quote_value` (`quoteValue`), or trade-report fields mapped via `QuoteChoice`:
  - `WEIGHTED_AVERAGE_YIELD` (`Weighted Average Yield (YTM) (%)`, `%` converted to decimal — recommended)
  - `LAST_TRADE_YIELD` (`Last Trade Yield (YTM) (Annualized) (%)`, `%` converted to decimal)
  - `WEIGHTED_AVERAGE_PRICE` (`Weighted Average Price (Rs.)`, treated as `CLEAN_PRICE` per ₹100 face)
- `valuation_date` (`valuationDate` / `Trade Date`) — explicit UI/CLI override optional; recorded in `RunManifest.datePolicy` (`TRADE_DATE_PLUS_LAG`, `UI_OVERRIDE_PLUS_LAG`, or `BATCH_VALUATION_DATE_PLUS_LAG`).
- Blank or `"-"` numeric cells fail row validation with `MISSING_FIELD`; non-numeric text fails with `BAD_NUMBER`.

### Supported Date Formats
- ISO-8601: `yyyy-MM-dd` (e.g. `2026-12-04`)
- Exchange 4-digit year: `d-MMM-uuuu` (e.g. `04-Dec-2026`, `15-Jan-2024`)
- NSE 2-digit year (`cbm_trd`): `d-MMM-yy` (e.g. `04-Dec-26`, strict 2000–2099 window)
- Invalid calendar dates (e.g. `2024-02-30`, `not-a-date`) fail per-row with `BAD_DATE`.

### Explicit Settlement Lag & Row Isolation
- **`settlementLag`** is an explicit user/CLI parameter shown in the preview (`explicitSettlementLag`) and is **never** inferred from input rows.
- **Duplicate ISINs:** Identical duplicate master rows are accepted; conflicting contract terms for the same ISIN fail with `DUPLICATE_BOND_MASTER`.
- **Two-Source ISIN Join:** Unmatched quote ISINs produce `NO_BOND_MASTER`; unquoted master ISINs are reported separately (`unquotedMasterIsins`).
- **Batch Resilience:** One bad or incomplete row is placed in `ineligible` with its `missingFields` and typed `ValidationError` list; eligible rows still price cleanly.

---

## 4. HTTP Error Envelope & Pricing Output Conventions

- Every HTTP API endpoint (`400`, `404`, `405`, `413`, `500`) returns JSON with `Content-Type: application/json` using one envelope:
  ```json
  {
    "status": "ERR",
    "errors": [
      { "row": null, "field": "body", "code": "MALFORMED_JSON", "message": "..." }
    ]
  }
  ```
- **Units & Consistency:** Yields in JSON/UI/CLI are formatted consistently (clean/dirty prices, accrued interest, and DV01 per ₹100 face value; `dirtyPrice == cleanPrice + accrued`), and joined runs report `implied_price_from_yield`, `reported_weighted_price`, and `price_diff` alongside the price-diff summary buckets (`<= 0.05`, `0.05–0.5`, `> 0.5`).
