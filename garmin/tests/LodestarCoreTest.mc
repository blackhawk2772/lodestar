import Toybox.Lang;
import Toybox.Test;

class FakeTransport {
    var requests as Array<Dictionary> = [];

    function postJson(
        url as String,
        payload as Dictionary?,
        bearerToken as String?,
        callback as Method(responseCode as Number, data as Dictionary?) as Void
    ) as Void {
        requests.add({
            "url" => url,
            "payload" => payload,
            "bearer" => bearerToken,
            "callback" => callback,
        });
    }

    function last() as Dictionary {
        return requests[requests.size() - 1];
    }

    function respondLast(code as Number, data as Dictionary?) as Void {
        var req = last();
        var cb = req["callback"] as Method(responseCode as Number, data as Dictionary?) as Void;
        cb.invoke(code, data);
    }
}

class FakeClock {
    var timerMs as Number = 1000;
    var epochSeconds as Number = 1798020000; // 2026-12-23T10:00:00Z
    var utcIso as String = "2026-12-23T10:00:00Z";

    function nowTimerMs() as Number { return timerMs; }
    function nowEpochSeconds() as Number { return epochSeconds; }
    function nowUtcIso8601() as String { return utcIso; }
}

class FakeTimer {
    var lastIntervalMs as Number? = null;
    var running as Boolean = false;
    var startCount as Number = 0;
    var stopCount as Number = 0;

    function start(callback as Method() as Void, intervalMs as Number) as Void {
        lastIntervalMs = intervalMs;
        running = true;
        startCount++;
    }

    function stop() as Void {
        running = false;
        stopCount++;
    }
}

class FakeLifecycle {
    var updateCount as Number = 0;
    var stoppedCount as Number = 0;
    var exitCount as Number = 0;

    function requestUpdate() as Void { updateCount++; }
    function onStopped() as Void { stoppedCount++; }
    function onExitApp() as Void { exitCount++; }
}

class FakeSession {
    var recording as Boolean = false;
    var saveCount as Number = 0;
    var discardCount as Number = 0;
    var stopCount as Number = 0;

    function start() as Boolean { recording = true; return true; }
    function isRecording() as Boolean { return recording; }
    function stop() as Boolean {
        recording = false;
        stopCount++;
        return true;
    }
    function save() as Boolean { saveCount++; return true; }
    function discard() as Boolean { discardCount++; return true; }
}

class FakeSessionFactory {
    var lastSession as FakeSession? = null;
    var lastOptions as Dictionary? = null;

    function createSession(options as Dictionary) as SessionPort {
        lastOptions = options;
        lastSession = new FakeSession();
        return lastSession;
    }
}

(:test)
function testNormalizeDisplayNameAndJoinCode(logger as Test.Logger) as Boolean {
    Test.assertEqual("Alex", LodestarCore.normalizeDisplayName("  Alex\t"));
    Test.assert(LodestarCore.normalizeDisplayName("   ") == null);
    Test.assert(LodestarCore.normalizeDisplayName("") == null);
    Test.assertEqual("12345678901234567890123456789012", LodestarCore.normalizeDisplayName("12345678901234567890123456789012"));
    Test.assert(LodestarCore.normalizeDisplayName("123456789012345678901234567890123") == null);

    Test.assertEqual("K7M01X", LodestarCore.normalizeJoinCode("k7m-olx"));
    Test.assertEqual("K7M-01X", LodestarCore.formatJoinCode("k7m-olx"));
    Test.assert(LodestarCore.normalizeJoinCode("ab-12") == null);
    Test.assert(LodestarCore.normalizeJoinCode("K7M9PU") == null);
    return true;
}

