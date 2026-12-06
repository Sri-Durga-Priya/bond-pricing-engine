const CANONICAL_TARGETS = [
  "",
  "IGNORE",
  "isin",
  "issue_date",
  "maturity_date",
  "face_value",
  "coupon_type",
  "coupon_rate",
  "frequency",
  "day_count",
  "roll_convention",
  "calendar_id",
  "stub_type",
  "currency",
  "discount_curve_id",
  "spread_curve_id",
  "quote_type",
  "quote_value",
  "clean_price",
  "dirty_price",
  "valuation_date",
  "settlement_date",
  "listing_date",
  "last_trade_yield",
  "last_trade_price",
];

const RATE_YIELD_PRICE_TARGETS = new Set([
  "coupon_rate",
  "quote_value",
  "clean_price",
  "dirty_price",
  "last_trade_yield",
  "last_trade_price",
]);

const importForm = document.getElementById("import-form");
const dropzone = document.getElementById("import-dropzone");
const importFilesInput = document.getElementById("import-files");
const swapFilesBtn = document.getElementById("swap-files-btn");
const loadSampleBtn = document.getElementById("load-sample-btn");
const importPrimaryText = document.getElementById("import-primary-text");
const importObsText = document.getElementById("import-obs-text");
const previewImportBtn = document.getElementById("preview-import-btn");
const runImportBtn = document.getElementById("run-import-btn");
const applyMappingsBtn = document.getElementById("apply-mappings-btn");

const batchStatus = document.getElementById("batch-status");
const importPreviewCard = document.getElementById("import-preview-card");
const importPreviewMeta = document.getElementById("import-preview-meta");
const importMissingTermsBanner = document.getElementById("import-missing-terms-banner");
const importMappingTbody = document.getElementById("import-mapping-tbody");
const importEligibilityMetrics = document.getElementById("import-eligibility-metrics");
const importGroupedReasons = document.getElementById("import-grouped-reasons");
const importIneligibleTbody = document.getElementById("import-ineligible-tbody");

const summaryCard = document.getElementById("batch-summary-card");
const resultsCard = document.getElementById("batch-results-card");
const batchMetrics = document.getElementById("batch-metrics");
const batchHashes = document.getElementById("batch-hashes");
const batchJoinNotes = document.getElementById("batch-join-notes");
const batchThead = document.getElementById("batch-thead");
const batchTbody = document.getElementById("batch-tbody");
const downloadLink = document.getElementById("download-csv");

let lastMappingDetails = [];

function looksLikeTradeFile(fileName, content) {
  const name = (fileName || "").toLowerCase();
  const firstLine = (content || "").split(/\r?\n/, 1)[0].toLowerCase();
  return (
    name.includes("cbm_trd") ||
    name.includes("trade") ||
    firstLine.includes("weighted average yield") ||
    firstLine.includes("last trade yield")
  );
}

async function handleSelectedFiles(fileList) {
  const files = Array.from(fileList || []);
  if (files.length === 0) return;

  if (files.length === 1) {
    importPrimaryText.value = await files[0].text();
    importObsText.value = "";
  } else {
    const texts = await Promise.all(files.slice(0, 2).map(async (f) => ({ name: f.name, text: await f.text() })));
    const firstIsTrade = looksLikeTradeFile(texts[0].name, texts[0].text);
    const secondIsTrade = looksLikeTradeFile(texts[1].name, texts[1].text);
    if (firstIsTrade && !secondIsTrade) {
      importPrimaryText.value = texts[1].text;
      importObsText.value = texts[0].text;
    } else {
      importPrimaryText.value = texts[0].text;
      importObsText.value = texts[1].text;
    }
  }
  await runFlexibleImport(true, false);
}

importFilesInput.addEventListener("change", () => handleSelectedFiles(importFilesInput.files));

dropzone.addEventListener("dragover", (e) => {
  e.preventDefault();
  dropzone.classList.add("is-dragover");
});

dropzone.addEventListener("dragleave", () => {
  dropzone.classList.remove("is-dragover");
});

dropzone.addEventListener("drop", async (e) => {
  e.preventDefault();
  dropzone.classList.remove("is-dragover");
  if (e.dataTransfer && e.dataTransfer.files && e.dataTransfer.files.length > 0) {
    await handleSelectedFiles(e.dataTransfer.files);
  }
});

