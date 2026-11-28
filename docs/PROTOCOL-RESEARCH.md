# Protocol research: what public sources say about the glasses' protocol family

Experimental Physicist, BLE/RF group, 2026-11-28. Docs only. Nothing was sent to any device. Glasses: NovaSight
P3, Shenju XK **E13C-5, firmware 1.0.0**, Bluetooth Classic SPP framed protocol (see `PROTOCOL-NOTES.md`,
`HARDWARE-MAP.md` §9).

Owner's ask: *"Find every possible use for the glasses ... search all over GitHub. Don't stop until all options
are tried and tested."*

Rules kept: only openly published material was read; no vendor or decompiled code was copied, and none is quoted
here. Every protocol fact below is restated in our own words. Where a source has no licence, only facts (names,
orderings, numbers) are used, never its code or prose.

Confidence tags as in `HARDWARE-MAP.md`: **SEEN** (Rick's E13C-5 logs), **DOC** (a public source says so, for some
unit in the family), **INFERRED**, **GUESS**, **UNKNOWN**.

---

## 1. Sources

### 1.1 Searched

- GitHub code search (`search/code`) for: `offline_asr_auth`, `dial_ability`, `prod_subcate`,
  `preview_width soft_ver`, `screen_shape dial_ability`, `supportWakeWord`, `supportZlsyEngine`,
  `WmGlassesFunctionSupport`, `SJUniWatch`, `UNIWatchMate`, `LensMoo`, `E13C`, `WmFind 5110`,
  `WmDeviceModel SJ_WATCH`, `57B0 7320 node`, `x5750 glasses`, `user:htangsmart glasses` and others.
- GitHub repository search: `lensmoo`, `xk glasses`, `shenju`, `OpenGlasses`, `user:shenjudev`, `user:htangsmart`.
- Web: E13C FCC ID, Shenju glasses chip, LensMoo wake word, NovaSight P3 manual, the Shenju company site.

`E13C`, `shenju`, `xk glasses` and `OpenGlasses` gave only noise or unrelated projects (OpenGlasses is a Meta
Ray-Ban assistant). No NovaSight P3 manual and no FCC filing for this exact model were found (fccid.io
`2BB4V-E13` is a different company's "E13" glasses, Shenzhen Magic Treasure Times, 2024-06-27; it cannot be tied
to our unit, so its photos were not used).

### 1.2 Useful sources

| # | Source | Licence | What it is | Used for |
|---|---|---|---|---|
| S1 | `github.com/beneduzi/xk-one-pro-sdk` (local copy `/home/claude/beneduzi/…`) | MIT | Live-tested SDK for XK One Pro / XK-W202 glasses, fw 1.0.2 | Node table (68 nodes), payload entity names, full `7100` bit map, enums. Already the base of `PROTOCOL-NOTES.md`. |
| S2 | `github.com/joaosouz4dev/lensmoo-crash-fix` (local copy) | MIT | Research on an E13C-1 unit, fw 1.0.2 | Chip ("Shenju W20") and camera sensor notes, button guide. Already used. |
| S3 | `github.com/shenjudev/UNIWatchMate-Android-Sample` (commit `9a8ab5f`, 2025-08-25) | **None stated** (all rights reserved) | **Shenju's own** published sample app and API reference (Dokka) for its "UNIWatchMate" watch/glasses SDK | Feature names and their order (§2.2), find-device payload, music-control types, reboot/reset API, custom-data (`0x2B`) handling, W20/W30 chip names. Facts only. |
| S4 | `github.com/shenjudev/UNIWatchMate-ios-Sample` | None stated | The same SDK for iOS; public Swift interface of `SJWatchLib` | Device-info JSON field list (`chip_mode`, `hard_ver`, `prod_date`, `lang`…), feature-bit order 0-22, switch types. Facts only. |
| S5 | `github.com/htangsmart/TopStepComKit` | MIT | A third company (TopStep) wrapping several watch SDKs, including the Shenju one (`SJCoreImp`, `TSSJGlasses`) | Shows the glasses feature set the Shenju SDK exposes to partners. Read through search snippets only (see 1.3). |
| S6 | `shenjugroup.com` product pages | Public web page | Shenju's chip catalogue | The **W20** SoC: Bluetooth 5.4 dual-mode, RISC32 CPU, hardware **H.264 and JPEG** codecs, DVP camera port, 24-bit audio ADC/DAC, LCD controller, SD/eMMC, USB 2.0, sensor hub; sold for "smart glasses and smartwatches". |
| S7 | `github.com/dlwlsrnjs/custom_smart-time-pro` (search snippet only) | None stated | Decompiled code of a *different* vendor's watch app (SMA) | Only to confirm that `offline_asr_auth` is a common watch-industry "offline voice recognition licensed" flag. Not read further. |