(:test)
function testBearingDistanceLabelsAndUtc(logger as Test.Logger) as Boolean {
    var b = LodestarCore.bearingDegrees(37.7749d, -122.4194d, 37.7759d, -122.4194d);
    var d = LodestarCore.distanceMeters(37.7749d, -122.4194d, 37.7759d, -122.4194d);
    Test.assert(b < 0.5d || b > 359.5d);
    Test.assert(d > 110.0d && d < 112.5d);
    Test.assertEqual("Nearby", LodestarCore.formatDistance(-5.0d));
    Test.assertEqual("Nearby", LodestarCore.formatDistance(0.0d));
    Test.assertEqual("Nearby", LodestarCore.formatDistance(4.2d));
    Test.assertEqual("Nearby", LodestarCore.formatDistance(9.9d));
    Test.assertEqual("10 m", LodestarCore.formatDistance(10.0d));
    Test.assertEqual("10 m", LodestarCore.formatDistance(12.4d));
    Test.assertEqual("15 m", LodestarCore.formatDistance(12.5d));
    Test.assertEqual("40 m", LodestarCore.formatDistance(42.4d));
    Test.assertEqual("100 m", LodestarCore.formatDistance(97.5d));
    Test.assertEqual("100 m", LodestarCore.formatDistance(100.0d));
    Test.assertEqual("110 m", LodestarCore.formatDistance(111.19d));
    Test.assertEqual("120 m", LodestarCore.formatDistance(116.0d));
    Test.assertEqual("990 m", LodestarCore.formatDistance(994.9d));
    Test.assertEqual("1.0 km", LodestarCore.formatDistance(995.0d));
    Test.assertEqual("1.0 km", LodestarCore.formatDistance(1000.0d));
    Test.assertEqual("1.1 km", LodestarCore.formatDistance(1111.95d));
    Test.assertEqual("1.3 km", LodestarCore.formatDistance(1260.0d));
    Test.assertEqual("2.0 km", LodestarCore.formatDistance(2000.0d));
    Test.assertEqual("+25 m", LodestarCore.formatElevationDelta(25.0d));
    Test.assertEqual("-12 m", LodestarCore.formatElevationDelta(-12.0d));
    Test.assertEqual("-13 m", LodestarCore.formatElevationDelta(-12.6d));

    Test.assertEqual(-90.0d, LodestarCore.relativeBearingDegrees(0.0d, 90.0d));
    Test.assertEqual(-20.0d, LodestarCore.relativeBearingDegrees(350.0d, 10.0d));
    Test.assertEqual(20.0d, LodestarCore.relativeBearingDegrees(10.0d, 350.0d));

    Test.assertEqual("2026-12-23T10:00:00Z", LodestarCore.formatIso8601Utc(2026, 12, 23, 10, 0, 0));
    var epoch = LodestarCore.parseIso8601UtcEpochSeconds("2026-12-23T10:00:00Z");
    var earlier = LodestarCore.parseIso8601UtcEpochSeconds("2026-12-23T09:57:00Z");
    Test.assert(epoch != null && earlier != null);
    Test.assertEqual(180, epoch - earlier);
    Test.assert(LodestarCore.parseIso8601UtcEpochSeconds("not-a-date") == null);
    return true;
}

(:test)
function testHybridHeadingStalenessAndAttachGate(logger as Test.Logger) as Boolean {
    Test.assertEqual(120.0d, LodestarCore.selectHybridHeadingDeg(120.0d, 270.0d, 1.38d));
    Test.assertEqual(270.0d, LodestarCore.selectHybridHeadingDeg(120.0d, 270.0d, 1.39d));
    Test.assertEqual(false, LodestarCore.isStale(59));
    Test.assertEqual(true, LodestarCore.isStale(60));
    Test.assert(LodestarCore.stalenessLabel(59) == null);
    Test.assertEqual("3m ago", LodestarCore.stalenessLabel(180));
    Test.assertEqual("1h ago", LodestarCore.stalenessLabel(3600));

    var s0 = new LodestarCore.PositionSample(37.7749d, -122.4194d, 1000);
    var sSmall = new LodestarCore.PositionSample(37.774905d, -122.4194d, 13000);
    var sMove = new LodestarCore.PositionSample(37.775d, -122.4194d, 15000);
    var sBeat = new LodestarCore.PositionSample(37.774905d, -122.4194d, 31000);
    Test.assertEqual(true, LodestarCore.shouldAttachPosition(null, s0));
    Test.assertEqual(false, LodestarCore.shouldAttachPosition(s0, sSmall));
    Test.assertEqual(true, LodestarCore.shouldAttachPosition(s0, sMove));
    Test.assertEqual(true, LodestarCore.shouldAttachPosition(s0, sBeat));
    return true;
}

