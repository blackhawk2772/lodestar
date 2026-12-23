import { BaseSideService } from "@zeppos/zml/base-side";
import { createSideServiceRelay } from "./http-relay.js";

const SETTINGS_KEYS = new Set([
  "display_name",
  "join_code",
  "backend_base_url",
  "record_activity",
  "activity_sport",
]);

const relay = createSideServiceRelay({
  fetchFn: (url, init) => fetch({ url, method: init.method, headers: init.headers, body: init.body }),
  settingsStore: settingsStorage,
});

AppSideService(
  BaseSideService({
    onInit() {},
    async onRequest(req, res) {
      const result = await relay.handleRequest(req);
      res(null, result);
    },
    onSettingsChange({ key }) {
      if (SETTINGS_KEYS.has(key)) {
        this.call({ type: "SETTINGS_CHANGED", data: relay.readSettings() });
      }
    },
    onDestroy() {},
  }),
);
