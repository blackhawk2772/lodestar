import { normalizeJoinCode } from "../shared/excursion-core.js";

const DEFAULT_BASE_URL = "https://lodestar-backend.fly.dev";
const EXCURSION_ID_PATTERN = /^[A-Za-z0-9_-]{1,64}$/;

const REDACTED_KEYS = new Set([
  "session_token",
  "sessionToken",
  "Authorization",
  "authorization",
  "lat",
  "lng",
  "alt_m",
  "position",
  "positions",
]);

export function redactForLog(value) {
  if (value === null || typeof value !== "object") return value;
  if (Array.isArray(value)) return value.map(redactForLog);
  const out = {};
  for (const [k, v] of Object.entries(value)) {
    if (REDACTED_KEYS.has(k)) {
      out[k] = "[REDACTED]";
    } else {
      out[k] = redactForLog(v);
    }
  }
  return out;
}

function isValidExcursionId(id) {
  return typeof id === "string" && EXCURSION_ID_PATTERN.test(id);
}

function isNonEmptyToken(token) {
  return typeof token === "string" && token.trim().length > 0;
}

export function createSideServiceRelay({
  fetchFn = globalThis.fetch,
  settingsStore = null,
  getBaseUrl = null,
  defaultBaseUrl = DEFAULT_BASE_URL,
  logFn = null,
} = {}) {
  function readSettings() {
    const get = (key) => (settingsStore && typeof settingsStore.getItem === "function" ? settingsStore.getItem(key) : null);
    return {
      displayName: get("display_name") || "",
      joinCode: get("join_code") || "",
      backendBaseUrl: get("backend_base_url") || defaultBaseUrl,
      recordActivity: get("record_activity") === "true",
      activitySport: get("activity_sport") || "Hiking",
    };
  }

  function resolveBaseUrl() {
    const raw = typeof getBaseUrl === "function" ? getBaseUrl() : readSettings().backendBaseUrl;
    return String(raw || defaultBaseUrl).replace(/\/+$/, "");
  }

  function emitLog(entry) {
    if (typeof logFn === "function") {
      logFn(redactForLog(entry));
    }
  }

  async function postJson(type, path, body, bearerToken = null, excursionId = null) {
    const base = resolveBaseUrl();
    const headers = { "Content-Type": "application/json" };
    if (bearerToken) {
      headers.Authorization = `Bearer ${bearerToken}`;
    }
    try {
      const resp = await fetchFn(`${base}${path}`, {
        method: "POST",
        headers,
        body: body !== undefined ? JSON.stringify(body) : undefined,
      });
      const status = typeof resp?.status === "number" ? resp.status : 0;
      const isOk = typeof resp?.ok === "boolean" ? resp.ok : status >= 200 && status < 300;
      const rawBody = typeof resp?.text === "function" ? await resp.text() : resp?.body;

      if (status === 204 || rawBody === "" || rawBody === null || rawBody === undefined) {
        if (isOk || status === 204) {
          return { ok: true, status, data: null };
        }
        const err = `http_${status}`;
        emitLog({ type, status, error: err, excursionId });
        return { ok: false, status, error: err };
      }

      let parsed = null;
      if (typeof rawBody === "string") {
        try {
          parsed = JSON.parse(rawBody);
        } catch {
          emitLog({ type, status, error: "invalid_json", excursionId });
          return { ok: false, status, error: "invalid_json" };
        }
      } else if (typeof rawBody === "object") {
        parsed = rawBody;
      } else {
        emitLog({ type, status, error: "invalid_body", excursionId });
        return { ok: false, status, error: "invalid_body" };
      }

      if (isOk) {
        return { ok: true, status, data: parsed };
      }
      const err = parsed && parsed.error ? parsed.error : `http_${status}`;
      emitLog({ type, status, error: err, excursionId });
      return { ok: false, status, error: err };
    } catch {
      emitLog({ type, status: 0, error: "network_error", excursionId });
      return { ok: false, status: 0, error: "network_error" };
    }
  }

  function validateSessionRequest(req) {
    if (!isValidExcursionId(req.excursionId)) {
      return { ok: false, status: 400, error: "invalid_excursion_id" };
    }
    if (!isNonEmptyToken(req.sessionToken)) {
      return { ok: false, status: 400, error: "missing_session_token" };
    }
    return null;
  }

  return {
    readSettings,
    async handleRequest(req) {
      if (!req || typeof req.type !== "string") {
        return { ok: false, status: 400, error: "invalid_request" };
      }
      switch (req.type) {
        case "GET_SETTINGS":
          return { ok: true, status: 200, data: readSettings() };
        case "CREATE":
          return postJson("CREATE", "/v1/excursions", { display_name: req.displayName });
        case "JOIN": {
          const cleanCode = normalizeJoinCode(req.joinCode);
          if (!cleanCode) {
            return { ok: false, status: 400, error: "invalid_join_code" };
          }
          return postJson("JOIN", "/v1/excursions/join", {
            join_code: cleanCode,
            display_name: req.displayName,
          });
        }
        case "SYNC": {
          const err = validateSessionRequest(req);
          if (err) return err;
          return postJson(
            "SYNC",
            `/v1/excursions/${req.excursionId}/sync`,
            req.payload,
            req.sessionToken,
            req.excursionId,
          );
        }
        case "LEAVE": {
          const err = validateSessionRequest(req);
          if (err) return err;
          return postJson(
            "LEAVE",
            `/v1/excursions/${req.excursionId}/leave`,
            undefined,
            req.sessionToken,
            req.excursionId,
          );
        }
        default:
          return { ok: false, status: 400, error: "unknown_request_type" };
      }
    },
  };
}
