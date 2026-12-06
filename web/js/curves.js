let curveData = null;
let curveChart = null;

const ycSelect = document.getElementById("yc-select");
const scSelect = document.getElementById("sc-select");
const statusEl = document.getElementById("curve-price-status");
const metricsEl = document.getElementById("curve-price-metrics");

async function initCurves() {
  curveData = await fetchJson("/api/curves");
  ycSelect.innerHTML = curveData.yieldCurves
    .map((c) => `<option value="${escapeHtml(c.id)}">${escapeHtml(c.id)} (${escapeHtml(c.compounding)})</option>`)
    .join("");
  scSelect.innerHTML =
    `<option value="">None (Risk-Free G-Sec)</option>` +
    curveData.spreadCurves.map((c) => `<option value="${escapeHtml(c.id)}">${escapeHtml(c.id)}</option>`).join("");

  ycSelect.addEventListener("change", () => updateView().catch((err) => showBanner(statusEl, "err", err.message)));
  scSelect.addEventListener("change", () => updateView().catch((err) => showBanner(statusEl, "err", err.message)));
  await updateView();
}

async function updateView() {
  const yc = curveData.yieldCurves.find((c) => c.id === ycSelect.value);
  const sc = curveData.spreadCurves.find((c) => c.id === scSelect.value);
  if (!yc) return;

  const allIn = yc.gridValues.map((v, i) => (v + (sc ? sc.gridValues[i] : 0)) * 100);
  const basePct = yc.gridValues.map((v) => v * 100);
  const spreadPct = sc ? sc.gridValues.map((v) => v * 100) : yc.gridValues.map(() => 0);

  const ctx = document.getElementById("curve-chart");
  if (curveChart) curveChart.destroy();
  curveChart = new Chart(ctx, {
    type: "line",
    data: {
      labels: yc.gridTenors.map((t) => `${t}Y`),
      datasets: [
        { label: `${yc.id} Zero (%)`, data: basePct, borderColor: "#0b57d0", tension: 0.1 },
        { label: sc ? `${sc.id} Spread (%)` : "Spread (0%)", data: spreadPct, borderColor: "#d97706", tension: 0.1 },
        { label: "All-in Discount Rate (%)", data: allIn, borderColor: "#15803d", tension: 0.1 },
      ],
    },
    options: { responsive: true, maintainAspectRatio: false },
  });

  const priced = await fetchJson("/api/price", {
    method: "POST",
    body: JSON.stringify({
      isin: "INE001A01036",
      issueDate: "2024-01-15",
      maturityDate: "2029-01-15",
      faceValue: "1000",
      couponType: "FIXED",
      couponRate: "0.0825",
      frequency: "2",
      dayCount: "ACT/365",
      rollConvention: "MODIFIED_FOLLOWING",
      calendarId: "IN_MUMBAI",
      stubType: "NONE",
      currency: "INR",
      discountCurveId: yc.id,
      spreadCurveId: sc ? sc.id : "",
      quoteType: "CURVE",
      quoteValue: "",
      valuationDate: "2026-03-16",
      settlementLag: 1,
    }),
  });
  showBanner(
    statusEl,
    priced.status === "OK" ? "ok" : "err",
    priced.status === "OK"
      ? `Priced with ${yc.id}${sc ? " + " + sc.id : ""}`
      : `${priced.errorCode}: ${priced.errorDetail}`
  );
  if (priced.status === "OK") {
    const items = [
      ["Clean Price (per Rs.100 face)", fmt(priced.cleanPrice, 6)],
      ["Dirty Price (per Rs.100 face)", fmt(priced.dirtyPrice, 6)],
      ["Implied YTM (%)", fmtPct(priced.ytm, 6)],
      ["Mod Duration", fmt(priced.modifiedDuration, 6)],
      ["Convexity", fmt(priced.convexity, 6)],
      ["DV01 (per Rs.100 face)", fmt(priced.dv01, 6)],
    ];
    metricsEl.innerHTML = items
      .map(([l, v]) => `<div class="metric-box"><div class="metric-label">${l}</div><div class="metric-val">${v}</div></div>`)
      .join("");
  }
}

initCurves().catch((err) => showBanner(statusEl, "err", err.message));