(:test)
function testActivityRecorderLifecycle(logger as Test.Logger) as Boolean {
    var factory = new FakeSessionFactory();
    var disabled = new ActivityRecorder(false, 0, factory);
    disabled.start();
    Test.assertEqual(false, disabled.isRecording());
    Test.assertEqual(false, disabled.needsExitPrompt());

    var rec = new ActivityRecorder(true, 1, factory);
    rec.start();
    Test.assertEqual(true, rec.isRecording());
    Test.assertEqual(false, rec.needsExitPrompt());
    rec.markDataRecorded();
    Test.assertEqual(true, rec.needsExitPrompt());

    rec.discard();
    Test.assertEqual(1, factory.lastSession.discardCount);
    Test.assertEqual(false, rec.isRecording());

    rec.start();
    rec.markDataRecorded();
    rec.save();
    Test.assertEqual(1, factory.lastSession.saveCount);

    rec.start();
    rec.markDataRecorded();
    rec.autoSaveIfRecording();
    Test.assertEqual(1, factory.lastSession.saveCount);
    return true;
}

(:test)
function testControllerPublicFlowStalenessFocusLeaveAnd404(logger as Test.Logger) as Boolean {
    var transport = new FakeTransport();
    var clock = new FakeClock();
    var timer = new FakeTimer();
    var lifecycle = new FakeLifecycle();
    var factory = new FakeSessionFactory();
    var recorder = new ActivityRecorder(true, 0, factory);

    var ctrl = new ExcursionController(
        "http://127.0.0.1:8080",
        " Alex ",
        "",
        recorder,
        transport,
        clock,
        timer,
        lifecycle
    );
    ctrl.start();
    Test.assertEqual(1, transport.requests.size());
    Test.assertEqual("http://127.0.0.1:8080/v1/excursions", transport.last()["url"]);

    transport.respondLast(201, {
        "excursion_id" => "exc-1",
        "participant_id" => "p-self",
        "join_code" => "K7M9PX",
        "session_token" => "tok-1",
    });
    Test.assertEqual(true, timer.running);
    Test.assertEqual(5000, timer.lastIntervalMs);
    Test.assertEqual(true, recorder.isRecording());
    transport.respondLast(200, { "revision" => 1, "unchanged" => true });

    // Position update + real UTC recorded_at
    clock.timerMs = 2000;
    clock.utcIso = "2026-12-23T10:00:00Z";
    clock.epochSeconds = LodestarCore.parseIso8601UtcEpochSeconds("2026-12-23T10:00:00Z") as Number;
    ctrl.onPosition(37.7749d, -122.4194d, 100.0d, 0.0d, null);
    ctrl.syncNow();
    var syncPayload = transport.last()["payload"] as Dictionary;
    var sentPos = syncPayload["position"] as Dictionary;
    Test.assertEqual("2026-12-23T10:00:00Z", sentPos["recorded_at"]);

    transport.respondLast(200, {
        "revision" => 2,
        "unchanged" => false,
        "join_code" => "K7M9PX",
        "participants" => [
            { "participant_id" => "p-self", "display_name" => "Alex", "is_host" => true },
            { "participant_id" => "p-far", "display_name" => "Far", "is_host" => false },
            { "participant_id" => "p-near", "display_name" => "Near", "is_host" => false },
        ],
        "positions" => [
            { "target_id" => "p-far", "lat" => 37.7849, "lng" => -122.4194, "server_received_at" => "2026-12-23T10:00:00Z" },
            { "target_id" => "p-near", "lat" => 37.7759, "lng" => -122.4194, "server_received_at" => "2026-12-23T09:57:00Z" },
        ],
    });
    Test.assertEqual(2, ctrl.getTargets().size());
    Test.assertEqual(true, ctrl.isSelfHost());
    var focused = ctrl.getFocusedTarget() as LodestarCore.TargetView;
    Test.assertEqual("p-near", focused.targetId);
    Test.assertEqual(true, focused.isStale);
    Test.assertEqual("3m ago", focused.stalenessLabel);

    // Unchanged response preserves roster & positions
    ctrl.syncNow();
    transport.respondLast(200, { "revision" => 2, "unchanged" => true });
    Test.assertEqual(2, ctrl.getTargets().size());

    // Sticky focus selection survives auto-nearest
    ctrl.selectTarget("p-far");
    Test.assertEqual("p-far", (ctrl.getFocusedTarget() as LodestarCore.TargetView).targetId);

    // Background cadence switch
    ctrl.setBackgrounded(true);
    Test.assertEqual(30000, timer.lastIntervalMs);
    ctrl.setBackgrounded(false);
    Test.assertEqual(5000, timer.lastIntervalMs);

    // Reciprocity pause hides targets and never pauses local recording
    ctrl.togglePause();
    Test.assertEqual(0, ctrl.getTargets().size());
    Test.assertEqual(true, recorder.isRecording());
    ctrl.togglePause();

    // Leave stops sensors, auto-saves recording, calls POST /leave, exits on -400
    ctrl.leaveExcursion();
    Test.assertEqual(1, lifecycle.stoppedCount);
    Test.assertEqual(1, factory.lastSession.saveCount);
    Test.assertEqual("http://127.0.0.1:8080/v1/excursions/exc-1/leave", transport.last()["url"]);
    transport.respondLast(-400, null);
    Test.assertEqual(1, lifecycle.exitCount);

    // 404 ends Excursion cleanly and stops sensors
    var ctrl2 = new ExcursionController(
        "http://127.0.0.1:8080",
        "Alex",
        "K7M-9PX",
        new ActivityRecorder(false, 0, factory),
        transport,
        clock,
        timer,
        lifecycle
    );
    ctrl2.start();
    transport.respondLast(200, {
        "excursion_id" => "exc-2",
        "participant_id" => "p-2",
        "session_token" => "tok-2",
    });
    transport.respondLast(404, { "error" => "excursion_not_found" });
    Test.assertEqual(true, ctrl2.isExcursionEnded());
    Test.assertEqual(2, lifecycle.stoppedCount);
    Test.assertEqual(false, timer.running);

    // Controller-level exit/stop helpers (no getRecorder() message chain)
    var ctrl3 = new ExcursionController(
        "http://127.0.0.1:8080",
        "Alex",
        "",
        new ActivityRecorder(true, ActivityRecorder.SPORT_CYCLING_ID, factory),
        transport,
        clock,
        timer,
        lifecycle
    );
    ctrl3.start();
    transport.respondLast(201, {
        "excursion_id" => "exc-3",
        "participant_id" => "p-3",
        "join_code" => "K7M9PX",
        "session_token" => "tok-3",
    });
    ctrl3.onPosition(37.7749d, -122.4194d, 100.0d, 0.0d, null);
    Test.assertEqual(true, ctrl3.needsExitPrompt());
    ctrl3.onAppStop();
    Test.assertEqual(1, factory.lastSession.saveCount);
    return true;
}