swapFilesBtn.addEventListener("click", () => {
  const prevPrimary = importPrimaryText.value;
  importPrimaryText.value = importObsText.value;
  importObsText.value = prevPrimary;
});

loadSampleBtn.addEventListener("click", async () => {
  importPrimaryText.value = [
    "isin,issue_date,maturity_date,face_value,coupon_type,coupon_rate,frequency,day_count,roll_convention,calendar_id,stub_type,currency",
    "INE583D07695,2024-01-15,2029-01-15,1000,FIXED,0.0825,2,ACT/365,MODIFIED_FOLLOWING,IN_MUMBAI,NONE,INR",
    "INE115A07OF5,2024-02-01,2029-02-01,1000,FIXED,0.0850,2,ACT/365,MODIFIED_FOLLOWING,IN_MUMBAI,NONE,INR",
    "INE033L07IY0,2024-03-01,2030-03-01,1000,FIXED,0.0800,2,ACT/365,MODIFIED_FOLLOWING,IN_MUMBAI,NONE,INR",
  ].join("\n");
  importObsText.value = [
    "Trade Date,ISIN,Last Trade Price (in Rs.),Last Trade Value (Rs. in lacs),Total Trade Value (Rs. in lacs),Last Trade Yield (YTM) (Annualized) (%),Weighted Average Price  (Rs.),Weighted Average Yield (YTM) (%)",
    "04-Dec-26,INE583D07695 ,99.0687,4,151.2,11.25,99.3908,10.8834",
    "04-Dec-26,INE115A07OF5 ,98.756,280,3720,8.5,98.756,8.5",
    "04-Dec-26,INE033L07IY0 ,99.1065,2500,15000,8.62,99.1065,8.62",
  ].join("\n");
  await runFlexibleImport(true, false);
});

function splitHeaderSet(rawText) {
  const clean = (rawText || "").replace(/^\uFEFF/, "").trim();
  const firstLine = clean.split(/\r?\n/, 1)[0];
  if (!firstLine || firstLine.startsWith("{") || firstLine.startsWith("[")) {
    return new Set();
  }
  let delim = ",";
  if (!firstLine.includes(",") && firstLine.includes("\t")) {
    delim = "\t";
  } else if (!firstLine.includes(",") && firstLine.includes(";")) {
    delim = ";";
  }
  return new Set(firstLine.split(delim).map((h) => h.trim().replace(/^"|"$/g, "")));
}

function collectEditedOverrides() {
  const confirmMappings = {};
  const observationConfirmMappings = {};
  const confirmUnits = {};
  const observationConfirmUnits = {};
  const obsHeaders = splitHeaderSet(importObsText.value);
  const primaryHeaders = splitHeaderSet(importPrimaryText.value);
  const hasObs = importObsText.value.trim().length > 0;

  const targetSelects = importMappingTbody.querySelectorAll("select[data-map-source]");
  for (const sel of targetSelects) {
    const src = sel.dataset.mapSource;
    const origTarget = sel.dataset.origTarget || "";
    const newTarget = sel.value || "";
    const unitSel = importMappingTbody.querySelector(`select[data-unit-source="${CSS.escape(src)}"]`);
    const origUnit = unitSel ? unitSel.dataset.origUnit : "DECIMAL";
    const newUnit = unitSel ? unitSel.value : "DECIMAL";
    const wasAmbigUnit = unitSel && unitSel.dataset.unitAmbiguous === "true";

    const isObsField = hasObs && obsHeaders.has(src) && !primaryHeaders.has(src);
    const targetChanged = newTarget !== origTarget && newTarget !== "";
    const unitNeedsConfirm = (newUnit !== origUnit || wasAmbigUnit) && newTarget !== "" && newTarget !== "IGNORE";

    if (targetChanged || (wasAmbigUnit && newTarget !== "")) {
      if (isObsField) {
        observationConfirmMappings[src] = newTarget;
      } else {
        confirmMappings[src] = newTarget;
      }
    }
    if (unitNeedsConfirm) {
      if (isObsField) {
        observationConfirmUnits[src] = newUnit;
      } else {
        confirmUnits[src] = newUnit;
      }
    }
  }
  return { confirmMappings, observationConfirmMappings, confirmUnits, observationConfirmUnits };
}

