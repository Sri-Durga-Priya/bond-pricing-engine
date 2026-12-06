async function fetchJson(url, options = {}) {
  const response = await fetch(url, {
    headers: { "Content-Type": "application/json", ...(options.headers || {}) },
    ...options,
  });
  const text = await response.text();
  let data = null;
  try {
    data = text ? JSON.parse(text) : null;
  } catch {
    throw new Error(`Invalid JSON from ${url}`);
  }
  if (!response.ok) {
    throw new Error((data && (data.error || data.errorDetail)) || `HTTP ${response.status}`);
  }
  return data;
}

function fmt(value, decimals = 6) {
  if (value === null || value === undefined || value === "" || Number.isNaN(Number(value))) {
    return "—";
  }
  return Number(value).toFixed(decimals);
}

function fmtPct(decimalValue, decimals = 6) {
  if (
    decimalValue === null ||
    decimalValue === undefined ||
    decimalValue === "" ||
    Number.isNaN(Number(decimalValue))
  ) {
    return "—";
  }
  return `${(Number(decimalValue) * 100).toFixed(decimals)}%`;
}

function showBanner(el, kind, message) {
  el.className = `banner ${kind}`;
  el.textContent = message;
  el.hidden = false;
}

function escapeHtml(value) {
  return String(value ?? "")
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;")
    .replaceAll("'", "&#39;");
}