(:test)
function testGarminHeadingNormalizationRetryOnFailureAndFallbackHeading(logger as Test.Logger) as Boolean {
    var transport = new FakeTransport();
    var clock = new FakeClock();
    var timer = new FakeTimer();
    var lifecycle = new FakeLifecycle();
    var factory = new FakeSessionFactory();

    var ctrl = new ExcursionController(
        "http://127.0.0.1:8080",
        "Alex",
        "",
        new ActivityRecorder(false, 0, factory),
        transport,
        clock,
        timer,
        lifecycle
    );
    ctrl.start();
    transport.respondLast(201, {
        "excursion_id" => "exc-h",
        "participant_id" => "p-self",
        "join_code" => "K7M9PX",
        "session_token" => "tok-h",
    });
    transport.respondLast(200, { "revision" => 1, "unchanged" => true });

    // 1. Negative GPS course (-90° West) normalizes to 270° in sync payload.
    clock.timerMs = 2000;
    ctrl.onPosition(37.7749d, -122.4194d, 100.0d, 0.0d, -90.0d);
    ctrl.syncNow();
    var payload1 = transport.last()["payload"] as Dictionary;
    var pos1 = payload1["position"] as Dictionary;
    Test.assertEqual(270.0d, pos1["heading_deg"]);

    // 2. Failed sync response (400 / network error) must NOT commit _lastSentSample.
    transport.respondLast(400, { "error" => "invalid_position" });
    clock.timerMs = 5000;
    ctrl.syncNow();
    var payloadRetry = transport.last()["payload"] as Dictionary;
    Test.assert(payloadRetry["position"] != null);

    // Network error (-104) also keeps _lastSentSample uncommitted.
    transport.respondLast(-104, null);
    clock.timerMs = 6000;
    ctrl.syncNow();
    var payloadRetry2 = transport.last()["payload"] as Dictionary;
    Test.assert(payloadRetry2["position"] != null);

    // 3. Before onHeading fires, Position.Info heading provides fallback heading (180° South, not 0° North).
    // Place target due South (bearing 180°), so relative bearing should be 0°!
    ctrl.onPosition(37.7749d, -122.4194d, 100.0d, 0.0d, 180.0d);
    transport.respondLast(200, {
        "revision" => 2,
        "unchanged" => false,
        "join_code" => "K7M9PX",
        "participants" => [
            { "participant_id" => "p-self", "display_name" => "Alex", "is_host" => true },
            { "participant_id" => "p-south", "display_name" => "South", "is_host" => false },
        ],
        "positions" => [
            { "target_id" => "p-south", "lat" => 37.7649, "lng" => -122.4194, "server_received_at" => "2026-12-23T10:00:00Z" },
        ],
    });
    var tFallback = ctrl.getFocusedTarget() as LodestarCore.TargetView;
    Test.assert(tFallback.relativeBearingDeg != null);
    var relFallback = tFallback.relativeBearingDeg as Double;
    Test.assert(relFallback > -1.0d && relFallback < 1.0d);

    // Immediate stationary sync after 200 OK omits position because sample committed.
    clock.timerMs = 7000;
    ctrl.syncNow();
    var payloadCommitted = transport.last()["payload"] as Dictionary;
    Test.assert(payloadCommitted["position"] == null);

    // Once onHeading fires, magnetometer heading takes over when stationary (90° East -> South is +90° right).
    ctrl.onHeading(90.0d);
    var tMag = ctrl.getFocusedTarget() as LodestarCore.TargetView;
    Test.assert(tMag.relativeBearingDeg != null);
    var relMag = tMag.relativeBearingDeg as Double;
    Test.assert(relMag > 89.0d && relMag < 91.0d);

    // Passing null courseDeg clears stale _gpsCourseDeg so next sync omits heading_deg.
    transport.respondLast(200, { "revision" => 2, "unchanged" => true });
    clock.timerMs = 40000;
    ctrl.onPosition(37.7749d, -122.4194d, 100.0d, 5.0d, null);
    ctrl.syncNow();
    var payloadCleared = transport.last()["payload"] as Dictionary;
    var posCleared = payloadCleared["position"] as Dictionary;
    Test.assert(posCleared["heading_deg"] == null);
    // And even at speed >= 1.39 m/s, with cleared _gpsCourseDeg, heading stays on magnetometer (90°).
    var tAfterClear = ctrl.getFocusedTarget() as LodestarCore.TargetView;
    var relAfterClear = tAfterClear.relativeBearingDeg as Double;
    Test.assert(relAfterClear > 89.0d && relAfterClear < 91.0d);
    return true;
}

