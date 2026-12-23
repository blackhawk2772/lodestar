import { align, createWidget, deleteWidget, widget } from "@zos/ui";
import { getDeviceInfo } from "@zos/device";
import { back } from "@zos/router";
import { BasePage } from "@zeppos/zml/base-page";

const PALETTE = {
  primary: 0x38bdf8,
  surface: 0x1e293b,
  danger: 0x7f1d1d,
  text: 0xffffff,
  stale: 0xfbbf24,
};

Page(
  BasePage({
    state: {
      container: null,
      unsubscribe: null,
    },

    build() {
      const controller = getApp().globalData.controller;
      this.renderList(controller, controller.getState().view);
      this.state.unsubscribe = controller.subscribe(({ view }) => {
        this.renderList(controller, view);
      });
    },

    renderList(controller, view) {
      if (this.state.container) {
        deleteWidget(this.state.container);
        this.state.container = null;
      }

      const { width, height } = getDeviceInfo();
      const container = createWidget(widget.VIEW_CONTAINER, {
        x: 0,
        y: 0,
        w: width,
        h: height,
        scroll_enable: 1,
      });
      this.state.container = container;

      const padX = Math.round(width * 0.12);
      const itemW = width - padX * 2;
      let y = Math.round(height * 0.11);

      container.createWidget(widget.TEXT, {
        x: padX,
        y,
        w: itemW,
        h: 40,
        text: "Participants",
        color: PALETTE.text,
        text_size: 28,
        align_h: align.CENTER_H,
      });
      y += 48;

      if (view.excursionEnded) {
        container.createWidget(widget.TEXT, {
          x: padX,
          y,
          w: itemW,
          h: 40,
          text: "Excursion ended",
          color: PALETTE.stale,
          text_size: 22,
          align_h: align.CENTER_H,
        });
        y += 48;
      } else {
        // Read-only 6-char join code when Host (zero Host moderation controls).
        if (view.isSelfHost && view.formattedJoinCode) {
          container.createWidget(widget.TEXT, {
            x: padX,
            y,
            w: itemW,
            h: 36,
            text: `Code: ${view.formattedJoinCode}`,
            color: PALETTE.primary,
            text_size: 24,
            align_h: align.CENTER_H,
          });
          y += 44;
        }

        if (view.isPaused) {
          container.createWidget(widget.TEXT, {
            x: padX,
            y,
            w: itemW,
            h: 40,
            text: "Sharing paused — others hidden",
            color: PALETTE.stale,
            text_size: 20,
            align_h: align.CENTER_H,
          });
          y += 48;
        } else {
          for (const target of view.targets) {
            const subtitle = [target.distanceLabel, target.stalenessLabel].filter(Boolean).join(" · ");
            container.createWidget(widget.BUTTON, {
              x: padX,
              y,
              w: itemW,
              h: 62,
              radius: 28,
              normal_color: target.isFocused ? PALETTE.primary : PALETTE.surface,
              press_color: 0x334155,
              text: subtitle ? `${target.displayName} (${subtitle})` : target.displayName,
              text_size: 20,
              color: target.isFocused ? 0x000000 : PALETTE.text,
              click_func: () => {
                controller.selectTarget(target.targetId);
                back();
              },
            });
            y += 72;
          }
        }

        container.createWidget(widget.BUTTON, {
          x: padX,
          y,
          w: itemW,
          h: 58,
          radius: 28,
          normal_color: PALETTE.surface,
          press_color: 0x334155,
          text: view.isPaused ? "Resume Sharing" : "Pause Sharing",
          text_size: 22,
          color: PALETTE.text,
          click_func: () => {
            controller.togglePauseSharing();
            back();
          },
        });
        y += 68;
      }

      container.createWidget(widget.BUTTON, {
        x: padX,
        y,
        w: itemW,
        h: 58,
        radius: 28,
        normal_color: PALETTE.danger,
        press_color: 0x991b1b,
        text: "Leave Excursion",
        text_size: 22,
        color: PALETTE.text,
        click_func: () => {
          controller.leaveExcursion();
        },
      });
    },

    onDestroy() {
      if (this.state.unsubscribe) {
        this.state.unsubscribe();
        this.state.unsubscribe = null;
      }
      if (this.state.container) {
        deleteWidget(this.state.container);
        this.state.container = null;
      }
    },
  }),
);
