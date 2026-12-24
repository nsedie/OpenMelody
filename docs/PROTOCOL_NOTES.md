# OpenMelody protocol notes · 064414

## Observed Evidence

No APK or Bluetooth capture was supplied. The REA MCP server was unavailable. No local APK inspection or traffic capture took place. A later v0.1.1 smoke test confirmed RFCOMM reconnection on a Galaxy S23. This did not independently verify individual wire constants. No entry qualifies as [REA-VERIFIED] or [SNOOP-VERIFIED]. All wire values below use [COMMUNITY-BASELINE-064414] for the supplied baseline and published interoperability work, including family-level details applied conditionally to this model. [UNVERIFIED-TODO] marks open questions. Simulated packets have no evidentiary weight.

Sources used for the independent codecs

- [OnePlus specifications](https://www.oneplus.com/global/oneplus-nord-buds-3-pro/specs) establish the two codecs, five stock touch slots and factory-disabled single and long gestures. [Best Buy's device review](https://blog.bestbuy.ca/tv-audio-home-theatre/headphones/oneplus-nord-buds-3-pro-review) describes the other factory actions.
- [QuickBuds wire reference](https://github.com/spizganed/QuickBuds/blob/7f5994ed7c7593710d987e18aca7d153de4e0a33/docs/OPPO-PROTOCOL.md), specifically §§2–6, 10–19 and 21, records the packet layout, subscriptions and Nord Buds 3 Pro connection quirk. Its [model catalog](https://github.com/spizganed/QuickBuds/blob/7f5994ed7c7593710d987e18aca7d153de4e0a33/app/src/main/assets/models.json) lists the exact 064414 ANC slots, gesture menu, feature ids and EQ slots. [EQ names](https://github.com/spizganed/QuickBuds/blob/7f5994ed7c7593710d987e18aca7d153de4e0a33/app/src/main/kotlin/com/spizganed/quickbuds/ui/EqActivity.kt) map model types to labels.
- [Aasheesh Rathour's research](https://aasheesh.vercel.app/blog/oneplus-buds) and [Vedanth Jadhav's OPOv1 notes](https://github.com/vedanth-jadhav/open-oneplus-buds/blob/0d6695918a2b9455df5973f755dd88ada04f359f/README.md) give the BLE baseline. The [packet examples](https://github.com/vedanth-jadhav/open-oneplus-buds/blob/0d6695918a2b9455df5973f755dd88ada04f359f/Sources/BudsCore/OPOProtocol.swift) and [later mode interpretation](https://github.com/vedanth-jadhav/open-oneplus-buds/blob/0d6695918a2b9455df5973f755dd88ada04f359f/Sources/BudsCore/ANCWireMapping.swift) explain the two different mappings below.
- [OneBuds protocol notes](https://github.com/himanshudev28/OneBuds/blob/dd8167e884ee40aeffd7a88d21e89de9ee6f3988/Documentation/ProtocolSources.md) provide additional evidence for the common envelope and BLE time-reply interpretation. Its own OnePlus Buds 3 hardware is a different product.

## Command Graph

### Link selection

| Evidence | Endpoint | Behavior |
|---|---|---|
| [COMMUNITY-BASELINE-064414] | 0000079A-D102-11E1-9B23-00025B00A5A5 | First Classic service, sole GATT service used |
| [COMMUNITY-BASELINE-064414] | 00001107-D102-11E1-9B23-00025B00A5A5 | Second Classic service |
| [COMMUNITY-BASELINE-064414] | 00001101-0000-1000-8000-00805F9B34FB | Generic SPP only if Android's cached SDP list exists and includes neither vendor service |
| [COMMUNITY-BASELINE-064414] | Channel 15 | Last Classic attempt via reflection. Android may deny access. |
| [COMMUNITY-BASELINE-064414] | 0100079A-D102-11E1-9B23-00025B00A5A5 | GATT writes without response only |
| [COMMUNITY-BASELINE-064414] | 0200079A-D102-11E1-9B23-00025B00A5A5 | Enable notifications, then await successful CCCD write |
| [COMMUNITY-BASELINE-064414] | 00002902-0000-1000-8000-00805F9B34FB | Standard CCCD |
| [COMMUNITY-BASELINE-064414] | FE2C | Ignored, including its notifications |

Use secure then insecure connections per Classic UUID. A 12-second watchdog closes a stalled socket. Auto and Classic fall back to BLE with a contention warning. A failed socket cannot establish that the OS owns it. Three bounded attempts use increasing delays. Explicit disconnect cancels the reader and backoff.

### Envelope and setup

[COMMUNITY-BASELINE-064414] A complete packet uses AA, LEB128 length of the remaining frame, two zero bytes, little-endian command, sequence, little-endian payload length, then payload. For fragments, the first flag byte's low two bits indicate first (1), middle (2) or last (3). Each fragment adds a counter starting at zero after the second flag byte. Classic transmit frames are at most 660 bytes. Requests match replies by both sequence and command with bit 15 set. A zero status acknowledges a write. The application requires fresh gesture read-back to show verification.

[COMMUNITY-BASELINE-064414] GATT begins with the exact HELLO `AA 07 00 00 00 01 23 00 00 12`. Its last byte lies outside the declared length. The reference intentionally preserves it. After 2 seconds send REGISTER `AA 0C 00 00 00 85 41 05 00 00 B5 50 A0 69`. The default interval after this and between BLE writes is 1.5 seconds. The Lab can change the four trailing bytes and intervals for the next connection. The console hides the trailing bytes.

[COMMUNITY-BASELINE-064414] The BLE category / subcommand / sequence / flag representation overlaps the common little-endian command / sequence / length representation. The reported BLE categories 03, 04, 05 and 06 were labeled device info, ANC, EQ and battery. Under the common framing, `05 01` reads firmware triples. Never interpret those triples as EQ. The published ANC query `04 82` corresponds to a push reply in the common framing. The codec retains its test vector, while live reads request the explicit current ANC mode.

| Evidence | Command in hex | Direction and decision |
|---|---|---|
| [COMMUNITY-BASELINE-064414] | 0100 → 8100 | Read command bitmap after status, low bits first. Missing bits disable optional commands. |
| [COMMUNITY-BASELINE-064414] | 0500 → 8500 | On either bearer, echo the incoming sequence with status zero and current Unix seconds as four little-endian bytes. Unanswered requests have been associated with rapid disconnects on 064414. |
| [COMMUNITY-BASELINE-064414] | 0103 → 8103 | Product reply must start with `00 14 44 06` before settings become available. On mismatch stop the connection. |
| [COMMUNITY-BASELINE-064414] | 0200 → 8200 | Read offered push ids, commonly `00 02 02 01` on this model. |
| [COMMUNITY-BASELINE-064414] | 0205 → 8205 or 0201 | Subscribe only to offered supported codes in a counted list if bit 22 is set, otherwise individually. Never await the ACK. The reported broad request for `01 02 03 04 08 0B` went unanswered. |
| [COMMUNITY-BASELINE-064414] | 0204 | Dispatch every push independently, including unrequested ANC. Event ids 01 battery, 02 wear, 03 ANC, 04 fit, 05 game, 06 peers and F1 gesture. |
| [COMMUNITY-BASELINE-064414] | 0105, 0106, 0109 | Firmware version triples (bit 0), battery and wear (bit 4). Level uses low seven bits, charging the high bit. A zero or absent case retains its previous reading and time. Wear uses out-of-case and in-ear bits. |
| [COMMUNITY-BASELINE-064414] | 03xx, 0Fxx | No OTA or debug operations on the allowlist. No reset, bootloader, codec restart, unpair, firmware write or arbitrary raw packet UI. |

### Gesture table

[COMMUNITY-BASELINE-064414] Bit 3 enables `0108` read and `0401` write. A successful read returns status, count and counted device/button/action/function rows. A write sends count and rows without read status. Device 01 is left, 02 right. Main button 01 is eligible. Preserve call button 06, unknown or shared rows unchanged. The Lab uses a table read to find the fifth slot. It never scans unknown action numbers by writing.

| Evidence | Slot | act | Model menu evidence |
|---|---|---|---|
| [COMMUNITY-BASELINE-064414] | Single | 01 | Off and play/pause |
| [COMMUNITY-BASELINE-064414] | Double | 02 | Media actions, assistant and game mode |
| [COMMUNITY-BASELINE-064414] | Triple | 03 | Track actions, assistant and game mode |
| [COMMUNITY-BASELINE-064414] | Hold 1s | 04 | ANC cycle menu, catalog gesture 11 |
| [COMMUNITY-BASELINE-064414] | Long hold | 06 | Off and volume. Act 05 belongs to slide on other models. |

[COMMUNITY-BASELINE-064414] The function bytes are `00` none, `01` play/pause, `03` assistant, `05` previous, `06` next, `08` ANC cycle, `0B` volume up, `0C` volume down and `11` game mode. A Right Hold test edits exactly the function of the unique `02 01 04` row to `01`. Long Hold requires an actual main-button act 06 row. Reject absent, duplicated or unrecognized assignments. The app re-reads the table even when the ACK fails. A matching read-back proves stored bytes only. Physically test the action and repeat after reconnect.

### Companion controls

| Evidence | Commands in hex | Controls and gates |
|---|---|---|
| [COMMUNITY-BASELINE-064414] | 010C / 0404 | ANC bit 8. Read `01 01` and set `01 01 <mask>`. Classic and alternate BLE SET use 01 off, 02 ANC, 04 transparency. The supplied default BLE SET uses 01 ANC, 02 transparency, 04 off. Level masks 10 max, 20 moderate, 40 light and 80 smart. Reports include 08 off and 0100 transparency. Ignore hold-cycle and Smart subreports as mode changes. |
| [COMMUNITY-BASELINE-064414] | 010D / 0403 / 0503 | Read counted switch pairs, write id and Boolean with bit 7 and an observed switch, receive counted switch pushes. Query placeholder 05 is read-only. Ids 04 wear, 06 game, 0B Golden Sound status only, 11 dual, 1B experimental 3D, 1D BassWave. |
| [COMMUNITY-BASELINE-064414] | 0124 / 041B / 0508 | Bit 38 and BassWave switch. Signed min, max and current level. Only expose returned range within −8 to +5. Some firmware reports −5 to +5. |
| [COMMUNITY-BASELINE-064414] | 010F / 0406 / 0504 | Bit 10. Current preset, select preset, changed event. Built-in ids 03 balanced, 04 clear vocals, 05 bass from model catalog. |
| [COMMUNITY-BASELINE-064414] | 0122 / 0418 / 0506 | Bit 34. Require a valid custom list. Create or update only the named OpenMelody profile, then read back and select it. Six gain bytes in −6…+6 dB at 62, 250, 1000, 4000, 8000, 16000 Hz. Never delete or replace another named preset. |
| [COMMUNITY-BASELINE-064414] | 0112 | Bit 29. Local list with peer names and state, discarding addresses. |
| [COMMUNITY-BASELINE-064414] | 0130 / 0427 | Bit 57 and reported prompt level 1–10. |
| [COMMUNITY-BASELINE-064414] | 0400 | Bit 5. Boolean ring command for both buds only. The app requires both reporting out of ears before start. |
| [COMMUNITY-BASELINE-064414] | 0405 | Bit 9 and fit push 04 offered. Start only with both buds in ear. |

## Limitations

- The model catalog and published device menus support the hypothesis that the stock app restricts hold actions. They do not prove the firmware accepts other functions. A device may report the desired function yet execute ANC independently. The F1 event may be absent or duplicated. The receiver suppresses identical adjacent gestures within 350 ms.
- The BLE default follows the supplied mapping. The conflicting later project mapping agrees with the model catalog. If requested mode and physical result differ, stop settings changes, try the alternate Lab mapping on reconnect and validate each mode by ear. The model / bitmap gates also apply on BLE. A HELLO without usable capability data or a missing product response leaves the device disconnected.
- [UNVERIFIED-TODO] Device management commands `0429` and `040B` are not enabled. The model entry lacks both required management flags. The latter shares a bitmap bit with the read-only list, so its presence alone cannot establish support. Per-peer connect and disconnect work in Mock only.
- [UNVERIFIED-TODO] No documented per-side ring or ramp command was established for this model. Golden Sound displays switch state only. The custom ANC cycle is phone-side. Wind reduction, call processing, timer commands and high-quality codec writes are excluded. The 3D switch can change while sound remains unchanged. AAC and SBC are the only supported codecs.

## Unknowns

[UNVERIFIED-TODO] The public four-byte REGISTER literal also decodes exactly as the Unix-time field of a time reply with sequence 41. The bundled fixture tests this equivalence. Its role as a fixed token, device-specific credential or captured timestamp cannot be determined from one example. Compare a second session and a second unit before concluding it is static. Do not share addresses, serials or unredacted packet logs.

[UNVERIFIED-TODO] Firmware acceptance, physical hold behavior, case-lid reconnect, optional feature availability and Galaxy S23 session routing still need the [hardware checklist](HARDWARE_TEST_CHECKLIST.md).
