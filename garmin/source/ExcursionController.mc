import Toybox.Lang;

/**
 * Deep coordinator owning Garmin onboarding (blank join_code = Create as Host;
 * populated = Join), adaptive 12s/45s HTTP sync loop with since_revision
 * and unchanged short-circuiting, real UTC timestamps and staleness evaluation,
 * strict reciprocity on pause, clean 204/-400 leave (stopping sensors + auto-saving),
 * 404 Excursion ended / 401 termination, and nearest-Target focus-lock.
 * Never logs or persists coordinates or session_token values.
 */
class ExcursionController {
    private var _baseUrl as String;
    private var _displayName as String;
    private var _joinCodeSetting as String?;
    private var _recorder as ActivityRecorder;
    private var _transport as TransportPort;
    private var _clock as ClockPort;
    private var _timer as TimerPort;
    private var _lifecycle as LifecyclePort;

    private var _excursionId as String? = null;
    private var _participantId as String? = null;
    private var _sessionToken as String? = null;
    private var _joinCode as String? = null;
    private var _revision as Number? = null;
    private var _isPaused as Boolean = false;
    private var _excursionEnded as Boolean = false;
    private var _isSelfHost as Boolean = false;
    private var _statusText as String = "Connecting…";

    private var _participants as Array<Dictionary> = [];
    private var _positions as Dictionary = {};
    private var _selfLat as Double? = null;
    private var _selfLng as Double? = null;
    private var _selfAlt as Double? = null;
    private var _selfSpeedMps as Double = 0.0d;
    private var _gpsCourseDeg as Double? = null;
    private var _magHeadingDeg as Double = 0.0d;
    private var _hasMagHeading as Boolean = false;
    private var _lastSentSample as LodestarCore.PositionSample? = null;
    private var _pendingSentSample as LodestarCore.PositionSample? = null;
    private var _lastGoodQualityMs as Number? = null;
    private var _lastAcceptedPosMs as Number? = null;
    private var _consecutiveTeleportRejections as Number = 0;

    private var _focusedTargetId as String? = null;
    private var _hasExplicitFocus as Boolean = false;
    private var _isBackgrounded as Boolean = false;
    private var _syncInFlight as Boolean = false;
    private var _syncQueued as Boolean = false;

    function initialize(
        baseUrl as String,
        displayName as String,
        joinCodeSetting as String?,
        recorder as ActivityRecorder,
        transport as TransportPort?,
        clock as ClockPort?,
        timer as TimerPort?,
        lifecycle as LifecyclePort?
    ) {
        _baseUrl = baseUrl;
        _displayName = displayName;
        _joinCodeSetting = joinCodeSetting;
        _recorder = recorder;
        _transport = transport != null ? transport : new GarminTransportAdapter();
        _clock = clock != null ? clock : new GarminClockAdapter();
        _timer = timer != null ? timer : new GarminTimerAdapter();
        _lifecycle = lifecycle != null ? lifecycle : new GarminLifecycleAdapter(null);
    }

    function start() as Void {
        var cleanName = LodestarCore.normalizeDisplayName(_displayName);
        if (cleanName == null) {
            _statusText = "Set display name";
            _lifecycle.requestUpdate();
            return;
        }
        var rawCode = _joinCodeSetting;
        if (rawCode == null || rawCode.length() == 0) {
            createExcursion(cleanName);
        } else {
            var norm = LodestarCore.normalizeJoinCode(rawCode);
            if (norm == null) {
                _statusText = "Invalid join code";
                _lifecycle.requestUpdate();
                return;
            }
            joinExcursion(norm, cleanName);
        }
    }

    function setBackgrounded(bg as Boolean) as Void {
        if (_isBackgrounded == bg) {
            return;
        }
        _isBackgrounded = bg;
        scheduleNextPoll();
    }

    function isBackgrounded() as Boolean {
        return _isBackgrounded;
    }

    function onHeading(magHeadingDeg as Double) as Void {
        _magHeadingDeg = LodestarCore.normalizeDegrees360(magHeadingDeg);
        _hasMagHeading = true;
        _lifecycle.requestUpdate();
    }

    function onPositionWithQuality(
        lat as Double,
        lng as Double,
        alt as Double?,
        speedMps as Double,
        courseDeg as Double?,
        quality as Number?
    ) as Void {
        var nowMs = _clock.nowTimerMs();
        if (!LodestarCore.shouldAcceptQuality(quality, nowMs, _lastGoodQualityMs)) {
            return;
        }
        var accepted = acceptPosition(lat, lng, alt, speedMps, courseDeg, nowMs);
        if (accepted && quality != null && quality >= LodestarCore.QUALITY_USABLE) {
            _lastGoodQualityMs = nowMs;
        }
    }

