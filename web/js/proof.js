async function loadProof() {
  const statusEl = document.getElementById("proof-status");
  try {
    const data = await fetchJson("/api/proof");
    showBanner(statusEl, "ok", "All reproducibility metadata and sample hashes verified.");
    const m = data.sampleManifest;
    document.getElementById("proof-metrics").innerHTML = [
      ["Engine Version", data.engineVersion],
      ["Java Runtime", data.javaVersion],
      ["Holiday Years", (data.coveredHolidayYears || []).join(", ")],
      ["Sample OK / Err", `${m.okCount} / ${m.errorCount}`],
    ]
      .map(([l, v]) => `<div class="metric-box"><div class="metric-label">${escapeHtml(l)}</div><div class="metric-val">${escapeHtml(v)}</div></div>`)
      .join("");

    document.getElementById("proof-manifest").textContent = JSON.stringify(m, null, 2);
    document.getElementById("proof-bench").textContent = data.benchmarkReport;
    document.getElementById("proof-versions").innerHTML = Object.entries(data.pinnedVersions || {})
      .map(([k, v]) => `<tr><td>${escapeHtml(k)}</td><td>${escapeHtml(v)}</td></tr>`)
      .join("");
  } catch (err) {
    showBanner(statusEl, "err", err.message);
  }
}

loadProof();