function shouldShowUnitDropdown(target, detail) {
  if (RATE_YIELD_PRICE_TARGETS.has(target)) {
    return true;
  }
  if (!detail) {
    return false;
  }
  if (detail.unitAmbiguous) {
    return true;
  }
  return !target && Array.isArray(detail.candidates) && detail.candidates.some((c) => RATE_YIELD_PRICE_TARGETS.has(c));
}

function renderUnitControl(detail, target) {
  if (!shouldShowUnitDropdown(target, detail)) {
    return `<span class="muted-cell" title="Unit applies only to rate, yield, or price columns">—</span>`;
  }
  const unitCls = detail.unitAmbiguous ? "unit-highlight" : "";
  const unitVal = detail.unit || "DECIMAL";
  return `<select data-unit-source="${escapeHtml(detail.sourceField)}" data-orig-unit="${escapeHtml(
    unitVal
  )}" data-unit-ambiguous="${detail.unitAmbiguous ? "true" : "false"}" class="${unitCls}" aria-label="Unit for ${escapeHtml(
    detail.sourceField
  )}">
    <option value="DECIMAL"${unitVal === "DECIMAL" ? " selected" : ""}>DECIMAL</option>
    <option value="PERCENT"${unitVal === "PERCENT" ? " selected" : ""}>PERCENT</option>
  </select>`;
}

function clearImportDisplayOnFatalError() {
  lastMappingDetails = [];
  importPreviewCard.hidden = true;
  importMappingTbody.innerHTML = "";
  importEligibilityMetrics.innerHTML = "";
  importGroupedReasons.innerHTML = "";
  importIneligibleTbody.innerHTML = "";
  summaryCard.hidden = true;
  resultsCard.hidden = true;
  downloadLink.hidden = true;
}

async function runFlexibleImport(previewOnly, includeEdits) {
  previewImportBtn.disabled = true;
  runImportBtn.disabled = true;
  applyMappingsBtn.disabled = true;
  try {
    const edits = includeEdits
      ? collectEditedOverrides()
      : { confirmMappings: {}, observationConfirmMappings: {}, confirmUnits: {}, observationConfirmUnits: {} };
    const endpoint = previewOnly ? "/api/import/preview" : "/api/import";
    const res = await fetchJson(endpoint, {
      method: "POST",
      body: JSON.stringify({
        content: importPrimaryText.value,
        observationsContent: importObsText.value.trim() ? importObsText.value : null,
        valuationDate: document.getElementById("import-val-date").value || null,
        overrideValuationDate: document.getElementById("import-override-date").checked,
        settlementLag: Number(document.getElementById("import-lag").value),
        quoteChoice: document.getElementById("import-quote-choice").value,
        confirmMappings: edits.confirmMappings,
        observationConfirmMappings: edits.observationConfirmMappings,
        confirmUnits: edits.confirmUnits,
        observationConfirmUnits: edits.observationConfirmUnits,
      }),
    });
    renderFlexibleImport(res, previewOnly, false);
  } catch (err) {
    if (err.payload && err.payload.detectedFormat) {
      renderFlexibleImport(err.payload, true, true);
      showBanner(batchStatus, "err", err.message);
    } else {
      clearImportDisplayOnFatalError();
      showBanner(batchStatus, "err", err.message || "Unexpected request error.");
    }
  } finally {
    previewImportBtn.disabled = false;
    runImportBtn.disabled = false;
    applyMappingsBtn.disabled = false;
  }
}

function badgeClass(badge) {
  const b = (badge || "LOW").toLowerCase();
  if (b === "high" || b === "confirmed") return "badge badge-high";
  if (b === "saved") return "badge badge-saved";
  if (b === "medium" || b === "ambiguous") return "badge badge-medium";
  return "badge badge-low";
}

