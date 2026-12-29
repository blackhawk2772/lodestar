import Toybox.Activity;
import Toybox.Lang;

/**
 * Opt-in, off-by-default strictly local ActivityRecording wrapper (single pause model).
 * Zero GPS tracks are ever sent to or stored on the Lodestar server (ADR 0001).
 */
class ActivityRecorder {
    static const SPORT_HIKING_ID = 0;
    static const SPORT_CYCLING_ID = 1;
    static const SPORT_RUNNING_ID = 2;
    static const SPORT_GENERIC_ID = 3;

    private var _enabled as Boolean;
    private var _sportIndex as Number;
    private var _sessionFactory as SessionFactoryPort;
    private var _session as SessionPort? = null;
    private var _hasData as Boolean = false;

    function initialize(enabled as Boolean, sportIndex as Number, sessionFactory as SessionFactoryPort?) {
        _enabled = enabled;
        _sportIndex = sportIndex;
        _sessionFactory = sessionFactory != null ? sessionFactory : new GarminSessionFactoryAdapter();
    }

    function isRecording() as Boolean {
        return _session != null && _session.isRecording();
    }

    function markDataRecorded() as Void {
        if (isRecording()) {
            _hasData = true;
        }
    }

    function start() as Void {
        if (!_enabled || _session != null) {
            return;
        }
        _session = _sessionFactory.createSession({
            :name => "Lodestar",
            :sport => mapSport(_sportIndex),
        });
        _session.start();
    }

    function needsExitPrompt() as Boolean {
        return _enabled && _session != null && _hasData;
    }

    function autoSaveIfRecording() as Void {
        finishSession(_hasData);
    }

    function save() as Void {
        finishSession(true);
    }

    function discard() as Void {
        finishSession(false);
    }

    private function finishSession(shouldSave as Boolean) as Void {
        if (_session != null) {
            _session.stop();
            if (shouldSave) {
                _session.save();
            } else {
                _session.discard();
            }
        }
        _session = null;
        _hasData = false;
    }

    private function mapSport(sportIndex as Number) as Activity.Sport {
        if (sportIndex == SPORT_CYCLING_ID) { return Activity.SPORT_CYCLING; }
        if (sportIndex == SPORT_RUNNING_ID) { return Activity.SPORT_RUNNING; }
        if (sportIndex == SPORT_GENERIC_ID) { return Activity.SPORT_GENERIC; }
        return Activity.SPORT_HIKING;
    }
}