    function onPosition(lat as Double, lng as Double, alt as Double?, speedMps as Double, courseDeg as Double?) as Void {
        acceptPosition(lat, lng, alt, speedMps, courseDeg, _clock.nowTimerMs());
    }

    private function acceptPosition(
        lat as Double,
        lng as Double,
        alt as Double?,
        speedMps as Double,
        courseDeg as Double?,
        nowMs as Number
    ) as Boolean {
        if (_selfLat != null && _selfLng != null && _lastAcceptedPosMs != null) {
            if (LodestarCore.isTeleportOutlier(_selfLat, _selfLng, _lastAcceptedPosMs, lat, lng, nowMs)) {
                _consecutiveTeleportRejections += 1;
                if (_consecutiveTeleportRejections < LodestarCore.MAX_CONSECUTIVE_TELEPORT_REJECTIONS) {
                    return false;
                }
            }
        }
        _consecutiveTeleportRejections = 0;
        _lastAcceptedPosMs = nowMs;
        _selfLat = lat;
        _selfLng = lng;
        _selfAlt = alt;
        _selfSpeedMps = speedMps;
        if (courseDeg != null) {
            _gpsCourseDeg = LodestarCore.normalizeDegrees360(courseDeg);
            if (!_hasMagHeading) {
                _magHeadingDeg = _gpsCourseDeg;
            }
        } else {
            _gpsCourseDeg = null;
        }
        _recorder.markDataRecorded();
        _lifecycle.requestUpdate();
        return true;
    }

    function isPaused() as Boolean { return _isPaused; }
    function isExcursionEnded() as Boolean { return _excursionEnded; }
    function isSelfHost() as Boolean { return _isSelfHost; }
    function isRecording() as Boolean { return _recorder.isRecording(); }
    function needsExitPrompt() as Boolean { return _recorder.needsExitPrompt(); }
    function getStatusText() as String { return _statusText; }
    function getFormattedJoinCode() as String { return LodestarCore.formatJoinCode(_joinCode); }

    function saveRecordingAndExit() as Void {
        stopPolling();
        _lifecycle.onStopped();
        _recorder.save();
        _lifecycle.onExitApp();
    }

    function discardRecordingAndExit() as Void {
        stopPolling();
        _lifecycle.onStopped();
        _recorder.discard();
        _lifecycle.onExitApp();
    }

    function onAppStop() as Void {
        stopPolling();
        _lifecycle.onStopped();
        _recorder.autoSaveIfRecording();
    }

    function togglePause() as Void {
        if (_excursionId == null) {
            return;
        }
        _isPaused = !_isPaused;
        if (_isPaused) {
            _positions = {};
            _focusedTargetId = null;
            _hasExplicitFocus = false;
        }
        _lifecycle.requestUpdate();
        if (_syncInFlight) {
            _syncQueued = true;
        } else {
            syncNow();
        }
    }

    function selectTarget(targetId as String) as Void {
        if (_isPaused) {
            return;
        }
        _focusedTargetId = targetId;
        _hasExplicitFocus = true;
        _lifecycle.requestUpdate();
    }

    function leaveExcursion() as Void {
        stopPolling();
        _lifecycle.onStopped();
        _recorder.autoSaveIfRecording();
        var excId = _excursionId;
        var token = _sessionToken;
        clearState(false, "Left Excursion");
        _lifecycle.requestUpdate();
        if (excId != null && token != null) {
            _transport.postJson(
                _baseUrl + "/v1/excursions/" + excId + "/leave",
                null,
                token,
                method(:onLeaveResponse)
            );
        } else {
            _lifecycle.onExitApp();
        }
    }

    function onLeaveResponse(responseCode as Number, data as Dictionary?) as Void {
        // 204 No Content, 200 OK, and Garmin's empty-body code (-400) are clean success.
        // Exit unconditionally after local cleanup so the watch app never hangs open.
        if (responseCode == 204 || responseCode == 200 || responseCode == -400) {
            _lifecycle.onExitApp();
            return;
        }
        _lifecycle.onExitApp();
    }

