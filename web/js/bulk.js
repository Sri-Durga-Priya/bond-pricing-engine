const batchForm = document.getElementById("batch-form");
const joinForm = document.getElementById("join-form");
const csvFileInput = document.getElementById("csv-file");
const csvText = document.getElementById("csv-text");
const masterFileInput = document.getElementById("master-file");
const masterText = document.getElementById("master-text");
const tradeFileInput = document.getElementById("trade-file");
const tradeText = document.getElementById("trade-text");
const runSampleBtn = document.getElementById("run-sample-btn");
const runCustomBtn = document.getElementById("run-custom-btn");
const runJoinBtn = document.getElementById("run-join-btn");
const batchStatus = document.getElementById("batch-status");
const summaryCard = document.getElementById("batch-summary-card");
const resultsCard = document.getElementById("batch-results-card");
const batchMetrics = document.getElementById("batch-metrics");
const batchHashes = document.getElementById("batch-hashes");
const batchJoinNotes = document.getElementById("batch-join-notes");
const batchThead = document.getElementById("batch-thead");
const batchTbody = document.getElementById("batch-tbody");
const downloadLink = document.getElementById("download-csv");
const downloadJoinLink = document.getElementById("download-join-csv");

function bindCsvUpload(inputEl, targetEl) {
  inputEl.addEventListener("change", async () => {
    const file = inputEl.files[0];
    if (!file) return;
    targetEl.value = await file.text();
  });
}

bindCsvUpload(csvFileInput, csvText);
bindCsvUpload(masterFileInput, masterText);
bindCsvUpload(tradeFileInput, tradeText);

runSampleBtn.addEventListener("click", async () => {
  runSampleBtn.disabled = true;
  try {
    const res = await fetchJson("/api/batch/sample");
    renderBatch(res);
  } catch (err) {
    showBanner(batchStatus, "err", err.message);
  } finally {
    runSampleBtn.disabled = false;
  }
});

batchForm.addEventListener("submit", async (e) => {
  e.preventDefault();
  runCustomBtn.disabled = true;
  try {
    const res = await fetchJson("/api/batch", {
      method: "POST",
      body: JSON.stringify({
        csv: csvText.value,
        valuationDate: document.getElementById("batch-val-date").value,
        settlementLag: Number(document.getElementById("batch-lag").value),
      }),
    });
    renderBatch(res);
  } catch (err) {
    showBanner(batchStatus, "err", err.message);
  } finally {
    runCustomBtn.disabled = false;
  }
});

joinForm.addEventListener("submit", async (e) => {
  e.preventDefault();
  runJoinBtn.disabled = true;
  try {
    const res = await fetchJson("/api/batch/join", {
      method: "POST",
      body: JSON.stringify({
        masterCsv: masterText.value,
        tradeCsv: tradeText.value,
        valuationDate: document.getElementById("join-val-date").value,
        overrideValuationDate: document.getElementById("override-trade-date").checked,
        settlementLag: Number(document.getElementById("join-lag").value),
        quoteChoice: document.getElementById("quote-choice").value,
      }),
    });
    renderJoin(res);
  } catch (err) {
    showBanner(batchStatus, "err", err.message);
  } finally {
    runJoinBtn.disabled = false;
  }
});

function renderBatch(res) {
  downloadJoinLink.hidden = true;
  batchJoinNotes.textContent = "";
  if (!res.manifest) {
    const msg =
      (res.profile && res.profile.summaryMessage) ||
      "Uploaded file is not a recognized bond master CSV.";
    showBanner(batchStatus, "warn", msg);
    summaryCard.hidden = true;
    resultsCard.hidden = true;
    downloadLink.hidden = true;
    return;
  }

  const m = res.manifest;
  showBanner(
    batchStatus,
    m.errorCount === 0 ? "ok" : "warn",
    `Batch complete: total=${m.totalRows}, ok=${m.okCount}, errors=${m.errorCount}`
  );
  const cards = [
    ["Total Rows", m.totalRows],
    ["OK", m.okCount],
    ["Errors", m.errorCount],
    ["Date Policy", m.datePolicy || "BATCH_VALUATION_DATE_PLUS_LAG"],
    ["Threads", m.threads],
    ["Rounding", m.roundingPolicy],
  ];
  batchMetrics.innerHTML = cards
    .map(
      ([l, v]) =>
        `<div class="metric-box"><div class="metric-label">${escapeHtml(l)}</div><div class="metric-val">${escapeHtml(v)}</div></div>`
    )
    .join("");
  batchHashes.textContent = `Input SHA-256: ${m.inputSha256} | Output SHA-256: ${m.outputSha256}`;
  summaryCard.hidden = false;

  batchThead.innerHTML = `<tr>
    <th>Row</th><th>ISIN</th><th>Status</th><th>Error</th>
    <th>Clean (per Rs.100 face)</th><th>Dirty (per Rs.100 face)</th>
    <th>Accrued (per Rs.100 face)</th><th>YTM (%)</th>
    <th>ModDur</th><th>DV01 (per Rs.100 face)</th>
  </tr>`;

  batchTbody.innerHTML = (res.rows || [])
    .map(
      (r) =>
        `<tr><td>${r.rowIndex}</td><td>${escapeHtml(r.isin)}</td><td>${escapeHtml(r.status)}</td><td>${escapeHtml(
          r.errorCode ? `${r.errorCode}: ${r.errorDetail}` : ""
        )}</td><td>${escapeHtml(r.cleanPrice)}</td><td>${escapeHtml(r.dirtyPrice)}</td><td>${escapeHtml(
          r.accrued
        )}</td><td>${escapeHtml(fmtPct(r.ytm, 6))}</td><td>${escapeHtml(
          r.modifiedDuration
        )}</td><td>${escapeHtml(r.dv01)}</td></tr>`
    )
    .join("");
  resultsCard.hidden = false;

  if (res.csvOutput) {
    const blob = new Blob([res.csvOutput], { type: "text/csv;charset=utf-8" });
    downloadLink.href = URL.createObjectURL(blob);
    downloadLink.hidden = false;
  }
}

