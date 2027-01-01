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

        enableBestLocationEvents();
        if (recordActivity) {
            Sensor.setEnabledSensors([Sensor.SENSOR_HEARTRATE]);
        }
        Sensor.enableSensorEvents(method(:onSensor));
    }

    private function enableBestLocationEvents() as Void {
        if (Position has :hasConfigurationSupport) {
            var options = {
                :acquisitionType => Position.LOCATION_CONTINUOUS,
            };
            if ((Position has :CONFIGURATION_SAT_IQ) &&
                Position.hasConfigurationSupport(Position.CONFIGURATION_SAT_IQ)) {
                options[:configuration] = Position.CONFIGURATION_SAT_IQ;
                Position.enableLocationEvents(options, method(:onPosition));
                return;
            }
            if ((Position has :CONFIGURATION_GPS_GLONASS_GALILEO_BEIDOU_L1_L5) &&
                Position.hasConfigurationSupport(Position.CONFIGURATION_GPS_GLONASS_GALILEO_BEIDOU_L1_L5)) {
                options[:configuration] = Position.CONFIGURATION_GPS_GLONASS_GALILEO_BEIDOU_L1_L5;
                Position.enableLocationEvents(options, method(:onPosition));
                return;
            }
            if ((Position has :CONFIGURATION_GPS_GLONASS_GALILEO_BEIDOU_L1) &&
                Position.hasConfigurationSupport(Position.CONFIGURATION_GPS_GLONASS_GALILEO_BEIDOU_L1)) {
                options[:configuration] = Position.CONFIGURATION_GPS_GLONASS_GALILEO_BEIDOU_L1;
                Position.enableLocationEvents(options, method(:onPosition));
                return;
            }
        }
        Position.enableLocationEvents(Position.LOCATION_CONTINUOUS, method(:onPosition));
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
        if (degs.size() < 2) {
            return;
        }
        var lat = degs[0].toDouble();
        var lng = degs[1].toDouble();
        if (lat < -90.0d || lat > 90.0d || lng < -180.0d || lng > 180.0d) {
            return;
        }
        var alt = null;
        if (info.altitude != null) {
            var a = info.altitude.toDouble();
            if (a >= -1000.0d && a <= 20000.0d) {
                alt = a;
            }
        }
        var courseDeg = info.heading != null
            ? LodestarCore.normalizeDegrees360(Math.toDegrees(info.heading).toDouble())
            : null;
        var speedMps = (info.speed != null && info.speed > 0) ? info.speed.toDouble() : 0.0d;
        _controller.onPositionWithQuality(lat, lng, alt, speedMps, courseDeg, info.accuracy as Number?);
    }

    function onSensor(info as Sensor.Info) as Void {
        if (_controller != null && info.heading != null) {
            _controller.onHeading(LodestarCore.normalizeDegrees360(Math.toDegrees(info.heading).toDouble()));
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