    function getTargets() as Array<LodestarCore.TargetView> {
        if (_isPaused || _participantId == null) {
            return [];
        }
        var heading = LodestarCore.selectHybridHeadingDeg(_magHeadingDeg, _gpsCourseDeg, _selfSpeedMps);
        var nowEpoch = _clock.nowEpochSeconds();
        var out = [] as Array<LodestarCore.TargetView>;
        for (var i = 0; i < _participants.size(); i++) {
            var p = _participants[i] as Dictionary;
            var pid = p["participant_id"] as String;
            if (pid.equals(_participantId)) {
                continue;
            }
            var pos = _positions[pid] as Dictionary?;
            var dist = null;
            var relBearing = null;
            var elevDelta = null;
            var staleFlag = false;
            var staleText = null;
            if (pos != null) {
                if (_selfLat != null && _selfLng != null) {
                    var tLat = pos["lat"] as Double;
                    var tLng = pos["lng"] as Double;
                    dist = LodestarCore.distanceMeters(_selfLat, _selfLng, tLat, tLng);
                    var b = LodestarCore.bearingDegrees(_selfLat, _selfLng, tLat, tLng);
                    relBearing = LodestarCore.relativeBearingDegrees(b, heading);
                    var tAlt = pos["alt_m"] as Double?;
                    if (tAlt != null && _selfAlt != null) {
                        elevDelta = tAlt - _selfAlt;
                    }
                }
                var receivedSec = LodestarCore.parseIso8601UtcEpochSeconds(pos["server_received_at"] as String?);
                if (receivedSec != null) {
                    var ageSeconds = nowEpoch - receivedSec;
                    if (ageSeconds < 0) {
                        ageSeconds = 0;
                    }
                    staleFlag = LodestarCore.isStale(ageSeconds);
                    staleText = LodestarCore.stalenessLabel(ageSeconds);
                }
            }
            out.add(new LodestarCore.TargetView(
                pid,
                p["display_name"] as String,
                dist,
                relBearing,
                elevDelta,
                staleFlag,
                staleText
            ));
        }
        return out;
    }

    function getFocusedTarget() as LodestarCore.TargetView? {
        var targets = getTargets();
        if (targets.size() == 0) {
            _focusedTargetId = null;
            _hasExplicitFocus = false;
            return null;
        }
        if (_hasExplicitFocus && _focusedTargetId != null) {
            for (var i = 0; i < targets.size(); i++) {
                var t = targets[i];
                if (t.targetId.equals(_focusedTargetId)) {
                    return t;
                }
            }
            _hasExplicitFocus = false;
        }
        var best = targets[0];
        var bestDist = best.distanceMeters;
        for (var j = 1; j < targets.size(); j++) {
            var cand = targets[j];
            var candDist = cand.distanceMeters;
            if (candDist != null && (bestDist == null || candDist < bestDist)) {
                best = cand;
                bestDist = candDist;
            }
        }
        _focusedTargetId = best.targetId;
        return best;
    }

    private function createExcursion(displayName as String) as Void {
        _transport.postJson(
            _baseUrl + "/v1/excursions",
            { "display_name" => displayName },
            null,
            method(:onCreateResponse)
        );
    }

    private function joinExcursion(joinCode as String, displayName as String) as Void {
        _transport.postJson(
            _baseUrl + "/v1/excursions/join",
            { "join_code" => joinCode, "display_name" => displayName },
            null,
            method(:onJoinResponse)
        );
    }

    function onCreateResponse(responseCode as Number, data as Dictionary?) as Void {
        if ((responseCode == 200 || responseCode == 201) && data != null) {
            activateExcursion(data);
        } else {
            _statusText = "Create failed (" + responseCode.toString() + ")";
            _lifecycle.requestUpdate();
        }
    }

    function onJoinResponse(responseCode as Number, data as Dictionary?) as Void {
        if (responseCode == 200 && data != null) {
            activateExcursion(data);
        } else {
            _statusText = "Join failed (" + responseCode.toString() + ")";
            _lifecycle.requestUpdate();
        }
    }

    private function activateExcursion(data as Dictionary) as Void {
        _excursionId = data["excursion_id"] as String;
        _participantId = data["participant_id"] as String;
        _sessionToken = data["session_token"] as String;
        if (data["join_code"] != null) {
            _joinCode = data["join_code"] as String;
        }
        _revision = null;
        _excursionEnded = false;
        _isPaused = false;
        _recorder.start();
        syncNow();
        scheduleNextPoll();
    }

