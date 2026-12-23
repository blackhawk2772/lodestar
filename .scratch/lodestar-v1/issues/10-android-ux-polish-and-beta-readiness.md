# 10: Android UX polish, beta readiness, and release signing

**What to build:** Finish the small UX and beta-release gaps after the Material 3 UI overhaul so the Android phone app feels complete for outdoor beta testing. Persist the user's selected theme mode (`SYSTEM` / `LIGHT` / `DARK`) across restarts with standard `SharedPreferences`, add a custom adaptive launcher icon matching the Lodestar emblem, add lightweight feedback for key actions (copy/rotate/extend) plus a confirmation dialog before *End Excursion for Everyone*, and configure release build signing (without committing secrets).

**Blocked by:** 08: Observability, supply-chain CI, and rootless Podman deployment

**Status:** ready-for-agent

- [ ] Theme choice (`SYSTEM`, `LIGHT`, `DARK`) persists across cold starts via standard Android `SharedPreferences` (zero new dependencies)
- [ ] Adaptive launcher icon (`res/mipmap-anydpi-v26/` + vector foreground/background + monochrome layer for Material You themed icons) matches the Lodestar compass emblem and clears lint icon warnings
- [ ] Action feedback (snackbar/toast or subtle haptic) confirms Join Code copy, rotation, and Excursion extension
- [ ] *End Excursion for Everyone* in Host Controls requires an explicit confirmation dialog before calling the backend
- [ ] Release build config supports environment-driven signing credentials (no keystore or passwords committed)
- [ ] All changes are validated in CI via `:shared:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`