(:test)
function testGarminDoublePrecisionQualityGateAndTeleportFilter(logger as Test.Logger) as Boolean {
    // 1. 64-bit Double short-range precision: 0.000045 deg latitude ≈ 5.004 m (degraded in 32-bit Float).
    var shortDist = LodestarCore.distanceMeters(37.7749d, -122.4194d, 37.774945d, -122.4194d);
    Test.assert(shortDist > 4.95d && shortDist < 5.05d);

    // 2. Quality gating: GOOD(4)/USABLE(3) always accepted; NOT_AVAILABLE(0)/LAST_KNOWN(1) rejected;
    // POOR(2) allowed on cold start or > 20s after good/usable lock, blocked within 20s.
    Test.assertEqual(false, LodestarCore.shouldAcceptQuality(LodestarCore.QUALITY_NOT_AVAILABLE, 1000, null));
    Test.assertEqual(false, LodestarCore.shouldAcceptQuality(LodestarCore.QUALITY_LAST_KNOWN, 1000, null));
    Test.assertEqual(true, LodestarCore.shouldAcceptQuality(LodestarCore.QUALITY_POOR, 1000, null));
    Test.assertEqual(true, LodestarCore.shouldAcceptQuality(LodestarCore.QUALITY_USABLE, 1000, null));
    Test.assertEqual(true, LodestarCore.shouldAcceptQuality(LodestarCore.QUALITY_GOOD, 1000, null));
    Test.assertEqual(false, LodestarCore.shouldAcceptQuality(LodestarCore.QUALITY_POOR, 21000, 1000));
    Test.assertEqual(true, LodestarCore.shouldAcceptQuality(LodestarCore.QUALITY_POOR, 21001, 1000));

    // 3. Controller quality gating + multipath teleport rejection + 3-rejection escape hatch.
    var transport = new FakeTransport();
    var clock = new FakeClock();
    var timer = new FakeTimer();
    var lifecycle = new FakeLifecycle();
    var factory = new FakeSessionFactory();

    var ctrl = new ExcursionController(
        "http://127.0.0.1:8080",
        "Alex",
        "",
        new ActivityRecorder(false, 0, factory),
        transport,
        clock,
        timer,
        lifecycle
    );
    ctrl.start();
    transport.respondLast(201, {
        "excursion_id" => "exc-q",
        "participant_id" => "p-self",
        "join_code" => "K7M9PX",
        "session_token" => "tok-q",
    });
    transport.respondLast(200, { "revision" => 1, "unchanged" => true });

    // Cold-start QUALITY_POOR is accepted.
    clock.timerMs = 1000;
    ctrl.onPositionWithQuality(37.7749d, -122.4194d, 100.0d, 0.0d, null, LodestarCore.QUALITY_POOR);
    ctrl.syncNow();
    var posCold = (transport.last()["payload"] as Dictionary)["position"] as Dictionary;
    Test.assertEqual(37.7749d, posCold["lat"]);
    transport.respondLast(200, { "revision" => 1, "unchanged" => true });

    // QUALITY_GOOD establishes lock at t=2000; QUALITY_POOR at t=5000 (~67m away) is ignored.
    clock.timerMs = 2000;
    ctrl.onPositionWithQuality(37.7749d, -122.4194d, 100.0d, 0.0d, null, LodestarCore.QUALITY_GOOD);
    clock.timerMs = 5000;
    ctrl.onPositionWithQuality(37.7755d, -122.4194d, 100.0d, 0.0d, null, LodestarCore.QUALITY_POOR);
    ctrl.syncNow();
    var posAfterPoor = (transport.last()["payload"] as Dictionary)["position"];
    Test.assert(posAfterPoor == null);
    transport.respondLast(200, { "revision" => 1, "unchanged" => true });

    // Multipath teleport (~500m in 4-5s) is dropped on attempts 1 & 2, accepted on 3 (escape hatch).
    clock.timerMs = 6000;
    ctrl.onPositionWithQuality(37.7794d, -122.4194d, 100.0d, 0.0d, null, LodestarCore.QUALITY_GOOD);
    clock.timerMs = 7000;
    ctrl.onPositionWithQuality(37.7794d, -122.4194d, 100.0d, 0.0d, null, LodestarCore.QUALITY_GOOD);
    ctrl.syncNow();
    var posDropped = (transport.last()["payload"] as Dictionary)["position"];
    Test.assert(posDropped == null);
    transport.respondLast(200, { "revision" => 1, "unchanged" => true });

    clock.timerMs = 8000;
    ctrl.onPositionWithQuality(37.7794d, -122.4194d, 100.0d, 0.0d, null, LodestarCore.QUALITY_GOOD);
    ctrl.syncNow();
    var posEscaped = (transport.last()["payload"] as Dictionary)["position"] as Dictionary;
    Test.assertEqual(37.7794d, posEscaped["lat"]);
    return true;
}