    function syncNow() as Void {
        if (_excursionId == null || _sessionToken == null || _syncInFlight) {
            return;
        }
        _syncInFlight = true;
        var payload = {
            "v" => 1,
            "is_paused" => _isPaused,
        } as Dictionary;
        if (_revision != null) {
            payload["since_revision"] = _revision;
        }
        var nowMs = _clock.nowTimerMs();
        _pendingSentSample = null;
        if (!_isPaused && _selfLat != null && _selfLng != null) {
            var sample = new LodestarCore.PositionSample(_selfLat, _selfLng, nowMs);
            if (LodestarCore.shouldAttachPosition(_lastSentSample, sample)) {
                var pos = {
                    "lat" => _selfLat,
                    "lng" => _selfLng,
                    "recorded_at" => _clock.nowUtcIso8601(),
                } as Dictionary;
                if (_selfAlt != null) {
                    pos["alt_m"] = _selfAlt;
                }
                if (_gpsCourseDeg != null) {
                    pos["heading_deg"] = LodestarCore.normalizeDegrees360(_gpsCourseDeg);
                }
                payload["position"] = pos;
                _pendingSentSample = sample;
            }
        }
        _transport.postJson(
            _baseUrl + "/v1/excursions/" + _excursionId + "/sync",
            payload,
            _sessionToken,
            method(:onSyncResponse)
        );
    }

    function onSyncResponse(responseCode as Number, data as Dictionary?) as Void {
        _syncInFlight = false;
        if (responseCode == 404) {
            stopPolling();
            _lifecycle.onStopped();
            _recorder.autoSaveIfRecording();
            clearState(true, "Excursion ended");
            _lifecycle.requestUpdate();
            return;
        }
        if (responseCode == 401) {
            stopPolling();
            _lifecycle.onStopped();
            _recorder.autoSaveIfRecording();
            clearState(false, "Unauthorized — rejoin");
            _lifecycle.requestUpdate();
            return;
        }
        if (responseCode != 200 || data == null) {
            _pendingSentSample = null;
            _statusText = "Reconnecting…";
            _lifecycle.requestUpdate();
            return;
        }
        if (_pendingSentSample != null) {
            _lastSentSample = _pendingSentSample;
            _pendingSentSample = null;
        }
        _revision = data["revision"] as Number;
        if (data["unchanged"] == true) {
            _lifecycle.requestUpdate();
            flushQueuedSync();
            return;
        }
        if (data["join_code"] != null) {
            _joinCode = data["join_code"] as String;
        }
        if (data["participants"] != null) {
            _participants = data["participants"] as Array<Dictionary>;
            _isSelfHost = false;
            for (var i = 0; i < _participants.size(); i++) {
                var p = _participants[i];
                if ((p["participant_id"] as String).equals(_participantId) && p["is_host"] == true) {
                    _isSelfHost = true;
                }
            }
        }
        if (_isPaused) {
            _positions = {};
        } else if (data["positions"] != null) {
            var nextPos = {};
            var list = data["positions"] as Array<Dictionary>;
            for (var j = 0; j < list.size(); j++) {
                var entry = list[j];
                nextPos[entry["target_id"] as String] = entry;
            }
            _positions = nextPos;
        }
        _statusText = "";
        _lifecycle.requestUpdate();
        flushQueuedSync();
    }

    private function flushQueuedSync() as Void {
        if (_syncQueued && _excursionId != null && !_excursionEnded) {
            _syncQueued = false;
            syncNow();
        }
    }

    function scheduleNextPoll() as Void {
        stopPolling();
        if (_excursionId == null || _excursionEnded) {
            return;
        }
        var interval = _isBackgrounded
            ? LodestarCore.BACKGROUND_POLL_INTERVAL_MS
            : LodestarCore.ACTIVE_POLL_INTERVAL_MS;
        _timer.start(method(:onPollTick), interval);
    }

    function onPollTick() as Void {
        syncNow();
    }

    function stopPolling() as Void {
        _timer.stop();
    }

    private function clearState(ended as Boolean, status as String) as Void {
        _excursionId = null;
        _participantId = null;
        _sessionToken = null;
        _joinCode = null;
        _revision = null;
        _isPaused = false;
        _isSelfHost = false;
        _excursionEnded = ended;
        _statusText = status;
        _participants = [];
        _positions = {};
        _focusedTargetId = null;
        _hasExplicitFocus = false;
        _gpsCourseDeg = null;
        _magHeadingDeg = 0.0d;
        _hasMagHeading = false;
        _lastSentSample = null;
        _pendingSentSample = null;
        _lastGoodQualityMs = null;
        _lastAcceptedPosMs = null;
        _consecutiveTeleportRejections = 0;
        _syncInFlight = false;
        _syncQueued = false;
    }
}