### 1.3 Limits met

- The GitHub API in this session only serves repo-scoped calls for configured repositories. `users/shenjudev/repos`
  and `repos/htangsmart/...` were **refused**; those steps were stopped, not worked around. Org contents were found
  with `search/repositories` and `search/code` instead (both allowed); TopStep files were read only as search
  snippets. The two `shenjudev` repos had been cloned (public `git clone`) into the scratch area before that
  refusal; nothing from them is in this repo.
- The binary SDK libraries in S3/S4 (`.aar`, `.framework`) were **not** opened or decompiled. The URN (4-digit
  node) for each high-level API is therefore still taken from S1 only.

### 1.4 The big picture (INFERRED from S1-S6)

- The glasses run Shenju's **W20** Bluetooth SoC (S2, S6). Shenju sells the same chip for watches, and ships one
  phone SDK ("UNIWatchMate", device model `SJ_WATCH`) for both. That is why `1001` and `7100` describe a watch
  (screen 320×380, dials, contacts, heart rate): the glasses firmware is built from the watch template. INFERRED,
  now with the vendor's own sample as the source of the template (S3, S4).
- So the "XK" protocol is Shenju's own, not a BES/JieLi/Actions SDK. No other open project speaks it; S1 and S2 are
  still the only open implementations.

---

## 2. What is new

### 2.1 The `0x2B` frame at sign-in asks for a reply (new, INFERRED)

S3's sample app treats every custom-data push whose first byte is `0x2B` by its **second byte, a command id**:
id `01` means *the device wants an answer*, and the sample answers one byte, `01` = success (`00` = failure);
id `02` means *no answer needed*.

Our sign-in frame is head `0x2B` with payload `01 10 03 F0 60 00 00` (SEEN). Its first payload byte is `01`, so
by S3's rule **the glasses are waiting for a success/failure answer we never send**. INFERRED. That would also
explain why the frame looks the same every time (it is the glasses asking, not data). The exact wire bytes of
the answer are not public (the SDK wraps them). GUESS: an app-side `0x2B` frame in the layout of `rf/05` F13
(`01 00 <seq>` …) carrying `01`. Not safe to try until the layout is known (§3, row `0x2B`). Effect of answering:
UNKNOWN; most likely it lets the vendor's cloud-AI session start, which we don't use.

### 2.2 `7100` bit names, confirmed by Shenju's own sample (new)

S3's sample numbers its "Device Features List" 1 to 61 in a fixed order, and S4's public `SJWatchFunctionsModel`
lists the first 23 in the same order. Both match S1's bit map (bit = list number − 1), with two corrections:

- **Bit 27 is "Bluetooth calling"** (S3 `supportBleDell`, shown as "call bluetooth"), not "BLE delete" as S1 has it.
  Bit 28 is "show the Bluetooth-calling switch".
- **Bit 59 = map navigation, bit 60 = compass** per S3 (S1 puts them at 64/65). S3 is the vendor's own and newer.

The bit *order* is now backed by two sources plus Rick's unit (bit 22 preview = 1, 23 video transfer = 0,
27 BT calling = 1 matches working HFP, 47 language = 1 matches working `2420`, 49 app volume = 0 matches "no volume
node"). The *values* are still the watch template (heart rate = 1 on glasses with no sensor). INFERRED.

Rick's `7100` mask `FF FF 4B 0A 5F A3 0D 04 00…` decoded (LSB-first, SEEN bytes):

