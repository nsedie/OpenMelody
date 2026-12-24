# OpenMelody permission audit

Inspected the merged debug manifest and ran `aapt dump permissions` on the packaged APK. Application ID `dev.openmelody`. Minimum API 28, target 37. There is **no INTERNET permission**. There is no microphone, Bluetooth scan, background location, broad storage, accessibility, system settings write, or privileged Bluetooth grant.

| Packaged permission | Purpose |
| --- | --- |
| BLUETOOTH, BLUETOOTH_ADMIN | Legacy access through API 30 only |
| BLUETOOTH_CONNECT | Runtime Nearby devices request for the paired-device list, RFCOMM and GATT |
| MODIFY_AUDIO_SETTINGS | Android effects and optional media volume actions |
| FOREGROUND_SERVICE, FOREGROUND_SERVICE_CONNECTED_DEVICE, FOREGROUND_SERVICE_MEDIA_PLAYBACK | User-started device monitoring and local AudioTrack playback |
| POST_NOTIFICATIONS | Live status and optional connection and low-battery alerts |
| ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION | Opt-in recent phone location on disconnect while the app is visible. No background tracker. Disabling deletes the saved fix. |
| PACKAGE_USAGE_STATS | Optional special access for the foreground game rule. The user enables it in Android settings. No usage event history saved. |
| WAKE_LOCK, RECEIVE_BOOT_COMPLETED, ACCESS_NETWORK_STATE | Merged by AndroidX WorkManager through Glance. No network client, boot connection rule or remote worker. |
| dev.openmelody.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION | AndroidX application-specific signature permission for internal receivers |

The disabled voice alias uses BLUETOOTH_PRIVILEGED as an incoming caller restriction. The media seek service requires BIND_NOTIFICATION_LISTENER_SERVICE from the caller. The optional Android notification-access grant for seek is broad. The service implements no notification storage. Quick Settings tiles require BIND_QUICK_SETTINGS_TILE. These are component restrictions, not requested privileges.

The externally addressable automation receiver ignores commands until the user creates a token. It checks action, token, open session and a finite command list. Do not share the token. Disabling automation removes it. Diagnostic exports use an allowlist. The system document picker grants per-file access for imports and exports. Choosing a third-party cloud document provider can move an exported file outside the device.

## Recheck a new build

```powershell
$apk = 'app\build\outputs\apk\debug\app-debug.apk'
$tools = Join-Path $env:ANDROID_HOME 'build-tools\36.0.0'
$permissions = & "$tools\aapt.exe" dump permissions $apk
if ($LASTEXITCODE -ne 0 -or $permissions -match 'android\.permission\.INTERNET') { throw 'Permission audit failed' }
$permissions
& "$tools\apksigner.bat" verify --verbose $apk
```
