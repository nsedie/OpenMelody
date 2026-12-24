# OpenMelody 0.1.1 · Verification

The Windows build ran `gradlew.bat test lint assembleDebug` with JDK 17, Gradle 9.6.0, AGP 9.4.0 and Android SDK 37.0.

| Test area | Passed | Coverage |
| --- | ---: | --- |
| Protocol | 12 | Frame boundaries, fragments, varints, wire fixtures and the command allowlist |
| Transport | 8 | Scripted links, pacing, missing subscription reply, unsolicited reports, wrong product, depleted bud, closed case, reconnect and gesture acceptance/refusal |
| Gestures | 10 | Assignment policy, first-read restoration, acknowledgement and read-back agreement |
| DSP | 8 | Response at six reference frequencies, shelves, headroom, session band targets, per-ear settings and file interchange |
| Data | 1 | JSON round-trip and rejected unknown rule |
| App | 4 | Startup mode and device selection, Robolectric API 35 Mock preset, bypass, five screens, diagnostic redaction and bounded noise samples |
| **Total** | **43** | **No failures or skipped tests** |

Lint passed with zero errors. App warnings cover library and tool updates and an externally reachable automation receiver. The receiver checks a user-generated opt-in token. The gestures module retains an editor warning because rollback persistence checks the synchronous commit result. See the [permission audit](PERMISSIONS.md).

To regenerate mock previews, set `$env:OPENMELODY_PREVIEWS='1'` and run `.\gradlew.bat :app:testDebugUnitTest --rerun-tasks`. The UI test draws the app window at 360 × 780 dp into `app/build/previews`. These are simulated screens without One UI system chrome.

## Physical checks still open

A Galaxy S23 running Android 17 reconnected automatically over RFCOMM to paired 064414 earbuds after both an in-place upgrade and a cold start. The dashboard displayed battery and wear readings and the existing right-hold assignment. Physical gesture execution, BLE and audio processing remain unverified. The [hardware checklist](HARDWARE_TEST_CHECKLIST.md) covers storage of the right-hold function, actual gesture execution, reconnect, the BLE mapping discrepancy, and effect attachment on the Galaxy S23. Android may withhold voice shortcuts, active codec reports and audio sessions. A stored gesture match does not guarantee the firmware will perform that action.

## Scope of this build

- Live device paths depend on the community wire evidence, reported capabilities, model and readable slot table. No blind scan for unknown action bytes is implemented.
- The real dual-device list has no per-peer write buttons. There is no verified progressive or side-specific Find command, wind reduction, call noise control, hardware auto-off timer, remote camera shutter or enhanced codec control. Hardware Find is a guarded both-bud request. Firmware determines its output. Golden Sound is a status indicator.
- The ANC cycle is local to OpenMelody. Android Accessibility settings handle mono. The optional virtualizer and band count depend on the device. Hearing adjustments are manual. The level display and cap operate on Android volume, without calibrated exposure measurement.
- The connection pop-up is an Android notification. Last seen uses a recent cached location only on visible-app disconnect. Backups cover settings, presets and rules as described in the [README](../README.md).
