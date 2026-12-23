import Toybox.Graphics;
import Toybox.Lang;
import Toybox.Math;
import Toybox.WatchUi;

class CompassView extends WatchUi.View {
    private var _controller as ExcursionController;
    private var _inAppMenuOpen as Boolean = false;

    function initialize(controller as ExcursionController) {
        View.initialize();
        _controller = controller;
    }

    function setInAppMenuOpen(open as Boolean) as Void {
        _inAppMenuOpen = open;
    }

    function onShow() as Void {
        _inAppMenuOpen = false;
        _controller.setBackgrounded(false);
    }

    function onHide() as Void {
        if (!_inAppMenuOpen) {
            _controller.setBackgrounded(true);
        }
    }

    function onUpdate(dc as Graphics.Dc) as Void {
        dc.setColor(Graphics.COLOR_BLACK, Graphics.COLOR_BLACK);
        dc.clear();

        var cx = dc.getWidth() / 2;
        var cy = dc.getHeight() / 2;

        if (_controller.isRecording()) {
            dc.setColor(Graphics.COLOR_RED, Graphics.COLOR_TRANSPARENT);
            dc.drawText(cx, (dc.getHeight() * 0.08).toNumber(), Graphics.FONT_XTINY, "REC", Graphics.TEXT_JUSTIFY_CENTER);
        }

        if (_controller.isExcursionEnded()) {
            dc.setColor(Graphics.COLOR_YELLOW, Graphics.COLOR_TRANSPARENT);
            dc.drawText(
                cx,
                cy,
                Graphics.FONT_SMALL,
                WatchUi.loadResource(Rez.Strings.ExcursionEnded) as String,
                Graphics.TEXT_JUSTIFY_CENTER | Graphics.TEXT_JUSTIFY_VCENTER
            );
            return;
        }

        if (_controller.isPaused()) {
            dc.setColor(Graphics.COLOR_YELLOW, Graphics.COLOR_TRANSPARENT);
            dc.drawText(cx, cy - 14, Graphics.FONT_SMALL, WatchUi.loadResource(Rez.Strings.SharingPaused) as String, Graphics.TEXT_JUSTIFY_CENTER);
            dc.setColor(Graphics.COLOR_LT_GRAY, Graphics.COLOR_TRANSPARENT);
            dc.drawText(cx, cy + 16, Graphics.FONT_XTINY, WatchUi.loadResource(Rez.Strings.OthersHidden) as String, Graphics.TEXT_JUSTIFY_CENTER);
            return;
        }

        var target = _controller.getFocusedTarget();
        if (target == null) {
            dc.setColor(Graphics.COLOR_LT_GRAY, Graphics.COLOR_TRANSPARENT);
            var fallback = _controller.getStatusText();
            if (fallback.length() == 0) {
                fallback = WatchUi.loadResource(Rez.Strings.WaitingTargets) as String;
            }
            dc.drawText(cx, cy, Graphics.FONT_XTINY, fallback, Graphics.TEXT_JUSTIFY_CENTER | Graphics.TEXT_JUSTIFY_VCENTER);
            return;
        }

        var arrowColor = target.isStale ? Graphics.COLOR_YELLOW : Graphics.COLOR_BLUE;
        if (target.relativeBearingDeg != null) {
            drawArrow(dc, cx, (dc.getHeight() * 0.34).toNumber(), (dc.getHeight() * 0.16).toNumber(), target.relativeBearingDeg, arrowColor);
        }

        dc.setColor(Graphics.COLOR_WHITE, Graphics.COLOR_TRANSPARENT);
        dc.drawText(cx, (dc.getHeight() * 0.56).toNumber(), Graphics.FONT_SMALL, target.displayName, Graphics.TEXT_JUSTIFY_CENTER);

        var metricText = target.distanceMeters != null ? LodestarCore.formatDistance(target.distanceMeters) : "Locating…";
        if (target.elevationDeltaMeters != null) {
            metricText = metricText + " · " + LodestarCore.formatElevationDelta(target.elevationDeltaMeters);
        }
        dc.setColor(arrowColor, Graphics.COLOR_TRANSPARENT);
        dc.drawText(cx, (dc.getHeight() * 0.69).toNumber(), Graphics.FONT_TINY, metricText, Graphics.TEXT_JUSTIFY_CENTER);

        if (target.stalenessLabel != null) {
            dc.setColor(Graphics.COLOR_YELLOW, Graphics.COLOR_TRANSPARENT);
            dc.drawText(cx, (dc.getHeight() * 0.80).toNumber(), Graphics.FONT_XTINY, target.stalenessLabel, Graphics.TEXT_JUSTIFY_CENTER);
        }
    }

    private function drawArrow(dc as Graphics.Dc, cx as Number, cy as Number, radius as Number, deg as Double, color as Number) as Void {
        var rad = Math.toRadians(deg - 90.0);
        var backLeft = Math.toRadians(deg + 55.0);
        var backRight = Math.toRadians(deg + 125.0);
        var pts = [
            [cx + (radius * Math.cos(rad)).toNumber(), cy + (radius * Math.sin(rad)).toNumber()],
            [cx + (radius * 0.7 * Math.cos(backLeft)).toNumber(), cy + (radius * 0.7 * Math.sin(backLeft)).toNumber()],
            [cx, cy],
            [cx + (radius * 0.7 * Math.cos(backRight)).toNumber(), cy + (radius * 0.7 * Math.sin(backRight)).toNumber()],
        ];
        dc.setColor(color, Graphics.COLOR_TRANSPARENT);
        dc.fillPolygon(pts);
    }
}

class CompassDelegate extends WatchUi.BehaviorDelegate {
    private var _controller as ExcursionController;
    private var _view as CompassView;

    function initialize(controller as ExcursionController, view as CompassView) {
        BehaviorDelegate.initialize();
        _controller = controller;
        _view = view;
    }

    function onSelect() as Boolean {
        _view.setInAppMenuOpen(true);
        WatchUi.pushView(
            ParticipantListView.build(_controller),
            new ParticipantListDelegate(_controller),
            WatchUi.SLIDE_UP
        );
        return true;
    }

    function onMenu() as Boolean {
        return onSelect();
    }

    function onBack() as Boolean {
        if (_controller.needsExitPrompt()) {
            _view.setInAppMenuOpen(true);
            WatchUi.pushView(
                ExitConfirmMenu.build(),
                new ExitConfirmDelegate(_controller),
                WatchUi.SLIDE_UP
            );
            return true;
        }
        return false;
    }
}
