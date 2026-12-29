import Toybox.Lang;
import Toybox.WatchUi;

module ExitConfirmMenu {
    function build() as WatchUi.Menu2 {
        var menu = new WatchUi.Menu2({ :title => WatchUi.loadResource(Rez.Strings.ExitConfirmTitle) as String });
        menu.addItem(new WatchUi.MenuItem(WatchUi.loadResource(Rez.Strings.ExitSave) as String, null, :save, {}));
        menu.addItem(new WatchUi.MenuItem(WatchUi.loadResource(Rez.Strings.ExitResume) as String, null, :resume, {}));
        menu.addItem(new WatchUi.MenuItem(WatchUi.loadResource(Rez.Strings.ExitDiscard) as String, null, :discard, {}));
        return menu;
    }
}

class ExitConfirmDelegate extends WatchUi.Menu2InputDelegate {
    private var _controller as ExcursionController;

    function initialize(controller as ExcursionController) {
        Menu2InputDelegate.initialize();
        _controller = controller;
    }

    function onSelect(item as WatchUi.MenuItem) as Void {
        var id = item.getId();
        if (id == :save) {
            _controller.saveRecordingAndExit();
        } else if (id == :discard) {
            _controller.discardRecordingAndExit();
        } else {
            WatchUi.popView(WatchUi.SLIDE_DOWN);
        }
    }
}
