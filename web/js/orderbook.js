let sampleBooks = [];
let obChart = null;

const obJson = document.getElementById("ob-json");
const obStatus = document.getElementById("ob-status");
const obResults = document.getElementById("ob-results-card");
const obMetrics = document.getElementById("ob-metrics");
const obTbody = document.getElementById("ob-tbody");

const EDGE_BOOKS = {
  empty: { isin: "EMPTY_TEST", bids: [], asks: [{ price: 100.0, quantity: 100 }] },
  single: { isin: "SINGLE_TEST", bids: [{ price: 99.5, quantity: 500 }], asks: [] },
  zero: { isin: "ZERO_TEST", bids: [{ price: 99.5, quantity: 0 }, { price: 99.0, quantity: 0 }], asks: [] },
  crossed: { isin: "CROSSED_TEST", bids: [{ price: 100.5, quantity: 200 }, { price: 99.5, quantity: 300 }], asks: [{ price: 100.0, quantity: 150 }] },
};

async function initOrderBooks() {
  sampleBooks = await fetchJson("/api/orderbooks");
  if (sampleBooks.length > 0) {
    loadBookIntoEditor({ isin: sampleBooks[0].isin, bids: sampleBooks[0].bids, asks: sampleBooks[0].asks });
    renderAnalysis(sampleBooks[0]);
  }
}

document.querySelectorAll("[data-sample]").forEach((btn) => {
  btn.addEventListener("click", () => {
    const b = sampleBooks[Number(btn.dataset.sample)];
    if (!b) return;
    loadBookIntoEditor({ isin: b.isin, bids: b.bids, asks: b.asks });
    renderAnalysis(b);
  });
});

document.querySelectorAll("[data-edge]").forEach((btn) => {
  btn.addEventListener("click", async () => {
    try {
      const b = EDGE_BOOKS[btn.dataset.edge];
      loadBookIntoEditor(b);
      const res = await fetchJson("/api/orderbooks/analyze", { method: "POST", body: JSON.stringify(b) });
      renderAnalysis(res);
    } catch (err) {
      showBanner(obStatus, "err", err.message || "Unexpected request error.");
    }
  });
});

document.getElementById("ob-form").addEventListener("submit", async (e) => {
  e.preventDefault();
  try {
    const parsed = JSON.parse(obJson.value);
    const res = await fetchJson("/api/orderbooks/analyze", { method: "POST", body: JSON.stringify(parsed) });
    renderAnalysis(res);
  } catch (err) {
    showBanner(obStatus, "err", err.message);
  }
});

function loadBookIntoEditor(book) {
  obJson.value = JSON.stringify(book, null, 2);
}

function renderAnalysis(res) {
  if (res.status !== "OK") {
    showBanner(obStatus, "warn", `${res.reason}: ${res.detail}`);
    obResults.hidden = true;
    return;
  }
  showBanner(obStatus, "ok", `${res.isin}: elasticity estimated (${res.arcSegments.length} arc segments).`);
  obMetrics.innerHTML = [
    ["Avg Arc Elasticity", fmt(res.averageArcElasticity, 4)],
    ["Log-Log Elasticity (e)", fmt(res.logLogElasticity, 4)],
    ["Intercept (a)", fmt(res.logLogIntercept, 4)],
    ["R-Squared", fmt(res.rSquared, 6)],
  ]
    .map(([l, v]) => `<div class="metric-box"><div class="metric-label">${l}</div><div class="metric-val">${v}</div></div>`)
    .join("");

  obTbody.innerHTML = res.arcSegments
    .map(
      (s) =>
        `<tr><td>${fmt(s.p1, 4)}</td><td>${fmt(s.q1, 2)}</td><td>${fmt(s.p2, 4)}</td><td>${fmt(s.q2, 2)}</td><td>${fmt(s.arcElasticity, 4)}</td></tr>`
    )
    .join("");
  obResults.hidden = false;

  const points = [];
  if (res.arcSegments.length > 0) {
    points.push({ p: res.arcSegments[0].p1, q: res.arcSegments[0].q1 });
    res.arcSegments.forEach((s) => points.push({ p: s.p2, q: s.q2 }));
  }
  const ctx = document.getElementById("ob-chart");
  if (obChart) obChart.destroy();
  obChart = new Chart(ctx, {
    type: "line",
    data: {
      labels: points.map((pt) => fmt(pt.p, 2)),
      datasets: [{ label: "Cumulative Bid Demand Q(P)", data: points.map((pt) => pt.q), borderColor: "#0b57d0", tension: 0.1 }],
    },
    options: { responsive: true, maintainAspectRatio: false },
  });
}

initOrderBooks().catch((err) => showBanner(obStatus, "err", err.message));