| Set (1) | Clear (0) |
|---|---|
| 0 weather, 1 sport, 2 heart rate, **3 camera remote**, 4 notifications, 5 alarm, 6 music transfer, 7 contacts, **8 find device**, 9 find phone, 10 app view, 11 call ring, 12-14 haptics, 15 raise to wake, 16 SpO2, 17 blood pressure, 19 sleep, **22 camera preview**, 25 dial market, **27 Bluetooth calling**, 32-36 goals and reminders, 38 auto heart rate, 40 multi-sport, 41 fixed sport type, 45 alarm notes, **47 app sets language**, 48 widgets, 50-51 heart-rate alerts, **58 reboot** | 18 blood sugar, 20 e-book, 21 slow mode, **23 video file transfer**, 24 payment code, 26 unfold notification, 28 BT-call switch, 29 emergency contact, 30 favourite contacts, 31 quick reply, 37 wash hands, 39 REM, 42-44, 46 world clock, **49 app sets volume**, 52-57, 59 navigation, 60 compass |

Bold = the bits that mean something on glasses. Keep the rule from `HARDWARE-MAP.md` §9.3: log it, never gate a
feature on it.

### 2.3 Other facts from S3/S4/S5

- **Find device** (S3 `findWatch` / `stopFindWatch`): payload is a ring count (0 = ring until stopped) and a ring
  time in seconds; the device can also send "stop find" itself. Nodes per S1: `5110` `5120` `5210` `5220`
  (find device / find phone). Which of the four is "start find device" is UNKNOWN; GUESS `5110` start, `5120` stop.
- **Music control** (S3): device → phone pushes `PLAY`, `PAUSE`, `PLAY_PAUSE`, `NEXT_SONG`, `PREV_SONG`,
  `VOLUME_UP`, `VOLUME_DOWN`, `MUSIC_REQUEST` (node `5410` per S1). The vendor sample turns each into an Android
  media key. On a watch these come over SPP; on our glasses no `5410` has ever been SEEN.
- **Reboot** and **factory reset** are separate SDK calls (S3 `reboot()` / `reset()`). Their nodes are not in any
  public source. Reset is destructive.
- **Device info** (S4): the full `1001` model also has `chip_mode`, `hard_ver`, `prod_date`, `lang`,
  `total_memory`/`remain_memory`, `ble_name`, `alipay`, `spo2`. Rick's unit did not send `chip_mode`/`hard_ver`
  (SEEN, not in the T13 list), so the board revision can't be read that way.
- **Switch settings** (S4): five on/off switches, `ring`, `notifyShake`, `crownShake`, `systemShake`, `bright`
  (= the `1017` bits, S1 adds `isMuted`). S1 found writes have no effect on glasses.
