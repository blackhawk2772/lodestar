import { BaseApp } from "@zeppos/zml/base-app";
import { createZeppAppController } from "./shared/app-controller.js";
import {
  createZosLifecyclePort,
  createZosSensorPort,
  createZosWorkoutPort,
} from "./shared/zos-adapters.js";

App(
  BaseApp({
    globalData: {
      controller: null,
    },

    onCreate() {
      this.globalData.controller = createZeppAppController({
        relayPort: {
          request: (payload) => this.request(payload),
        },
        sensorPort: createZosSensorPort(),
        workoutPort: createZosWorkoutPort(),
        lifecyclePort: createZosLifecyclePort(),
      });
      this.globalData.controller.start();
    },

    onCall(data) {
      if (data && data.type === "SETTINGS_CHANGED" && this.globalData.controller) {
        this.globalData.controller.onSettingsChanged();
      }
    },

    onDestroy() {
      if (this.globalData.controller) {
        this.globalData.controller.onDestroy();
      }
    },
  }),
);
