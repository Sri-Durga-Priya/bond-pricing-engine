async function fetchJson(url, options = {}) {
  const response = await fetch(url, {
    headers: { "Content-Type": "application/json", ...(options.headers || {}) },
    ...options,
  });
  const contentType = response.headers.get("content-type") || "";
  const text = await response.text();
  let data = null;
  if (text) {
    try {
      data = JSON.parse(text);
    } catch {
      const snippet = text.replace(/\s+/g, " ").trim().slice(0, 180);
      throw new Error(
        `Unexpected non-JSON response (HTTP ${response.status}, ${contentType || "unknown type"}): ${
          snippet || response.statusText || "empty body"
        }`
      );
    }
  }
  if (!response.ok) {
    const firstErr =
      data && Array.isArray(data.errors) && data.errors.length > 0 ? data.errors[0] : null;
    const msg =
      (firstErr && (firstErr.code ? `${firstErr.code}: ${firstErr.message}` : firstErr.message)) ||
      (data && (data.error || data.errorDetail || data.errorMessage)) ||
      `HTTP ${response.status} ${response.statusText || ""}`.trim();
    const err = new Error(msg);
    err.status = response.status;
    err.payload = data;
    throw err;
  }
  if (data === null) {
    throw new Error(`Empty response body from ${url} (HTTP ${response.status})`);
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
