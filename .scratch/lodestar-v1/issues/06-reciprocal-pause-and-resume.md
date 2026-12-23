# 06: Reciprocal Pause and Resume visibility

**What to build:** Any **Participant** can pause sharing their **Position** from either the compass screen or the persistent notification. While paused, the backend immediately suppresses outbound `PositionBroadcast` frames to that **Participant** (strict reciprocity) and stops broadcasting their updates; when they resume, the backend immediately delivers a fresh `Snapshot` so their compass snaps back to life.

**Blocked by:** 03: Stream live Positions and render multi-target compass ring

**Status:** ready-for-agent

- [ ] Client sends `SetPaused { paused: true | false }` over WebSocket when the user toggles Pause/Resume in the compass UI or notification
- [ ] While a **Participant** is paused, the backend drops all outbound `PositionBroadcast` frames to that socket and rejects/ignores inbound `PositionUpdate` frames from them
- [ ] When the **Participant** resumes (`paused: false`), the backend immediately pushes a fresh `Snapshot` of all active **Participants** and non-expired **Positions**
- [ ] Android compass UI hides other **Targets** while paused and shows a clear "Sharing paused — others hidden" state with a one-tap Resume button
- [ ] Backend HTTP+WS seam tests verify strict reciprocity (paused client receives zero position updates while peers continue exchanging positions) and immediate `Snapshot` delivery upon resume
