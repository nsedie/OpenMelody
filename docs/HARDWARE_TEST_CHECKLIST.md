# Hardware test · Galaxy S23 and OnePlus Nord Buds 3 Pro

Record the Android and One UI versions, earbud firmware if reported, app build and test date. Run these checks on **064414**. A successful Mock run says nothing about firmware acceptance.

## 1 · Prepare

- [ ] Charge both buds, open the case and pair in Bluetooth settings using the original device name. Close HeyMelody and Wavelet. Set media volume low. Keep both buds away from ears if testing Find. See [WHO safe listening guidance](https://www.who.int/news-room/questions-and-answers/item/deafness-and-hearing-loss-safe-listening).
- [ ] On the S23, select just the buds in [Media output](https://www.samsung.com/us/support/answer/ANS10001355/). Record then disable other processing, including [Dolby Atmos, Adapt sound and custom EQ](https://www.samsung.com/us/support/answer/ANS10002953/). Menu names vary by One UI version.

## 2 · Compare connections

- [ ] Tap the top-right connection selector, grant Nearby devices and choose **RFCOMM**. Confirm the actual connection label after initialization. A busy Classic socket can trigger BLE fallback. Stop if the model differs.
- [ ] Check left and right batteries, wear and case. With both buds out, close the lid. A zero case report should retain the last valid reading and time. Change ANC on a bud and check for a live update. A missing subscription reply alone should never stall initialization.
- [ ] Disconnect, choose **BLE**, keep the Lab defaults and allow time for paced reads. Check Lab for HELLO, redacted REGISTER and incoming replies. Compare battery, wear, ANC and touch rows with Classic. If the spoken ANC mode disagrees, pause writes and record the discrepancy. See [protocol notes](PROTOCOL_NOTES.md).
- [ ] Repeat with **Auto**. Record which transport actually connected. A missing codec reading means Android has not exposed it.

## 3 · Check one gesture at a time

- [ ] Use the working link. In **Touch**, turn off temporary profiles and phone actions. Tap **Read controls again**. Save the original left and right assignments. Skip missing or ambiguous rows.
- [ ] Enable **Unlock All Actions (Experimental)**. Select **Right bud → Touch & hold (1s) → Play / Pause**. Wait for **VERIFIED ON BUDS**. Play a saved voice recording, hold for one second and release. Repeat to resume. Confirm the left hold and other taps still work.
- [ ] In **Lab → Safe gesture slot prober**, tap **Read slots on both buds**. Select **Right long hold**. If the row is present, tap **Write Play / Pause and verify** once. Test the longer gesture separately, then recheck the one-second hold. Leave unrecognized rows alone.
- [ ] If rejected, try **Phone action** only when the buds emit that event. Alternatively, opt into **Voice Assistant Hijack Mode** and use a supported assistant shortcut. Samsung may reserve it. Disable duplicate triggers. For an unconfirmed read, reconnect and read before any further write.
- [ ] End temporary profiles, disconnect, case both buds, reopen and reconnect. Read again and retest both holds. **Restore original controls** recalls the app’s first captured assignments, which may include earlier customizations. Verify the rollback if used.

## 4 · Compare the phone EQ

- [ ] Select **A-Audio Elite (bass mode)** under **Sound**. Reset both trims, disable per-ear EQ and neutralize BassWave if available. Leave the hardware mirror off. The profile uses −6.4 dB preamp. Auto-preamp can reduce this to −6.6 dB.
- [ ] Restart playback and check **Processing** and the band count. Compare **A Bypass** and **B EQ on** on the same passage at low volume. Adjust one trim at a time. If the player never [announces a session](https://developer.android.com/reference/android/media/audiofx/AudioEffect#ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION), use a local focus sound under Tools to test the engine, then try Legacy global mode for the player. Some output paths bypass effects.
- [ ] Switch output to the phone speaker. Confirm processing stops and resumes on return to the buds. Restore any system settings you changed. Record the player, transport, read-back verdict, physical result and reconnect result. Review redacted logs before sharing.
