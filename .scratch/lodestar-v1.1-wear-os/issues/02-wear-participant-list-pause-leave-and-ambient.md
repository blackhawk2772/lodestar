# 02: Wear OS Participant list, reciprocal Pause/Leave, dead-zone recovery, and ambient mode

**What to build:** Complete the 2-screen Wear OS experience and outdoor reliability. Add Screen 2 — a scrollable **Participant** list displaying each other **Participant**'s name, distance, and staleness age (plus a read-only 6-character join code banner when the watch is **Host**, with zero Host moderation buttons), where tapping any **Participant** locks Screen 1's compass onto that **Target**. Add **Pause Sharing** / **Resume Sharing** (enforcing strict **Reciprocity** by immediately clearing visible **Targets** while paused), **Leave Excursion** (notifying the backend and stopping GPS/sync cleanly), `404` *Excursion ended* handling, `NetworkCallback` dead-zone recovery with backoff, and a low-power Wear OS ambient display view during active **Excursions** (with zero built-in Activity Recording).

**Blocked by:** 01: Standalone Wear OS module, Join/Create, and focus-locked compass

**Status:** resolved

- [x] Screen 2 lists all other **Participants** (name, distance, staleness age) and tapping any entry focuses Screen 1's compass on that **Target**
- [x] When the watch is **Host** (created or auto-promoted), Screen 2 displays the 6-character join code read-only with no Host moderation controls (`rotate-code`, `extend`, `end`)
- [x] **Pause Sharing** immediately stops publishing **Positions**, hides other **Targets** on both screens (strict **Reciprocity**), and **Resume Sharing** triggers an immediate sync that restores **Targets**
- [x] **Leave Excursion** calls `POST /leave`, stops the foreground service and GPS immediately, and returns to onboarding; receiving `404` stops polling cleanly and displays an *Excursion ended* notice
- [x] Dead-zone connectivity loss preserves last-known **Positions** with aging staleness and triggers an immediate sync upon signal recovery
- [x] Ambient/dimmed watch mode renders a simplified low-power compass readout while keeping the active **Excursion** alive; no built-in Activity Recording is started
- [x] Unit tests at the `:wear` controller seam cover **Target** switching, read-only **Host** join code visibility, reciprocal Pause/Resume, Leave, `404` termination, and ambient state projection, passing in CI