function renderFlexibleImport(res, previewOnly, isErrorPayload) {
  const rowsRead = Number.isInteger(res.dataRowsRead)
    ? res.dataRowsRead
    : (res.eligibleCount ?? 0) + (res.ineligibleCount ?? 0);

  if (!isErrorPayload) {
    const kind = !res.priceable || (res.ineligibleCount || 0) > 0 ? "warn" : "ok";
    showBanner(batchStatus, kind, res.summaryMessage || "Import completed.");
  }

  const fpShort = res.headerFingerprint ? res.headerFingerprint.slice(0, 12) : "—";
  const savedTag = res.usedSavedMappings ? " | Saved Mappings Reused (Layer 4)" : "";
  const priceableTag = res.priceable ? "PRICEABLE" : "NOT PRICEABLE";
  importPreviewMeta.textContent =
    `Format: ${res.detectedFormat} | Status: ${priceableTag} | Rows Read: ${rowsRead} | Explicit Lag: T+${res.explicitSettlementLag} | Header Fingerprint: ${fpShort}${savedTag}`;

  const missing = res.missingTermFields || [];
  if (rowsRead === 0) {
    importMissingTermsBanner.textContent =
      res.summaryMessage || "0 rows read: input contains headers only or zero data rows.";
    importMissingTermsBanner.hidden = false;
  } else if (!res.priceable && missing.length > 0) {
    importMissingTermsBanner.textContent = `Not priceable — missing required bond contract terms: ${missing.join(", ")}`;
    importMissingTermsBanner.hidden = false;
  } else {
    importMissingTermsBanner.hidden = true;
  }

  lastMappingDetails = res.mappingDetails || [];
  importMappingTbody.innerHTML = lastMappingDetails
    .map((d) => {
      const currentTarget = d.canonicalTarget || "";
      const optionsHtml = CANONICAL_TARGETS.map((t) => {
        const label = t === "" ? "-- unmapped --" : t;
        const suggestedMark = (d.candidates || []).includes(t) && t !== currentTarget ? " (suggested)" : "";
        const selected = t === currentTarget ? " selected" : "";
        return `<option value="${escapeHtml(t)}"${selected}>${escapeHtml(label + suggestedMark)}</option>`;
      }).join("");

      return `<tr>
        <td>${d.columnIndex}</td>
        <td class="mono">${escapeHtml(d.sourceField)}</td>
        <td>${escapeHtml(d.layer)}</td>
        <td><span class="${badgeClass(d.confidenceBadge)}">${escapeHtml(d.confidenceBadge)} (${Number(
        d.confidenceScore || 0
      ).toFixed(2)})</span></td>
        <td class="evidence-cell">${escapeHtml(d.evidence || "")}</td>
        <td><select data-map-source="${escapeHtml(d.sourceField)}" data-orig-target="${escapeHtml(
        currentTarget
      )}" aria-label="Canonical target for ${escapeHtml(d.sourceField)}">${optionsHtml}</select></td>
        <td data-unit-cell="${escapeHtml(d.sourceField)}">${renderUnitControl(d, currentTarget)}</td>
      </tr>`;
    })
    .join("");

  const evaluatedCount = (res.eligibleCount || 0) + (res.ineligibleCount || 0);
  const notEvaluated = isErrorPayload && evaluatedCount === 0;
  importEligibilityMetrics.innerHTML = [
    ["Rows Read", rowsRead],
    ["Eligible", notEvaluated ? "—" : res.eligibleCount],
    ["Ineligible", notEvaluated ? "—" : res.ineligibleCount],
    ["Unquoted Masters", notEvaluated ? "—" : (res.unquotedMasterIsins || []).length],
    ["Unmatched Observations", notEvaluated ? "—" : (res.unmatchedObservationIsins || []).length],
  ]
    .map(
      ([label, val]) =>
        `<div class="metric-box"><div class="metric-label">${escapeHtml(label)}</div><div class="metric-val">${escapeHtml(
          val
        )}</div></div>`
    )
    .join("");

  const grouped = res.groupedIneligibleReasons || {};
  const groupedEntries = Object.entries(grouped);
  importGroupedReasons.innerHTML = groupedEntries
    .map(([reason, count]) => `<span class="reason-pill">${escapeHtml(reason)}: ${escapeHtml(count)}</span>`)
    .join("");

  importIneligibleTbody.innerHTML = (res.ineligible || [])
    .map(
      (bad) =>
        `<tr><td>${escapeHtml(bad.row)}</td><td class="mono">${escapeHtml(bad.isin)}</td><td>${escapeHtml(
          (bad.missingFields || []).join(", ")
        )}</td><td class="evidence-cell">${escapeHtml(
          (bad.errors || []).map((e) => `${e.code} (${e.field}): ${e.message}`).join("; ")
        )}</td></tr>`
    )
    .join("");
  importPreviewCard.hidden = false;

  if (previewOnly || isErrorPayload || !res.manifest) {
    summaryCard.hidden = true;
    resultsCard.hidden = true;
    downloadLink.hidden = true;
    return;
  }

  const m = res.manifest;
  const pd = res.priceDiffSummary || { within005: 0, between005And05: 0, above05: 0 };
  batchMetrics.innerHTML = [
    ["Eligible Priced OK", m.okCount],
    ["Errors / Ineligible", m.errorCount],
    ["Date Policy", m.datePolicy],
    ["Override Trade Date", String(m.overrideValuationDate)],
    ["Explicit Lag", `T+${res.explicitSettlementLag}`],
    ["|Diff| <= 0.05", pd.within005],
    ["0.05 < |Diff| <= 0.5", pd.between005And05],
    ["|Diff| > 0.5", pd.above05],
  ]
    .map(
      ([l, v]) =>
        `<div class="metric-box"><div class="metric-label">${escapeHtml(l)}</div><div class="metric-val">${escapeHtml(v)}</div></div>`
    )
    .join("");
  batchHashes.textContent = `Input SHA-256: ${m.inputSha256} | Output SHA-256: ${m.outputSha256}`;
  batchJoinNotes.textContent = `Confirmed Mappings in Manifest: ${JSON.stringify(
    m.confirmedMappings || {}
  )} | Unquoted Masters: ${(res.unquotedMasterIsins || []).join(", ") || "None"}`;
  summaryCard.hidden = false;

  if (res.csvOutput) {
    const blob = new Blob([res.csvOutput], { type: "text/csv;charset=utf-8" });
    downloadLink.href = URL.createObjectURL(blob);
    downloadLink.hidden = false;
  }

  batchThead.innerHTML = `<tr>
    <th>Row</th><th>ISIN</th><th>Val Date</th><th>Settle Date</th><th>Status</th>
    <th>Clean (per Rs.100 face)</th><th>Dirty (per Rs.100 face)</th><th>Accrued (per Rs.100 face)</th>
    <th>YTM (%)</th><th>ModDur</th><th>DV01 (per Rs.100 face)</th><th>Implied Price (per Rs.100 face)</th>
    <th>Reported Price (per Rs.100 face)</th><th>Price Diff</th>
  </tr>`;
  batchTbody.innerHTML = (res.pricedRows || [])
    .map(
      (r) =>
        `<tr><td>${r.row}</td><td class="mono">${escapeHtml(r.isin)}</td><td>${escapeHtml(
          r.valuationDate
        )}</td><td>${escapeHtml(r.settlementDate)}</td><td>${escapeHtml(r.status)}</td><td>${escapeHtml(
          r.cleanPrice
        )}</td><td>${escapeHtml(r.dirtyPrice)}</td><td>${escapeHtml(r.accrued)}</td><td>${escapeHtml(
          fmtPct(r.ytm, 6)
        )}</td><td>${escapeHtml(r.modifiedDuration)}</td><td>${escapeHtml(r.dv01)}</td><td>${escapeHtml(
          r.impliedPriceFromYield
        )}</td><td>${escapeHtml(r.reportedWeightedPrice)}</td><td>${escapeHtml(r.priceDiff)}</td></tr>`
    )
    .join("");
  resultsCard.hidden = false;
}

importMappingTbody.addEventListener("change", (e) => {
  const targetSel = e.target.closest("select[data-map-source]");
  if (!targetSel) return;
  const src = targetSel.dataset.mapSource;
  const detail = lastMappingDetails.find((d) => d.sourceField === src);
  const cell = importMappingTbody.querySelector(`td[data-unit-cell="${CSS.escape(src)}"]`);
  if (cell && detail) {
    cell.innerHTML = renderUnitControl(detail, targetSel.value);
  }
});

previewImportBtn.addEventListener("click", () => runFlexibleImport(true, false));
applyMappingsBtn.addEventListener("click", () => runFlexibleImport(true, true));
importForm.addEventListener("submit", (e) => {
  e.preventDefault();
  runFlexibleImport(false, lastMappingDetails.length > 0);
});
