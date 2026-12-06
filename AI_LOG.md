# AI Assistance Audit Log

|#|Area|What the AI got wrong|How it was found|Fix|Test that now guards it|
|---|---|---|---|---|---|
|1|Risk Math|Finite-difference step `h=1e-6` gave `1.66e-4` error|`RiskCalculatorTest` failure|Changed to `h=1e-4`, tol `1e-6`|`RiskCalculatorTest`|
|2|Schedule Cache|`ScheduleCache(65536)` threw OOM at `-Xmx256m`|`-Xmx256m` benchmark crash|Capped cache at `4,096`|`ScheduleCacheTest`, `-Xmx256m` CLI|
|3|JSON Import|`extractJsonDataset` dropped array prefix; missed `valuationdate`|`WebServerE2eTest` failures|Kept prefix; added camel aliases|`WebServerE2eTest`|
|4|CSV Parsing|CamelCase keys missed aliases; unclosed quote crashed|`FlexibleImportFixturesTest`|Camel split; caught `UncheckedIOException`|`FlexibleImportFixturesTest`|
|5|Web Upload|`1 MB` cap rejected CSVs; invalid rows lost ISIN|`413` upload & blank ISIN|Set `50 MiB`; added `withIsin(...)`|`WebServerE2eTest`|
|6|Import Preview|`Next Interest Payment Date` caused `400` and `0/0/0/0` counts|UI/CLI reproduction|Opaque-only block; row invariant|`WebServerE2eTest`|
|7|Bulk Hardening|Dup headers hid behind Commons CSV; `dd-MMM-yy` & `isinOffsets[256]` failed|`BulkCsvHardeningFixturesTest`, 1M join|`ALLOW_ALL`; `int[257]`, `byte[]`, `parseDate`|`BulkCsvHardeningFixturesTest`|

1. **Risk Math:** Dividing `double` rounding noise by $h^2 = 10^{-12}$ caused cancellation; switching to $h = 10^{-4}$ restored accuracy.
2. **Schedule Cache:** Concurrent 12-thread caching retained ~3M objects until capped at `4,096` entries for `-Xmx256m`.
3. **JSON Import:** Flattening JSON omitted parent array keys and spaceless aliases, breaking `instruments.quote.rate` overrides and `valuationDate`.
4. **CSV Parsing:** Word-boundary camelCase splitting matched `parValue`, and catching `UncheckedIOException` prevented parser crashes on malformed quotes.
5. **Web Upload & ISINs:** Raising Javalin's request limit to `50 MiB` unblocked larger files, and `CanonicalBond.withIsin` preserved ISINs on rejected rows.
6. **Import Preview:** Scoping Layer 3 date blocking to opaque headers stopped `HTTP 400` short-circuits on descriptive unrecognized dates.
7. **Bulk Hardening:** `DuplicateHeaderMode.ALLOW_ALL` enabled one clear header error; `isinOffsets = new int[257]`, geometric `byte[]`, and `dd-MMM-yy` parsing fixed 1M `-Xmx256m` joins.
