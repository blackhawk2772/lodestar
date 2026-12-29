import Toybox.ActivityRecording;
import Toybox.Communications;
import Toybox.Lang;
import Toybox.System;
import Toybox.Time;
import Toybox.Time.Gregorian;
import Toybox.Timer;
import Toybox.WatchUi;

/**
 * Structural port interfaces for ExcursionController and ActivityRecorder.
 */
typedef TransportPort as interface {
    function postJson(
        url as String,
        payload as Dictionary?,
        bearerToken as String?,
        callback as Method(responseCode as Number, data as Dictionary?) as Void
    ) as Void;
};

typedef ClockPort as interface {
    function nowTimerMs() as Number;
    function nowEpochSeconds() as Number;
    function nowUtcIso8601() as String;
};

typedef TimerPort as interface {
    function start(callback as Method() as Void, intervalMs as Number) as Void;
    function stop() as Void;
};

typedef LifecyclePort as interface {
    function requestUpdate() as Void;
    function onStopped() as Void;
    function onExitApp() as Void;
};

typedef SessionPort as interface {
    function isRecording() as Boolean;
    function start() as Boolean;
    function stop() as Boolean;
    function save() as Boolean;
    function discard() as Boolean;
};

typedef SessionFactoryPort as interface {
    function createSession(options as Dictionary) as SessionPort;
};

/**
 * Production Garmin Connect IQ adapters satisfying ExcursionController and
 * ActivityRecorder seams.
 */
class GarminTransportAdapter {
    function postJson(
        url as String,
        payload as Dictionary?,
        bearerToken as String?,
        callback as Method(responseCode as Number, data as Dictionary?) as Void
    ) as Void {
        var headers = {} as Dictionary;
        if (payload != null) {
            headers["Content-Type"] = Communications.REQUEST_CONTENT_TYPE_JSON;
        }
        if (bearerToken != null) {
            headers["Authorization"] = "Bearer " + bearerToken;
        }
        Communications.makeWebRequest(
            url,
            payload,
            {
                :method => Communications.HTTP_REQUEST_METHOD_POST,
                :headers => headers,
                :responseType => Communications.HTTP_RESPONSE_CONTENT_TYPE_JSON,
            },
            callback
        );
    }
}

class GarminClockAdapter {
    function nowTimerMs() as Number {
        return System.getTimer();
    }

    function nowEpochSeconds() as Number {
        return Time.now().value();
    }

    function nowUtcIso8601() as String {
        var info = Gregorian.utcInfo(Time.now(), Time.FORMAT_SHORT);
        return LodestarCore.formatIso8601Utc(
            info.year,
            info.month as Number,
            info.day,
            info.hour,
            info.min,
            info.sec
        );
    }
}

class GarminTimerAdapter {
    private var _timer as Timer.Timer? = null;

    function start(callback as Method() as Void, intervalMs as Number) as Void {
        stop();
        _timer = new Timer.Timer();
        _timer.start(callback, intervalMs, true);
    }

    function stop() as Void {
        if (_timer != null) {
            _timer.stop();
            _timer = null;
        }
    }
}

class GarminLifecycleAdapter {
    private var _onStopSensors as Method() as Void?;

    function initialize(onStopSensors as Method() as Void?) {
        _onStopSensors = onStopSensors;
    }

    function requestUpdate() as Void {
        WatchUi.requestUpdate();
    }

    function onStopped() as Void {
        if (_onStopSensors != null) {
            _onStopSensors.invoke();
        }
    }

    function onExitApp() as Void {
        System.exit();
    }
}

class GarminSessionFactoryAdapter {
    function createSession(options as Dictionary) as SessionPort {
        return ActivityRecording.createSession(options);
    }
}
