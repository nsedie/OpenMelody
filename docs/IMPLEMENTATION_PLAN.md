# OpenMelody · Nord Buds 3 Pro (064414)

## Implementation plan

0. **Evidence** — Inventory supplied traces, APK and REA availability. Record sources, command graph and gaps in PROTOCOL_NOTES.md. Treat the supplied baseline as community evidence. Never guess missing fields or send exploratory writes.
1. **Connectivity** — Build the Kotlin DSL project for API 28 through the latest stable SDK. Put pure Kotlin packet codecs and fixtures in `:core:protocol`. Put Classic, OPOv1, Mock, timeouts and reconnect handling in `:core:transport`. Test fragments, handshakes, unsolicited events and rejected writes.
2. **Controls** — In `:core:gestures`, map both sides and five slots, require fresh read-back and offer opt-in Android actions. In `:app`, build the Compose dashboard, foreground service, connection picker, diagnostics and safe prober. Expose evidence-dependent functions only when supported.
3. **Audio** — In `:core:dsp`, test the ten RBJ filters and implement trims, headroom, limiter, profile interchange and DynamicsProcessing session management. Wire the graph and controls into the app. Gate processing on the actual audio route.
4. **Companion** — Add Room, DataStore and scoped JSON interchange in `:core:data`. Connect widgets, tiles, notifications, local rules, automation, utilities and credits in `:app`.
5. **Verification** — Run Gradle test, lint and assembleDebug. Inspect the packaged manifest and document outstanding hardware checks in HARDWARE_TEST_CHECKLIST.md.

## Access and boundaries

Use paired devices with legacy Bluetooth permissions through API 30 and runtime Nearby Devices access on newer Android. Request notification access when relevant. Declare connected-device and media-playback foreground service types, audio settings and only feature-specific optional access (e.g. foreground location for a local breadcrumb). Use system document pickers. No network permission, analytics, firmware modification, reset or arbitrary packet sender.

The phone and OS are unspecified. No APK or snoop was supplied, and REA is unavailable. Key unknowns include the fifth action code, side/button identifiers, REGISTER envelope and token scope, firmware acceptance of hold actions, event payloads, OEM codec visibility and audio effect support. Separate simulation from on-device evidence throughout. Recovery uses only known controls or an observed snapshot. Physical validation requires the target buds.