function renderJoin(res) {
  downloadLink.hidden = true;
  if (res.status !== "OK" || !res.manifest) {
    showBanner(batchStatus, "warn", res.errorMessage || "Unable to join files.");
    summaryCard.hidden = true;
    resultsCard.hidden = true;
    downloadJoinLink.hidden = true;
    return;
  }

  const m = res.manifest;
  const pd = res.priceDiffSummary || { within005: 0, between005And05: 0, above05: 0 };
  showBanner(
    batchStatus,
    m.errorCount === 0 ? "ok" : "warn",
    `Joined batch complete: total=${m.totalRows}, ok=${m.okCount}, errors=${m.errorCount} (${m.datePolicy})`
  );

  const cards = [
    ["Total Quote Rows", m.totalRows],
    ["OK", m.okCount],
    ["Errors", m.errorCount],
    ["Date Policy", m.datePolicy],
    ["Override Trade Date", String(m.overrideValuationDate)],
    ["|Diff| <= 0.05", pd.within005],
    ["0.05 < |Diff| <= 0.5", pd.between005And05],
    ["|Diff| > 0.5", pd.above05],
  ];
  batchMetrics.innerHTML = cards
    .map(
      ([l, v]) =>
        `<div class="metric-box"><div class="metric-label">${escapeHtml(l)}</div><div class="metric-val">${escapeHtml(v)}</div></div>`
    )
    .join("");
  batchHashes.textContent = `Input SHA-256: ${m.inputSha256} | Output SHA-256: ${m.outputSha256}`;

  const unquoted = res.unquotedMasterIsins || [];
  const conflicts = res.conflictingMasterIsins || [];
  batchJoinNotes.textContent =
    `Unquoted Bond Master ISINs (${unquoted.length}): ${unquoted.join(", ") || "None"}` +
    ` | Conflicting Bond Master ISINs (${conflicts.length}): ${conflicts.join(", ") || "None"}`;
  summaryCard.hidden = false;

  batchThead.innerHTML = `<tr>
    <th>Row</th><th>ISIN</th><th>Trade Date</th><th>Settle Date</th><th>Status</th><th>Error</th>
    <th>Implied Price (per Rs.100 face)</th><th>Reported Weighted Price (per Rs.100 face)</th><th>Price Diff</th>
    <th>Dirty (per Rs.100 face)</th><th>Accrued (per Rs.100 face)</th><th>YTM (%)</th><th>DV01 (per Rs.100 face)</th>
  </tr>`;

  batchTbody.innerHTML = (res.rows || [])
    .map(
      (r) =>
        `<tr><td>${r.rowIndex}</td><td>${escapeHtml(r.isin)}</td><td>${escapeHtml(
          r.tradeDate
        )}</td><td>${escapeHtml(r.settlementDate)}</td><td>${escapeHtml(r.status)}</td><td>${escapeHtml(
          r.errorCode ? `${r.errorCode}: ${r.errorDetail}` : ""
        )}</td><td>${escapeHtml(r.impliedPriceFromYield)}</td><td>${escapeHtml(
          r.reportedWeightedPrice
        )}</td><td>${escapeHtml(r.priceDiff)}</td><td>${escapeHtml(
          r.dirtyPrice
        )}</td><td>${escapeHtml(r.accrued)}</td><td>${escapeHtml(fmtPct(r.ytm, 6))}</td><td>${escapeHtml(
          r.dv01
        )}</td></tr>`
    )
    .join("");
  resultsCard.hidden = false;

  if (res.csvOutput) {
    const blob = new Blob([res.csvOutput], { type: "text/csv;charset=utf-8" });
    downloadJoinLink.href = URL.createObjectURL(blob);
    downloadJoinLink.hidden = false;
  }
}

runSampleBtn.click();