(:test)
function testGarminInFlightGuardAndQueuedPauseSync(logger as Test.Logger) as Boolean {
    var transport = new FakeTransport();
    var clock = new FakeClock();
    var timer = new FakeTimer();
    var lifecycle = new FakeLifecycle();
    var factory = new FakeSessionFactory();

    var ctrl = new ExcursionController(
        "http://127.0.0.1:8080",
        "Alex",
        "",
        new ActivityRecorder(false, 0, factory),
        transport,
        clock,
        timer,
        lifecycle
    );
    ctrl.start();
    transport.respondLast(201, {
        "excursion_id" => "exc-guard",
        "participant_id" => "p-self",
        "join_code" => "K7M9PX",
        "session_token" => "tok-g",
    });
    // Initial sync is now in flight (request index 1).
    var countAfterCreate = transport.requests.size();
    Test.assertEqual(2, countAfterCreate);

    // Poll tick while in flight must NOT launch an overlapping request.
    ctrl.onPollTick();
    Test.assertEqual(2, transport.requests.size());

    // Toggling pause while in flight queues a single follow-up sync.
    ctrl.togglePause();
    Test.assertEqual(2, transport.requests.size());

    // Completing the in-flight sync immediately flushes the queued pause sync.
    transport.respondLast(200, { "revision" => 1, "unchanged" => true });
    Test.assertEqual(3, transport.requests.size());
    var queuedPayload = transport.last()["payload"] as Dictionary;
    Test.assertEqual(true, queuedPayload["is_paused"]);

    // Once that completes, subsequent poll ticks send normally.
    transport.respondLast(200, { "revision" => 2, "unchanged" => true });
    ctrl.onPollTick();
    Test.assertEqual(4, transport.requests.size());
    return true;
}
