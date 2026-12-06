let cfChart = null;

const PRESETS = {
  sample3y: {
    isin: "SAMPLE3Y",
    issueDate: "2024-01-15",
    maturityDate: "2027-01-15",
    faceValue: "1000",
    couponType: "FIXED",
    couponRate: "0.08",
    frequency: "2",
    dayCount: "30/360",
    rollConvention: "UNADJUSTED",
    stubType: "NONE",
    valuationDate: "2024-01-15",
    settlementLag: "0",
    quoteType: "YIELD",
    quoteValue: "0.10",
    discountCurveId: "",
    spreadCurveId: "",
  },
  inrNcd: {
    isin: "INE001A01036",
    issueDate: "2024-01-15",
    maturityDate: "2029-01-15",
    faceValue: "1000",
    couponType: "FIXED",
    couponRate: "0.0825",
    frequency: "2",
    dayCount: "ACT/365",
    rollConvention: "MODIFIED_FOLLOWING",
    stubType: "NONE",
    valuationDate: "2026-03-16",
    settlementLag: "1",
    quoteType: "YIELD",
    quoteValue: "0.0850",
    discountCurveId: "",
    spreadCurveId: "",
  },
  zeroCoupon: {
    isin: "INE007G12065",
    issueDate: "2024-06-01",
    maturityDate: "2029-06-01",
    faceValue: "1000",
    couponType: "ZERO_COUPON",
    couponRate: "0.0",
    frequency: "2",
    dayCount: "ACT/365",
    rollConvention: "MODIFIED_FOLLOWING",
    stubType: "NONE",
    valuationDate: "2026-03-16",
    settlementLag: "1",
    quoteType: "YIELD",
    quoteValue: "0.0795",
    discountCurveId: "",
    spreadCurveId: "",
  },
  leap29: {
    isin: "LEAP29",
    issueDate: "2024-02-29",
    maturityDate: "2028-02-29",
    faceValue: "1000",
    couponType: "FIXED",
    couponRate: "0.08",
    frequency: "2",
    dayCount: "ACT/ACT ISDA",
    rollConvention: "MODIFIED_FOLLOWING",
    stubType: "NONE",
    valuationDate: "2026-03-16",
    settlementLag: "1",
    quoteType: "YIELD",
    quoteValue: "0.078",
    discountCurveId: "",
    spreadCurveId: "",
  },
  curvePriced: {
    isin: "INE001A01036",
    issueDate: "2024-01-15",
    maturityDate: "2029-01-15",
    faceValue: "1000",
    couponType: "FIXED",
    couponRate: "0.0825",
    frequency: "2",
    dayCount: "ACT/365",
    rollConvention: "MODIFIED_FOLLOWING",
    stubType: "NONE",
    valuationDate: "2026-03-16",
    settlementLag: "1",
    quoteType: "CURVE",
    quoteValue: "",
    discountCurveId: "INR_GSEC",
    spreadCurveId: "SPREAD_AAA",
  },
};

const form = document.getElementById("price-form");
const statusEl = document.getElementById("price-status");
const resultCard = document.getElementById("result-card");
const scheduleCard = document.getElementById("schedule-card");
const metricsGrid = document.getElementById("metrics-grid");
const cfTbody = document.getElementById("cf-tbody");
const priceBtn = document.getElementById("price-btn");

document.querySelectorAll("[data-preset]").forEach((btn) => {
  btn.addEventListener("click", () => {
    const preset = PRESETS[btn.dataset.preset];
    if (!preset) return;
    Object.entries(preset).forEach(([k, v]) => {
      const el = form.elements.namedItem(k);
      if (el) el.value = v;
    });
    submitPrice();
  });
});

form.addEventListener("submit", (e) => {
  e.preventDefault();
  submitPrice();
});

async function submitPrice() {
  priceBtn.disabled = true;
  try {
    const fd = new FormData(form);
    const payload = {
      isin: fd.get("isin"),
      issueDate: fd.get("issueDate"),
      maturityDate: fd.get("maturityDate"),
      faceValue: fd.get("faceValue"),
      couponType: fd.get("couponType"),
      couponRate: fd.get("couponRate"),
      frequency: fd.get("frequency"),
      dayCount: fd.get("dayCount"),
      rollConvention: fd.get("rollConvention"),
      calendarId: "IN_MUMBAI",
      stubType: fd.get("stubType"),
      currency: "INR",
      discountCurveId: fd.get("discountCurveId"),
      spreadCurveId: fd.get("spreadCurveId"),
      quoteType: fd.get("quoteType"),
      quoteValue: fd.get("quoteValue"),
      valuationDate: fd.get("valuationDate"),
      settlementLag: Number(fd.get("settlementLag")),
    };
    const res = await fetchJson("/api/price", { method: "POST", body: JSON.stringify(payload) });
    if (res.status === "ERR") {
      showBanner(statusEl, "err", `${res.errorCode}: ${res.errorDetail}`);
      resultCard.hidden = true;
      scheduleCard.hidden = true;
      return;
    }
    showBanner(statusEl, "ok", `Priced ${payload.isin} (${payload.quoteType}) cleanly.`);
    renderMetrics(res);
    renderSchedule(res.cashFlows || []);
  } catch (err) {
    showBanner(statusEl, "err", err.message);
    resultCard.hidden = true;
    scheduleCard.hidden = true;
  } finally {
    priceBtn.disabled = false;
  }
}

function renderMetrics(res) {
  const items = [
    ["Clean Price (per Rs.100 face)", fmt(res.cleanPrice, 6)],
    ["Dirty Price (per Rs.100 face)", fmt(res.dirtyPrice, 6)],
    ["Accrued Interest (per Rs.100 face)", fmt(res.accrued, 6)],
    ["YTM (%)", fmtPct(res.ytm, 6)],
    ["Modified Duration", fmt(res.modifiedDuration, 6)],
    ["Convexity", fmt(res.convexity, 6)],
    ["DV01 (per Rs.100 face)", fmt(res.dv01, 6)],
  ];
  metricsGrid.innerHTML = items
    .map(
      ([label, val]) =>
        `<div class="metric-box"><div class="metric-label">${label}</div><div class="metric-val">${val}</div></div>`
    )
    .join("");
  resultCard.hidden = false;
}

function renderSchedule(flows) {
  cfTbody.innerHTML = flows
    .map(
      (cf, idx) =>
        `<tr><td>${idx + 1}</td><td>${cf.unadjustedStart}</td><td>${cf.unadjustedEnd}</td><td>${cf.paymentDate}</td><td>${fmt(cf.amount, 6)}</td><td>${cf.stub ? "Yes" : "No"}</td></tr>`
    )
    .join("");
  scheduleCard.hidden = false;

  const ctx = document.getElementById("cf-chart");
  if (cfChart) cfChart.destroy();
  cfChart = new Chart(ctx, {
    type: "bar",
    data: {
      labels: flows.map((f) => f.paymentDate),
      datasets: [
        {
          label: "Cash Flow (per Rs.100 face)",
          data: flows.map((f) => f.amount),
          backgroundColor: "#0b57d0",
        },
      ],
    },
    options: { responsive: true, maintainAspectRatio: false },
  });
}

submitPrice();
