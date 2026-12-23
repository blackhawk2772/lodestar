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

    function start() as Void { recording = true; }
    function isRecording() as Boolean { return recording; }
    function stop() as Void {
        recording = false;
        stopCount++;
    }
    function save() as Void { saveCount++; }
    function discard() as Void { discardCount++; }
}

class FakeSessionFactory {
    var lastSession as FakeSession? = null;
    var lastOptions as Dictionary? = null;

    function createSession(options as Dictionary) as Object {
        lastOptions = options;
        lastSession = new FakeSession();
        return lastSession;
    }
}

(:test)
function testNormalizeDisplayNameAndJoinCode(logger as Test.Logger) as Boolean {
    Test.assertEqual("Alex", LodestarCore.normalizeDisplayName("  Alex\t"));
    Test.assertEqual(null, LodestarCore.normalizeDisplayName("   "));
    Test.assertEqual(null, LodestarCore.normalizeDisplayName(""));
    Test.assertEqual("12345678901234567890123456789012", LodestarCore.normalizeDisplayName("12345678901234567890123456789012"));
    Test.assertEqual(null, LodestarCore.normalizeDisplayName("123456789012345678901234567890123"));

    Test.assertEqual("K7M01X", LodestarCore.normalizeJoinCode("k7m-olx"));
    Test.assertEqual("K7M-01X", LodestarCore.formatJoinCode("k7m-olx"));
    Test.assertEqual(null, LodestarCore.normalizeJoinCode("ab-12"));
    Test.assertEqual(null, LodestarCore.normalizeJoinCode("K7M9PU"));
    return true;
}

(:test)
function testBearingDistanceLabelsAndUtc(logger as Test.Logger) as Boolean {
    var b = LodestarCore.bearingDegrees(37.7749, -122.4194, 37.7759, -122.4194);
    var d = LodestarCore.distanceMeters(37.7749, -122.4194, 37.7759, -122.4194);
    Test.assert(b < 0.5 || b > 359.5);
    Test.assert(d > 110.0 && d < 112.5);
    Test.assertEqual("111 m", LodestarCore.formatDistance(111.19));
    Test.assertEqual("112 m", LodestarCore.formatDistance(111.6));
    Test.assertEqual("1.0 km", LodestarCore.formatDistance(1000.0));
    Test.assertEqual("1.1 km", LodestarCore.formatDistance(1111.95));
    Test.assertEqual("+25 m", LodestarCore.formatElevationDelta(25.0));
    Test.assertEqual("-12 m", LodestarCore.formatElevationDelta(-12.0));
    Test.assertEqual("-13 m", LodestarCore.formatElevationDelta(-12.6));

    Test.assertEqual(-90.0, LodestarCore.relativeBearingDegrees(0.0, 90.0));
    Test.assertEqual(-20.0, LodestarCore.relativeBearingDegrees(350.0, 10.0));
    Test.assertEqual(20.0, LodestarCore.relativeBearingDegrees(10.0, 350.0));

    Test.assertEqual("2026-12-23T10:00:00Z", LodestarCore.formatIso8601Utc(2026, 12, 23, 10, 0, 0));
    var epoch = LodestarCore.parseIso8601UtcEpochSeconds("2026-12-23T10:00:00Z");
    var earlier = LodestarCore.parseIso8601UtcEpochSeconds("2026-12-23T09:57:00Z");
    Test.assert(epoch != null && earlier != null);
    Test.assertEqual(180, epoch - earlier);
    Test.assertEqual(null, LodestarCore.parseIso8601UtcEpochSeconds("not-a-date"));
    return true;
}

(:test)
function testHybridHeadingStalenessAndAttachGate(logger as Test.Logger) as Boolean {
    Test.assertEqual(120.0, LodestarCore.selectHybridHeadingDeg(120.0, 270.0, 1.38));
    Test.assertEqual(270.0, LodestarCore.selectHybridHeadingDeg(120.0, 270.0, 1.39));
    Test.assertEqual(false, LodestarCore.isStale(59));
    Test.assertEqual(true, LodestarCore.isStale(60));
    Test.assertEqual(null, LodestarCore.stalenessLabel(59));
    Test.assertEqual("3m ago", LodestarCore.stalenessLabel(180));
    Test.assertEqual("1h ago", LodestarCore.stalenessLabel(3600));

    var s0 = new LodestarCore.PositionSample(37.7749, -122.4194, 1000);
    var sSmall = new LodestarCore.PositionSample(37.774905, -122.4194, 13000);
    var sMove = new LodestarCore.PositionSample(37.775, -122.4194, 15000);
    var sBeat = new LodestarCore.PositionSample(37.774905, -122.4194, 31000);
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
    Test.assertEqual(12000, timer.lastIntervalMs);
    Test.assertEqual(true, recorder.isRecording());

    // Position update + real UTC recorded_at
    clock.timerMs = 2000;
    clock.utcIso = "2026-12-23T10:00:00Z";
    clock.epochSeconds = LodestarCore.parseIso8601UtcEpochSeconds("2026-12-23T10:00:00Z") as Number;
    ctrl.onPosition(37.7749, -122.4194, 100.0, 0.0, null);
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
    Test.assertEqual(45000, timer.lastIntervalMs);
    ctrl.setBackgrounded(false);
    Test.assertEqual(12000, timer.lastIntervalMs);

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
    ctrl3.onPosition(37.7749, -122.4194, 100.0, 0.0, null);
    Test.assertEqual(true, ctrl3.needsExitPrompt());
    ctrl3.onAppStop();
    Test.assertEqual(1, factory.lastSession.saveCount);
    return true;
}
