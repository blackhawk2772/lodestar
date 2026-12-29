import { describe, it } from "node:test";
import assert from "node:assert/strict";
import { createSideServiceRelay, redactForLog } from "../app-side/http-relay.js";

describe("Slice 4: Zepp OS Side Service HTTP relay", () => {
  it("routes CREATE, JOIN, SYNC, LEAVE (204), and 404 properly", async () => {
    const calls = [];
    const fakeFetch = async (url, init) => {
      calls.push({ url, method: init.method, headers: init.headers, body: init.body });
      if (url.endsWith("/v1/excursions")) {
        return {
          status: 201,
          ok: true,
          async text() {
            return JSON.stringify({
              excursion_id: "exc-1",
              join_code: "K7M9PX",
              participant_id: "p-1",
              session_token: "tok-secret",
              expires_at: "2026-12-24T12:00:00Z",
            });
          },
        };
      }
      if (url.endsWith("/v1/excursions/join")) {
        return {
          status: 200,
          ok: true,
          async text() {
            return JSON.stringify({
              excursion_id: "exc-1",
              participant_id: "p-2",
              session_token: "tok-2",
              expires_at: "2026-12-24T12:00:00Z",
            });
          },
        };
      }
      if (url.endsWith("/v1/excursions/exc-1/sync")) {
        if (init.headers.Authorization === "Bearer expired") {
          return {
            status: 404,
            ok: false,
            async text() {
              return JSON.stringify({ error: "excursion_not_found" });
            },
          };
        }
        return {
          status: 200,
          ok: true,
          async text() {
            return JSON.stringify({
              v: 1,
              revision: 2,
              unchanged: true,
              expires_at: "2026-12-24T12:00:00Z",
            });
          },
        };
      }
      if (url.endsWith("/v1/excursions/exc-1/leave")) {
        return {
          status: 204,
          ok: true,
          async text() {
            return "";
          },
        };
      }
      return { status: 500, ok: false, async text() { return ""; } };
    };

    const relay = createSideServiceRelay({
      fetchFn: fakeFetch,
      getBaseUrl: () => "http://127.0.0.1:8080/",
    });

    const created = await relay.handleRequest({
      type: "CREATE",
      displayName: "Alex",
    });
    assert.equal(created.ok, true);
    assert.equal(created.status, 201);
    assert.equal(created.data.join_code, "K7M9PX");

    const joined = await relay.handleRequest({
      type: "JOIN",
      displayName: "Maya",
      joinCode: "k7m-olx",
    });
    assert.equal(joined.ok, true);
    assert.equal(JSON.parse(calls[1].body).join_code, "K7M01X");

    const synced = await relay.handleRequest({
      type: "SYNC",
      excursionId: "exc-1",
      sessionToken: "tok-secret",
      payload: { v: 1, is_paused: false, since_revision: 2 },
    });
    assert.equal(synced.ok, true);
    assert.equal(synced.data.unchanged, true);
    assert.equal(calls[2].headers.Authorization, "Bearer tok-secret");

    const ended = await relay.handleRequest({
      type: "SYNC",
      excursionId: "exc-1",
      sessionToken: "expired",
      payload: { v: 1, is_paused: false },
    });
    assert.equal(ended.ok, false);
    assert.equal(ended.status, 404);
    assert.equal(ended.error, "excursion_not_found");

    const left = await relay.handleRequest({
      type: "LEAVE",
      excursionId: "exc-1",
      sessionToken: "tok-secret",
    });
    assert.equal(left.ok, true);
    assert.equal(left.status, 204);
  });

  it("redacts coordinates and session_token from diagnostic summaries", () => {
    const clean = redactForLog({
      excursionId: "exc-1",
      session_token: "super-secret",
      sessionToken: "super-secret",
      position: { lat: 37.7749, lng: -122.4194, alt_m: 120 },
      lat: 37.7749,
      lng: -122.4194,
    });
    const text = JSON.stringify(clean);
    assert.equal(text.includes("super-secret"), false);
    assert.equal(text.includes("37.7749"), false);
    assert.equal(text.includes("-122.4194"), false);
    assert.equal(clean.excursionId, "exc-1");
  });

  it("normalizes Zepp Side Service fetch responses ({ status, body } without ok/text)", async () => {
    const fakeFetch = async (url, init) => {
      if (url.endsWith("/v1/excursions")) {
        return {
          status: 201,
          body: JSON.stringify({
            excursion_id: "exc-z",
            join_code: "K7M9PX",
            participant_id: "p-1",
            session_token: "tok-z",
            expires_at: "2026-12-24T12:00:00Z",
          }),
        };
      }
      if (url.endsWith("/v1/excursions/exc-z/sync")) {
        if (init.headers.Authorization === "Bearer missing") {
          return {
            status: 404,
            body: JSON.stringify({ error: "excursion_not_found" }),
          };
        }
        return {
          status: 200,
          body: {
            v: 1,
            revision: 4,
            unchanged: true,
            expires_at: "2026-12-24T12:00:00Z",
          },
        };
      }
      if (url.endsWith("/v1/excursions/exc-z/leave")) {
        return { status: 204, body: "" };
      }
      return { status: 500, body: "" };
    };

    const relay = createSideServiceRelay({
      fetchFn: fakeFetch,
      getBaseUrl: () => "https://lodestar.example.com",
    });

    const created = await relay.handleRequest({ type: "CREATE", displayName: "Alex" });
    assert.equal(created.ok, true);
    assert.equal(created.status, 201);
    assert.equal(created.data.excursion_id, "exc-z");

    const synced = await relay.handleRequest({
      type: "SYNC",
      excursionId: "exc-z",
      sessionToken: "tok-z",
      payload: { v: 1, is_paused: false, since_revision: 4 },
    });
    assert.equal(synced.ok, true);
    assert.equal(synced.status, 200);
    assert.equal(synced.data.unchanged, true);

    const notFound = await relay.handleRequest({
      type: "SYNC",
      excursionId: "exc-z",
      sessionToken: "missing",
      payload: { v: 1, is_paused: false },
    });
    assert.equal(notFound.ok, false);
    assert.equal(notFound.status, 404);
    assert.equal(notFound.error, "excursion_not_found");

    const left = await relay.handleRequest({
      type: "LEAVE",
      excursionId: "exc-z",
      sessionToken: "tok-z",
    });
    assert.equal(left.ok, true);
    assert.equal(left.status, 204);
  });

  it("handles GET_SETTINGS with defaults and stored values inside the relay", async () => {
    const store = new Map();
    const settingsStore = { getItem: (k) => (store.has(k) ? store.get(k) : null) };
    const relay = createSideServiceRelay({
      fetchFn: async () => ({ status: 200, body: {} }),
      settingsStore,
    });

    const defaults = await relay.handleRequest({ type: "GET_SETTINGS" });
    assert.equal(defaults.ok, true);
    assert.deepEqual(defaults.data, {
      displayName: "",
      joinCode: "",
      backendBaseUrl: "https://lodestar-backend.fly.dev",
      recordActivity: false,
      activitySport: "Hiking",
    });

    store.set("display_name", "Sam");
    store.set("join_code", "K7M-9PX");
    store.set("backend_base_url", "http://127.0.0.1:8080");
    store.set("record_activity", "true");
    store.set("activity_sport", "Cycling");

    const loaded = await relay.handleRequest({ type: "GET_SETTINGS" });
    assert.equal(loaded.ok, true);
    assert.deepEqual(loaded.data, {
      displayName: "Sam",
      joinCode: "K7M-9PX",
      backendBaseUrl: "http://127.0.0.1:8080",
      recordActivity: true,
      activitySport: "Cycling",
    });
  });

  it("rejects invalid excursionId and missing sessionToken on SYNC and LEAVE", async () => {
    let fetchCalls = 0;
    const relay = createSideServiceRelay({
      fetchFn: async () => {
        fetchCalls += 1;
        return { status: 200, body: {} };
      },
      getBaseUrl: () => "https://lodestar.example.com",
    });

    for (const badId of ["", "../evil", "a/b", "exc 1"]) {
      const s = await relay.handleRequest({
        type: "SYNC",
        excursionId: badId,
        sessionToken: "tok",
        payload: { v: 1 },
      });
      assert.equal(s.ok, false);
      assert.equal(s.status, 400);

      const l = await relay.handleRequest({
        type: "LEAVE",
        excursionId: badId,
        sessionToken: "tok",
      });
      assert.equal(l.ok, false);
      assert.equal(l.status, 400);
    }

    const noTokSync = await relay.handleRequest({
      type: "SYNC",
      excursionId: "exc-1",
      sessionToken: "",
      payload: { v: 1 },
    });
    assert.equal(noTokSync.ok, false);
    assert.equal(noTokSync.status, 400);

    const noTokLeave = await relay.handleRequest({
      type: "LEAVE",
      excursionId: "exc-1",
      sessionToken: "",
    });
    assert.equal(noTokLeave.ok, false);
    assert.equal(noTokLeave.status, 400);

    assert.equal(fetchCalls, 0);
  });

  it("logs redacted summaries on error and network failures without tokens or positions", async () => {
    const logged = [];
    const relay = createSideServiceRelay({
      fetchFn: async () => {
        throw new Error("boom tok-secret 37.7749 -122.4194");
      },
      getBaseUrl: () => "https://lodestar.example.com",
      logFn: (entry) => logged.push(entry),
    });

    const res = await relay.handleRequest({
      type: "SYNC",
      excursionId: "exc-1",
      sessionToken: "tok-secret",
      payload: { v: 1, position: { lat: 37.7749, lng: -122.4194 } },
    });
    assert.equal(res.ok, false);
    assert.equal(res.status, 0);
    assert.equal(logged.length, 1);
    const serialized = JSON.stringify(logged[0]);
    assert.equal(serialized.includes("tok-secret"), false);
    assert.equal(serialized.includes("37.7749"), false);
    assert.equal(serialized.includes("-122.4194"), false);
    assert.equal(logged[0].type, "SYNC");
    assert.equal(logged[0].status, 0);
    assert.equal(logged[0].error, "network_error");
  });
});
