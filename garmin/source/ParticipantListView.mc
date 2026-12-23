import Toybox.Lang;
import Toybox.WatchUi;

module ParticipantListView {
    function build(controller as ExcursionController) as WatchUi.Menu2 {
        var menu = new WatchUi.Menu2({ :title => WatchUi.loadResource(Rez.Strings.ParticipantsTitle) as String });

        // Read-only join code when Host (zero Host moderation controls).
        if (controller.isSelfHost()) {
            menu.addItem(
                new WatchUi.MenuItem(
                    WatchUi.loadResource(Rez.Strings.JoinCodeLabel) as String,
                    controller.getFormattedJoinCode(),
                    :join_code,
                    {}
                )
            );
        }

        if (!controller.isPaused()) {
            var targets = controller.getTargets();
            for (var i = 0; i < targets.size(); i++) {
                var t = targets[i];
                var sub = t.distanceMeters != null ? LodestarCore.formatDistance(t.distanceMeters) : "Locating…";
                if (t.stalenessLabel != null) {
                    sub = t.distanceMeters != null ? (sub + " · " + t.stalenessLabel) : t.stalenessLabel;
                }
                menu.addItem(new WatchUi.MenuItem(t.displayName, sub, t.targetId, {}));
            }
        }

        var pauseLabel = WatchUi.loadResource(
            controller.isPaused() ? Rez.Strings.ResumeSharing : Rez.Strings.PauseSharing
        ) as String;
        menu.addItem(new WatchUi.MenuItem(pauseLabel, null, :toggle_pause, {}));
        menu.addItem(
            new WatchUi.MenuItem(
                WatchUi.loadResource(Rez.Strings.LeaveExcursion) as String,
                null,
                :leave,
                {}
            )
        );
        return menu;
    }
}

class ParticipantListDelegate extends WatchUi.Menu2InputDelegate {
    private var _controller as ExcursionController;

    function initialize(controller as ExcursionController) {
        Menu2InputDelegate.initialize();
        _controller = controller;
    }

    function onSelect(item as WatchUi.MenuItem) as Void {
        var id = item.getId();
        if (id == :join_code) {
            return;
        }
        if (id == :toggle_pause) {
            _controller.togglePause();
            WatchUi.popView(WatchUi.SLIDE_DOWN);
            return;
        }
        if (id == :leave) {
            _controller.leaveExcursion();
            return;
        }
        if (id instanceof String) {
            _controller.selectTarget(id);
            WatchUi.popView(WatchUi.SLIDE_DOWN);
        }
    }
}
