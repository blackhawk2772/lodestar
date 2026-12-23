import { align, createWidget, deleteWidget, prop, widget } from "@zos/ui";
import { getDeviceInfo } from "@zos/device";
import { GESTURE_RIGHT, onDigitalCrown, onGesture } from "@zos/interaction";
import { push } from "@zos/router";
import { BasePage } from "@zeppos/zml/base-page";
import { computeArrowPolygon } from "../shared/excursion-core.js";

const PALETTE = {
  bg: 0x000000,
  primary: 0x38bdf8,
  text: 0xffffff,
  muted: 0x94a3b8,
  stale: 0xfbbf24,
  rec: 0xef4444,
  surface: 0x1e293b,
  danger: 0x7f1d1d,
};

Page(
  BasePage({
    state: {
      widgets: {},
      exitOverlayWidgets: [],
      unsubscribe: null,
      inAppNavOpen: false,
      canvasSize: 160,
      canvasRadius: 64,
    },

    build() {
      const app = getApp();
      const controller = app.globalData.controller;
      const { width, height } = getDeviceInfo();
      const cx = Math.round(width / 2);
      const canvasSize = Math.round(height * 0.34);
      const canvasRadius = Math.round(canvasSize * 0.42);
      this.state.canvasSize = canvasSize;
      this.state.canvasRadius = canvasRadius;

      const w = this.state.widgets;

      w.rec = createWidget(widget.TEXT, {
        x: Math.round(width * 0.35),
        y: Math.round(height * 0.06),
        w: Math.round(width * 0.30),
        h: Math.round(height * 0.06),
        text: "",
        color: PALETTE.rec,
        text_size: 20,
        align_h: align.CENTER_H,
      });

      w.arrowCanvas = createWidget(widget.CANVAS, {
        x: cx - Math.round(canvasSize / 2),
        y: Math.round(height * 0.14),
        w: canvasSize,
        h: canvasSize,
      });

      w.statusGlyph = createWidget(widget.TEXT, {
        x: cx - 60,
        y: Math.round(height * 0.22),
        w: 120,
        h: 72,
        text: "",
        color: PALETTE.muted,
        text_size: 56,
        align_h: align.CENTER_H,
        align_v: align.CENTER_V,
      });

      w.targetName = createWidget(widget.TEXT, {
        x: Math.round(width * 0.10),
        y: Math.round(height * 0.48),
        w: Math.round(width * 0.80),
        h: Math.round(height * 0.09),
        text: "Connecting…",
        color: PALETTE.text,
        text_size: 30,
        align_h: align.CENTER_H,
      });

      w.metrics = createWidget(widget.TEXT, {
        x: Math.round(width * 0.10),
        y: Math.round(height * 0.57),
        w: Math.round(width * 0.80),
        h: Math.round(height * 0.08),
        text: "",
        color: PALETTE.primary,
        text_size: 26,
        align_h: align.CENTER_H,
      });

      w.staleness = createWidget(widget.TEXT, {
        x: Math.round(width * 0.15),
        y: Math.round(height * 0.65),
        w: Math.round(width * 0.70),
        h: Math.round(height * 0.07),
        text: "",
        color: PALETTE.stale,
        text_size: 22,
        align_h: align.CENTER_H,
      });

      const btnW = Math.round(width * 0.56);
      w.listBtn = createWidget(widget.BUTTON, {
        x: cx - Math.round(btnW / 2),
        y: Math.round(height * 0.74),
        w: btnW,
        h: Math.round(height * 0.13),
        radius: Math.round(height * 0.065),
        normal_color: PALETTE.surface,
        press_color: 0x334155,
        text: "Participants",
        text_size: 24,
        color: PALETTE.text,
        click_func: () => this.openParticipants(),
      });

      onDigitalCrown({
        callback: () => this.openParticipants(),
      });

      onGesture({
        callback: (event) => {
          if (event === GESTURE_RIGHT) {
            return this.handleManualExit();
          }
          return false;
        },
      });

      this.state.unsubscribe = controller.subscribe(({ view, recorder }) => {
        this.renderState(view, recorder);
      });
      const initial = controller.getState();
      this.renderState(initial.view, initial.recorder);
    },

    openParticipants() {
      this.state.inAppNavOpen = true;
      push({ url: "page/participants" });
    },

    clearCanvas() {
      const { arrowCanvas } = this.state.widgets;
      const size = this.state.canvasSize;
      arrowCanvas.clear({ x: 0, y: 0, w: size, h: size });
    },

    renderState(view, recorder) {
      const w = this.state.widgets;
      w.rec.setProperty(prop.TEXT, recorder && recorder.isRecording ? "● REC" : "");

      if (view.excursionEnded) {
        this.clearCanvas();
        w.statusGlyph.setProperty(prop.TEXT, "");
        w.targetName.setProperty(prop.TEXT, "Excursion ended");
        w.metrics.setProperty(prop.TEXT, "");
        w.staleness.setProperty(prop.TEXT, "");
        return;
      }

      if (view.isPaused) {
        this.clearCanvas();
        w.statusGlyph.setProperty(prop.TEXT, "⏸");
        w.statusGlyph.setProperty(prop.COLOR, PALETTE.stale);
        w.targetName.setProperty(prop.TEXT, "Sharing paused");
        w.metrics.setProperty(prop.TEXT, "Others hidden");
        w.staleness.setProperty(prop.TEXT, "");
        return;
      }

      const target = view.focusedTarget;
      if (!target) {
        this.clearCanvas();
        w.statusGlyph.setProperty(prop.TEXT, "○");
        w.statusGlyph.setProperty(prop.COLOR, PALETTE.muted);
        w.targetName.setProperty(prop.TEXT, view.active ? "Waiting for Participants…" : "Connecting…");
        w.metrics.setProperty(prop.TEXT, "");
        w.staleness.setProperty(prop.TEXT, view.errorMessage || "");
        return;
      }

      const color = target.isStale ? PALETTE.stale : PALETTE.primary;
      this.clearCanvas();
      if (typeof target.relativeBearingDeg === "number") {
        w.statusGlyph.setProperty(prop.TEXT, "");
        const mid = Math.round(this.state.canvasSize / 2);
        const pts = computeArrowPolygon(mid, mid, this.state.canvasRadius, target.relativeBearingDeg);
        w.arrowCanvas.drawPoly({
          data_array: pts,
          color,
        });
      } else {
        w.statusGlyph.setProperty(prop.TEXT, "○");
        w.statusGlyph.setProperty(prop.COLOR, color);
      }

      w.targetName.setProperty(prop.TEXT, target.displayName);
      const summary = [target.distanceLabel, target.elevationLabel].filter(Boolean).join(" · ");
      w.metrics.setProperty(prop.TEXT, summary || "Locating…");
      w.metrics.setProperty(prop.COLOR, color);
      w.staleness.setProperty(prop.TEXT, target.stalenessLabel || "");
    },

    handleManualExit() {
      const controller = getApp().globalData.controller;
      const decision = controller.handleManualExit();
      if (decision === "PROMPT") {
        this.showExitConfirmDialog(controller);
        return true;
      }
      return false;
    },

    clearExitOverlay() {
      for (const widgetRef of this.state.exitOverlayWidgets) {
        deleteWidget(widgetRef);
      }
      this.state.exitOverlayWidgets = [];
    },

    showExitConfirmDialog(controller) {
      if (this.state.exitOverlayWidgets.length > 0) return;
      const { width, height } = getDeviceInfo();
      const btnW = Math.round(width * 0.64);
      const btnX = Math.round((width - btnW) / 2);
      const btnH = Math.round(height * 0.12);

      const overlay = [
        createWidget(widget.FILL_RECT, {
          x: 0,
          y: 0,
          w: width,
          h: height,
          color: PALETTE.bg,
        }),
        createWidget(widget.BUTTON, {
          x: btnX,
          y: Math.round(height * 0.24),
          w: btnW,
          h: btnH,
          radius: Math.round(btnH / 2),
          normal_color: PALETTE.primary,
          text: "Save & Exit",
          color: PALETTE.bg,
          click_func: () => {
            this.clearExitOverlay();
            controller.chooseExitAction("save");
          },
        }),
        createWidget(widget.BUTTON, {
          x: btnX,
          y: Math.round(height * 0.42),
          w: btnW,
          h: btnH,
          radius: Math.round(btnH / 2),
          normal_color: PALETTE.surface,
          text: "Resume",
          color: PALETTE.text,
          click_func: () => {
            this.clearExitOverlay();
            controller.chooseExitAction("resume");
          },
        }),
        createWidget(widget.BUTTON, {
          x: btnX,
          y: Math.round(height * 0.60),
          w: btnW,
          h: btnH,
          radius: Math.round(btnH / 2),
          normal_color: PALETTE.danger,
          text: "Discard & Exit",
          color: PALETTE.text,
          click_func: () => {
            this.clearExitOverlay();
            controller.chooseExitAction("discard");
          },
        }),
      ];
      this.state.exitOverlayWidgets = overlay;
    },

    onResume() {
      this.state.inAppNavOpen = false;
      getApp().globalData.controller.setBackgrounded(false);
    },

    onPause() {
      if (!this.state.inAppNavOpen) {
        getApp().globalData.controller.setBackgrounded(true);
      }
    },

    onDestroy() {
      this.clearExitOverlay();
      if (this.state.unsubscribe) {
        this.state.unsubscribe();
        this.state.unsubscribe = null;
      }
    },
  }),
);
