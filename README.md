# OpenMelody

An offline Android companion for OnePlus Nord Buds 3 Pro (064414). The project targets Android 17 (API 37) and supports API 28 and newer. The hardware checklist is written for the Galaxy S23. No phone or earbuds were attached during development.

**[Download the Android APK · v0.1.0](https://github.com/nsedie/OpenMelody/releases/download/v0.1.0/OpenMelody-0.1.0-debug.apk)** · [Release notes and SHA-256 checksum](https://github.com/nsedie/OpenMelody/releases/tag/v0.1.0)

This is an experimental debug build for Android 9 and newer. It starts in Mock mode. Real Bluetooth behavior, including whether the firmware accepts Play/Pause on hold, still needs testing.

<p align="center">
  <img src="docs/screens/Buds.png" width="30%" alt="Mock battery and noise controls">
  <img src="docs/screens/Touch.png" width="30%" alt="Right hold preset verified in Mock">
  <img src="docs/screens/Sound.png" width="30%" alt="A-Audio Elite response and bypass">
</p>

## First run

1. Download the APK above, open it on your Android phone and install **OpenMelody**. Simulated battery, gesture, fit and ANC results are labeled. The Focus player actually produces sound on the current media output.
2. In **Touch**, select **Apply quick preset**. Check the right 1-second hold and both long holds. In **Lab**, enable **Reject hold writes** and try the right hold probe from a different initial assignment. Read-back must report a mismatch. Use **Restore Factory Controls** for stock gesture assignments, or restore the first recorded assignments. Neither action resets the device.
3. Pair the earbuds under their original Bluetooth name, close HeyMelody, then tap the connection selector, allow Nearby devices, and select your pair. Start with **RFCOMM**. **Auto** and **RFCOMM** can both fall back to BLE. Confirm the actual link at the top. Subsequent launches try the saved pair. Choosing Mock again returns to simulation.
4. For the single requested change, use **Touch → Unlock All Actions (Experimental) → Right bud → Touch & hold (1s) → Play / Pause**. The quick preset changes multiple slots. Verify the real action, then reconnect and read it again. A firmware refusal or missing event can prevent remapping. Keep a copy of the original table. End temporary profiles before disconnecting.
5. Under **Sound**, use the built-in profile at low volume. It is armed by default and bypassed away from the selected Nord media route. Start your player after connecting. Check for **Processing** and the attached band count. The optional global mode can fail on OEMs and offloaded paths. Mono opens Android settings. A limiter cannot guarantee a true-peak ceiling. Avoid stacking the on-bud EQ mirror with the same phone curve.

Read [the Galaxy S23 hardware checklist](docs/HARDWARE_TEST_CHECKLIST.md) before using physical writes or Find. See [protocol evidence and gaps](docs/PROTOCOL_NOTES.md) for the conflicting BLE ANC tables, read-only operations, and per-feature gates. Do not use the device name alone to establish hardware identity. The control session must also pass its model check.

## Build

Use JDK 17 with Android SDK Platform 37.0 and Build Tools 36.0.0. Set `ANDROID_HOME` or use an Android Studio local SDK configuration. First builds need dependency downloads including the Android runtime for the Robolectric test. The installed app runs offline.

```powershell
.\gradlew.bat test lint assembleDebug
& "$env:ANDROID_HOME\build-tools\36.0.0\aapt.exe" dump permissions app\build\outputs\apk\debug\app-debug.apk
```

On macOS or Linux run `sh gradlew test lint assembleDebug`. The debug key is local to the build machine. Do not publish a debug build as a production release.

| Module | Responsibility |
| --- | --- |
| `:core:protocol` | Dependency-free wire codecs, evidence-tagged allowlist and strict frame parsing |
| `:core:transport` | Bluetooth sockets, GATT, reconnect, capability negotiation, push events and simulator |
| `:core:gestures` | Read-back, rollback snapshots, temporary profiles, Android actions and voice shortcut |
| `:core:dsp` | RBJ responses, profile interchange, DynamicsProcessing and route/session management |
| `:core:data` | Room history, presets, rules and event log, DataStore DSP state and JSON interchange |
| `:app` | Compose, service, diagnostics, local tools, Glance widgets and Quick Settings tiles |

## Automation and storage

- **Tools → Rules** stores one rule per event. Real-device rules can adjust supported features. Per-app game mode uses optional Android Usage access and one package name. No foreground-app history is stored.
- Turn on **Allow local broadcasts** to generate a token. In Tasker or MacroDroid send the explicit broadcast action `dev.openmelody.CONTROL` to package `dev.openmelody`, class `dev.openmelody.AutomationReceiver`. Provide two string extras, `token` from the app and `command` from the list below. Disable the option to revoke the token. This only operates on an open session.
- Commands are `CYCLE`, `OFF`, `ANC`, `TRANSPARENCY`, `DSP`, `DSP_ON`, `DSP_OFF`, `GAME`, `GAME_ON`, `GAME_OFF`, `LOCK`, and `DUAL`. No raw packet input exists. The outbound gesture action sends `dev.openmelody.GESTURE` to Tasker with the `source` string.
- **Tools → Library** exports DSP settings, named presets and local rules through Android's document picker. Restore replaces those items. Credentials, paired IDs, control recovery snapshots, battery history, access grants and location stay out of this file. Use **Sound** for APO and GraphicEQ files. **Lab** exports headers only.
- Android stores data in the app sandbox. Uninstalling removes settings and recovery snapshots. An earbud assignment may survive uninstallation. Restore controls on the earbuds first.

## Limits and credits

The conditional REA step had no APK, capture or configured server. Community evidence does not establish physical compatibility. The real peer list is read-only apart from the overall dual toggle. Find rings both buds using the firmware tone only if both report Out. Start and stop behavior, codec visibility and Android voice routing need device testing. No unsupported wind, call, power-off or codec command is guessed. Focus sounds are local noise, generated with AudioTrack. The level meter uses Android volume and elapsed time, without estimating sound pressure or safe listening duration.

The supplied **A-Audio Elite (bass mode)** curve is credited to [AutoEq](https://github.com/jaakkopasanen/AutoEq) by Jaakko Pasanen, InnerFidelity measurements, via [OPRA](https://github.com/opra-project/OPRA), under [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/). The ten filters are preserved. Derived samples, trims and approximate curves are shared under that license. DSP math follows the [Audio EQ Cookbook](https://www.w3.org/TR/audio-eq-cookbook/). OpenMelody is an independent project. See the [implementation plan](docs/IMPLEMENTATION_PLAN.md) and [manifest audit](docs/PERMISSIONS.md).
