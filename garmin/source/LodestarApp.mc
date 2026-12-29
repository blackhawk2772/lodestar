import Toybox.Application;
import Toybox.Application.Properties;
import Toybox.Lang;
import Toybox.Math;
import Toybox.Position;
import Toybox.Sensor;
import Toybox.WatchUi;

class LodestarApp extends Application.AppBase {
    private var _controller as ExcursionController?;

    function initialize() {
        AppBase.initialize();
    }

    function onStart(state as Dictionary?) as Void {
        startFromProperties();
    }

    function onSettingsChanged() as Void {
        if (_controller != null) {
            _controller.onAppStop();
        } else {
            stopSensors();
        }
        startFromProperties();
        WatchUi.requestUpdate();
    }

    private function startFromProperties() as Void {
        var displayName = Properties.getValue("display_name") as String;
        var joinCode = Properties.getValue("join_code") as String;
        var baseUrl = "https://lodestar-backend.fly.dev";
        var recordActivity = Properties.getValue("record_activity") as Boolean;
        var activitySport = Properties.getValue("activity_sport") as Number;

        var recorder = new ActivityRecorder(recordActivity, activitySport, null);
        var lifecycle = new GarminLifecycleAdapter(method(:stopSensors));
        _controller = new ExcursionController(
            baseUrl,
            displayName,
            joinCode,
            recorder,
            null,
            null,
            null,
            lifecycle
        );
        _controller.start();

        Position.enableLocationEvents(Position.LOCATION_CONTINUOUS, method(:onPosition));
        if (recordActivity) {
            Sensor.setEnabledSensors([Sensor.SENSOR_HEARTRATE]);
        } else {
            Sensor.setEnabledSensors([]);
        }
        Sensor.enableSensorEvents(method(:onSensor));
    }

    function stopSensors() as Void {
        Position.enableLocationEvents(Position.LOCATION_DISABLE, null);
        Sensor.enableSensorEvents(null);
        Sensor.setEnabledSensors([]);
    }

    function onPosition(info as Position.Info) as Void {
        if (_controller == null || info.position == null) {
            return;
        }
        var degs = info.position.toDegrees();
        var alt = info.altitude != null ? info.altitude.toDouble() : null;
        var courseDeg = info.heading != null ? Math.toDegrees(info.heading).toDouble() : null;
        var speedMps = info.speed != null ? info.speed.toDouble() : 0.0d;
        _controller.onPosition(degs[0], degs[1], alt, speedMps, courseDeg);
    }

    function onSensor(info as Sensor.Info) as Void {
        if (_controller != null && info.heading != null) {
            _controller.onHeading(Math.toDegrees(info.heading));
        }
    }

    function getInitialView() as [Views] or [Views, InputDelegates] {
        var view = new CompassView(_controller);
        return [view, new CompassDelegate(_controller, view)];
    }

    function onStop(state as Dictionary?) as Void {
        if (_controller != null) {
            _controller.onAppStop();
        } else {
            stopSensors();
        }
    }
}