- **Camera settings** (S4): "camera" and "flash" setting types; S3 has front/back camera and flash mode. These are
  the *watch* camera-remote (the phone's camera, shown on the watch). No flash or second camera on the glasses.
- **Glasses feature set** a partner gets (S5, TopStep's wrapper of the Shenju SDK): video preview start/stop/status,
  audio recording start/stop/status (`Unknown`/`Inactive`/`Active`), take photo, storage info, media counts.
  Nothing beyond what the app already does.
- **Video**: S3's v1.0.6 note gives the phone-side H.264 encoder a mode for **W20** vs **W30** chips at about
  350 kbit/s; our live stream is 340-440 kbit/s (SEEN). INFERRED: the W20's fixed H.264 profile is the same one
  in both directions.
- `offline_asr_auth = 1`: S7 shows the same flag in another watch vendor's SDK as "offline speech recognition
  supported/licensed". Fits `HARDWARE-MAP.md` §9.5 (on-glasses keyword spotting). Wake phrase: still UNKNOWN, no
  public source names one.

---

## 3. Node and command table

"Safe to try" = YES only if the step is read-only or fully reversible and can't erase, reset, change firmware or
unbind. Nodes the app already uses well are left out (see `PROTOCOL-NOTES.md`).

| Node | Purpose | Payload (if documented) | Status on E13C-5 | Confidence | Safe to try |
|---|---|---|---|---|---|
| `1017` | Sound/haptic switches (5 bits) | Read: action 1, none; reply 4-byte mask | Not read yet | DOC (S1, S4) | **YES** (read only) |
| `5712` | Memory info | Read: action 1; JSON `total_memory`/`remain_memory` | Only in full-size probe | DOC (S1) | **YES** (read) |
| `5770` | Storage capacity | Read: action 1 | Not logged | DOC (S1) | **YES** (read) |
| `1007` | Date-time / time sync | Write: date, time, time zone, timestamp | INVALID_URN on other units | DOC | **YES**, read (action 1) only |
| `2600` | Do-not-disturb window | Read action 1 | Not tried | DOC (S1), watch | **YES** (read) |
| `4110` | Alarms | Read action 1 | Not tried | DOC (S1), watch | **YES** (read); no writes |
| `2420` | Prompt language | Write action 2, tag NUL-padded to 6 B | Read SEEN (`en`) | DOC | **YES**: write `zh-cn`, hear a prompt, write `en` back |
| `5110`/`5120` | Find device (ring the glasses) / stop | Ring count (0 = until stopped) + seconds; byte layout GUESS `[count][seconds]` | Not tried; bit 8 = 1 | DOC (S1, S3) | **YES** (reversible: a sound). Expect INVALID_URN |
| `5210`/`5220` | Find phone (glasses → phone) / stop | Push | Never SEEN | DOC | Listen only |
| `5410` | Music control (glasses → phone) | Push: control type | Never SEEN | DOC (S1, S3) | Listen only |
| `C101` | Touch / assistant trigger | Push | Never SEEN here (only `C107`) | DOC | Listen only; **never send** (INVALID_URN) |
| `0x2B` cmd `01` | Device asks for an answer (§2.1) | Answer: 1 byte `01` success / `00` fail; envelope UNKNOWN | Frame SEEN every sign-in, never answered | INFERRED (S3) | **Not yet** (layout unknown). Log only |
| `1004`, `4700` | Notification push / settings | `appPackage`, `title`, `content`, `dateTime` | INVALID_URN / silent on other units | DOC | Not useful (no display, no TTS of it) |
| `4410`/`4420` | Weather / location | Watch data | — | DOC, watch | NO value; skip |
| `3100`-`3300` | Watch dials | — | — | DOC, watch | **NO** (writes into flash) |
| `2100`-`2500`, `4230`-`4900`, `B001`-`B004` | Sport, personal info, units, contacts, HR, sleep, widgets, prayer | — | — | DOC, watch | Skip (watch only) |
| `A000`/`A001` | Raw sensors | — | Not implemented (S1) | DOC | Skip |
| `102E` bindType 3 | Disconnect cleanly | Same layout as bind | Not tried | INFERRED | YES, but the app has no need |
| `102E` bindType 5 | Power off | Same layout | Not tried | INFERRED | Only by hand, with confirmation (reversible: press to power on) |
| `102E` bindType 4 | Unbind (removes pairing) | + account id | — | DOC (S1, live) | **NO** (destructive) |
| reboot | Restart the glasses | Node UNKNOWN | bit 58 = 1 | DOC (S3 API) | NO: node unknown, don't guess |
| reset | **Factory reset** | Node UNKNOWN | — | DOC (S3 API) | **NO — DANGEROUS** |
| `102A` `102C` `5610` `5620` `1030`-`1032` | OTA / firmware | — | — | DOC | **NO — can brick** |
| `7400` | Delete stored media | — | — | DOC | **NO** (erases) |
| `9000`/`9001`, `1008` | Media-transfer control, SDK settings | — | `9001` INVALID_DATA (S1) | DOC | NO (meaning unknown) |

Things that have **no** node in any source: volume (bit 49 = 0, use AVRCP), LED, wake-word on/off, video
resolution, voice-prompt mute, Wi-Fi.

---

## 4. Safe device tests (one Diagnostics pass)

All read-only or immediately reversible. Each request gets a timeout; no answer means "unknown", not "failed".
Some nodes answer only once per session or only inside the setup order (S1), so the reads go **right after the
existing T13 setup reads**, before anything else.

| # | Step | What it tells us |
|---|---|---|
| R1 | Read `1017` (action 1, no data) | The 4-byte switch mask; whether a wake-word or mute bit exists (`HARDWARE-MAP.md` T19) |
| R2 | Read `5712` and `5770` | Memory/storage on a no-storage unit; confirms `noStorageDevice` |
| R3 | Read `1007`, `2600`, `4110` (action 1 each) | Whether the watch time, DND and alarm modules exist in fw 1.0.0 (expect `fmt 04` INVALID_URN) |
| R4 | Log every `0x2B` frame with its cmd id (byte 1 of payload) | §2.1: `01` = waits for an answer, `02` = none |
| R5 | Listen 2 minutes for `5410`, `5210`, `C101`, `C107`, `5760` while Rick taps, double-taps, long-presses and uses the rear button | Which events exist on this unit |
| R6 | Media keys: turn on Settings › "media keys always", then tap the touch pad 5 times, 5 s apart | §5: AVRCP keys or not |
| W1 (opt-in) | `2420` write `zh-cn`, press the photo button once (prompt plays), write `en` back, press again | Prompt language really switches; reversible |
| W2 (opt-in) | `5110` with count 1, 3 s; then `5120` | Whether "find my glasses" rings; expect INVALID_URN. Reversible |

Never in this pass: `0x2B` answers, `102E` types 3/4/5, `3100`-`3300`, `7400`, OTA nodes, reboot or reset guesses.

**4.2:** this pass is built as Diagnostics › Full glasses test (`FullTest.kt`, `FullTestScreen`), together with T1, T4,
echo and photo timing. `XkGlasses.testRequest` sends only what `SafeNodes.allowed` permits (the R1-R3 reads; W1 and W2
only when chosen on the screen), so nothing above can be sent from it.

---

## 5. The 3-second A2DP play bursts (~30 in Rick's latest log, SPP up, no touch pushes)

**Judgement: these are most likely the glasses sending AVRCP media keys (a tap = play/pause), and Android
playing a short sound because of them, not the glasses' own voice prompts.** INFERRED, confidence medium.

Why:

1. The glasses' voice prompts are made on the glasses. They don't need the phone, and they don't start the phone's
   A2DP stream. `ACTION_PLAYING_STATE_CHANGED` = PLAYING means the *phone* streamed audio to the glasses.
2. Android keeps an A2DP output running for about **3 s** after the last sample before it goes to standby. A
   steady 3 s burst is the signature of the phone playing something very short (a click, a sub-second clip, a
   music app that starts and is stopped) and then idling. Rick's bursts are always ~3 s.
3. With the SPP link up and no `C101`/`C107` pushes, the tap had to go out another way. AVRCP passthrough is the
   only other control path the glasses have (`PROTOCOL-NOTES.md` §5, S1 `HARDWARE.md`). S3's sample turns watch
   music commands into the same media keys, so the family does think of taps as play/pause.
4. The app's `MediaSession` (`HardwareKeys.kt`) is only active during voice chat unless the "always" setting is on.
   When it isn't the media-button session, Android sends the key to whichever app played last, or restarts the
   last media app, which plays briefly. That gives the burst.

What would prove it wrong: the bursts keep coming with the app's session active and no
`Key from the headset: …` line logged. Then the glasses start the stream themselves (some sinks do), and it is a
prompt or tone routed through A2DP.

How the app should catch them:

- **Hold the session while the glasses are connected**, not only during voice chat (or ask once: "Use the glasses'
  tap for the app?"). Keep logging `onMediaButtonEvent` key codes (T1 already does).
- **Become the media-button session for real.** Since Android 8 the system picks the session of the app that
  *played audio most recently*; `STATE_PLAYING` alone isn't enough if another app played after us. The app should
  play a short silent clip (a few hundred ms of zeros through `AudioTrack` or `MediaPlayer`, usage media) when it
  takes the keys and after any other app's playback ends. Cheap, and it is the standard way.
- **Correlate**: log `AudioManager.registerAudioPlaybackCallback` changes (which usage/content type started) next
  to each A2DP PLAYING line, and `isMusicActive`. A burst with a new media player = a media app answered the key.
- Map `KEYCODE_MEDIA_PLAY_PAUSE` / `HEADSETHOOK` to the same action as a touch (start/stop voice chat), and
  `NEXT`/`PREVIOUS` to the swipe actions once T1 learns them.
- Ignore a key within ~300 ms of an app-sent SPP command, so the app doesn't react to its own audio.

Test R6 in §4 settles it in one run.

---

## 6. What was tried, and what is left

- Tried: every distinctive string in the brief on GitHub code and repo search; the vendor's own GitHub org; a
  partner SDK (TopStep); the chip maker's site; FCC search. Result: one new primary source family (Shenju's own
  SDK samples, S3/S4), one partner wrapper (S5) and the chip identity (S6).
- Not found anywhere public: a NovaSight P3 manual, an FCC filing for the E13C-5, a wake phrase, the reboot/reset
  nodes, the `0x2B` answer layout, firmware images.
- Left for later, only with Rick's say-so: answering the `0x2B` cmd `01` once the layout is known; a "Power off the
  glasses" button behind a confirmation.
