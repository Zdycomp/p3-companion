# Next iteration plan: lean app, Compose Material 3, faster answers

Written 2026-12-04 against 4.2.4 (versionCode 22), with 4.2.5 still in progress. Read only: no code was changed.
Rick's request: "Build the next iteration of the app using Jetpack Compose Material 3 and cut anything that doesn't work
and quicken the response time."

Evidence used, and how each verdict is labelled:

- **WORKS**: proven on Rick's E13C-5 (fw 1.0.0) with a moto g 2025: the device logs (`docs/LOG-*.txt`), the T13 results
  (`docs/HARDWARE-MAP.md` §9), the CHANGELOG notes from his tests, and the known device results in the brief (taps as
  media keys, Opus mic, 640x480 photos in about 5.7 s, 320x240 live view at 30 fps, Gemini STT, phone voice fallback).
- **DOESN'T WORK**: a device result says no (no Wi-Fi, 5110/5120 and 5770/1007 unsupported, no full-size photos over
  Bluetooth, only 320x240 live view, 2B frame not answered, Gemini TTS needs billing, SupRevolt server never deployed,
  piped audio to the recognizer failed twice, 57A0 refused, no storage on the glasses).
- **UNPROVEN**: in the code and unit tested, but no device log shows it working.

Recommendations: **KEEP** (in the main UI), **HIDE** (Settings › Advanced, off by default or reached only by voice),
**CUT** (deleted from the app; the code stays in git history).

Rick's follow-up: "Find what doesn't work at all. Then fix that first. Continue the process exactly this way until all
features work. Tighten up and restylize the settings options and the user interface." Section 0 is that work order,
sections 1-3 are the audit, the speed work and the Compose plan, and section 4 is the new Settings and the UI style.

Also read: the 4.2.5 notes at the top of `CHANGELOG.md` (in progress: Gemini STT 15 s limit and one retry, Gemini's
voice blocked 12 h after a billing refusal, the glasses' voice button `5760`, Full test step timing) and
`docs/FIRMWARE-RESEARCH.md` (no firmware newer than 1.0.0 found; updates only through LensMoo, so no hardware limit
below can be fixed by a firmware update from this app).

---

## 0. Work order: fix what doesn't work, prove the rest, repeat

The loop, run once per release until section 0.2 is empty:

1. Take the top of the "Doesn't work at all" list (0.1). Fix the root cause, or CUT it when the hardware makes it
   impossible. Nothing new is added while this list has an item that can be fixed.
2. Ship, then run the one device pass (0.2) on Rick's glasses. One button, one shared report.
3. Every UNPROVEN item that passes moves to WORKS. Every item that fails moves to the top of 0.1 with the failure from
   the report as its evidence. An item that is skipped twice for lack of a setup (no billing, no Claude key) stays
   HIDE and leaves the pass.
4. Repeat from 1. Done when 0.1 holds only CUT items and 0.2 is empty.

### 0.1 Doesn't work at all (ranked: what Rick hits most first)

| Rank | What | Root cause (evidence) | Fix |
|---|---|---|---|
| 1 | Voice on the glasses' data-link mic stalls or fails when Gemini is busy | One 60 s read timeout restarted by every byte, no overall limit, no retry; 4.2.4 Full test: Ogg Opus 503 "busy", WAV fallback took 51,302 ms (CHANGELOG 4.2.5) | 4.2.5 (in progress): 15 s hard limit, one retry, spoken "Gemini is busy". Then 2.3: phone recognizer first for phone and call-audio mics, glasses audio sent inside the chat request (one round trip, not two), thinking off for transcription, keep-alive |
| 2 | Gemini's voice (every reply tried it first, then fell back) | The Google AI key has no billing; Gemini TTS models refuse unbilled keys (4.2.4 Full test "Gemini TTS refused for billing"); retry window was 60 s | 4.2.5: 12 h block after a billing refusal. Next: default **off**, block until the key changes, Advanced › "Gemini's voice (needs billing on your Google account)" with a test button. Phone voice is the voice |
| 3 | Voice commands by free speech, and the glasses' data-link mic, with Claude chosen as the AI | The app sends function tools only to Gemini (`askAi`: `tools = … provider == GEMINI`), and Claude takes no audio (`TRANSCRIBE_MODEL` is Gemini) | Claude stays in Advanced; when chosen, transcription still uses the phone recognizer (or Gemini when a Gemini key exists), the offline matcher still runs first, and Settings says plainly that "do things by talking" needs Gemini |
| 4 | Record video on the glasses (button, voice, `record` tool) | `57A0` refused with status 03; `7110` says no storage device; `5713` counts stay 0 (LOG-11-23, HARDWARE-MAP §9) | CUT. Video is recorded on the phone from live view (UNPROVEN, 0.2 step P9) |
| 5 | Import tab (copy from the glasses' drive) | No storage on the glasses; the pogo connector is charge-only (HARDWARE-MAP rows 22, 24) | CUT |
| 6 | Full-size photos, "Find full-size photos" | The firmware sends 640x480 JPEGs over Bluetooth only; album and stored-transfer nodes (`7200`, `7310`, `7600`) are silent (FULL-RES-PLAN, HARDWARE-MAP row 23) | CUT. Sharper results only from stacking (burst, HIDE) |
| 7 | Higher live-view quality, "Try higher quality" | Every `5720` variant gives 320x240; `[02]`/`[03]` give no video (LOG-11-25-v360) | CUT. Pin Smooth `[01]` |
| 8 | Wi-Fi screen, joining or waking the glasses over Wi-Fi | No Wi-Fi on the glasses (no node, none found in scans; HARDWARE-MAP row 29) | CUT, with the Wi-Fi permissions |
| 9 | Find my glasses by making them ring (`5110`/`5120`) | The E13C-5 answers status 04, not supported (`GlassesInfo.E13C5_UNSUPPORTED`) | CUT the ring. The phone-made tone over the glasses' speaker stays HIDE and is checked in 0.2 step P15 |
| 10 | Scan with SupRevolt | The server was never deployed, so every scan fails | CUT from the app; it comes back only with a deployed server (the SupRevolt project) |
| 11 | Glasses audio piped into the phone's recognizer | The recognizer service ignored `EXTRA_AUDIO_SOURCE` twice (3.4 phone mic, 3.6 data link: ERROR_NO_MATCH); `pipeState` UNUSABLE | CUT. Glasses data-link audio goes to Gemini (works) |
| 12 | Gesture rows that never fire: touch-pad `C107` tap, double, long, swipes; `MEDIA_PREVIOUS`, `MEDIA_DOUBLE`, `MEDIA_LONG`; voice-dial key | The E13C-5 sends every touch as AVRCP `PAUSE` or `NEXT` (4.2.0-4.2.5 Full tests) | CUT the rows; keep the key logging |
| 13 | "Use the mic when the glasses start it" (a `0x1F` stream the glasses open themselves) | Never seen in any log; the glasses' button shows up as `5760` instead (4.2.5) | CUT; the 4.2.5 voice button replaces it |
| 14 | Probes with no answer: `5770`, `1007`, `2B` frame decoding, `2420` round trip, `7100` gating | Unsupported or no reply on this unit (HARDWARE-MAP §9) | CUT |
| 15 | Snapshot (JPEG) live mode, ack-strategy search, 6 s auto probe | Video works with `PER_FRAGMENT`; the fallbacks are from before it did | CUT; one plain re-open instead |
| 16 | Firmware update from this app | Not possible safely; only LensMoo's own update screen (FIRMWARE-RESEARCH) | Never in the app; About says "Firmware updates: LensMoo" |

After items 1-3 are fixed, everything left in 0.1 is a CUT: the hardware or a missing server makes it impossible.

### 0.2 UNPROVEN: one device pass to prove the rest

One pass, about 15 minutes, run from **Advanced › Device check** (the 4.2.4 Quick check grown to cover the steps
below). It speaks each prompt, waits for the result, marks PASS / FAIL / SKIPPED, logs the timings in 2.8, and ends
with one Share button. Setup: glasses on and connected, Gemini key set, phone on the media volume Rick uses, outside
or near a window for step P16.

| Step | Item (section) | What Rick does | PASS when |
|---|---|---|---|
| P1 | Background link, reconnect (1.2) | Lock the phone 30 s, fold and unfold the glasses, unlock | Connected again within 10 s, no tap needed |
| P2 | Tap → talk on each mic: phone recognizer with partials, glasses call audio (SCO), glasses data link (1.4) | Tap once, say "what time is it"; the pass switches the mic between three tries | Each route: words heard, answer spoken; logs key → mic open → transcript → first audio |
| P3 | Voice button `5760` (4.2.5) and photo button double press (1.4) | Press the voice button once; then double-press the photo button | A voice turn starts once (no double run); the double press shows what it sends |
| P4 | Rear button repeat / stop (1.4) | Ask "say a long sentence", press the rear button while it speaks | Speech stops; a second press repeats the answer |
| P5 | Barge-in, clean up the mic, pause live view to listen (1.4) | Talk over a long answer | Answer stops and the new question is heard |
| P6 | What am I looking at (double tap) with and without live view; look with me (1.3, 1.5) | Double tap at a labelled object; then open live view and ask "what is this" | The answer names the object; with live view the photo is the live frame (no 5.7 s wait) |
| P7 | Ask about a photo, one-shot translate, live web answers (1.4) | "Describe my last photo"; "how do you say thank you in Spanish"; "what's the weather today" | Three spoken answers; the web answer names a source |
| P8 | Photo while live view is open (T14) and self-timer (1.2, 1.3) | In live view press Take photo; then "take a photo in 5 seconds" | Photo saved whole, live view comes back; timer photo saved after 5 s |
| P9 | Record live view to MP4 with sound, save the last 30 s (1.3) | In live view: record 10 s; then "save that" | Two playable clips in the gallery |
| P10 | Live sharpen, keep the last 16 pictures, sharp snapshot, burst (1.3) | Turn each on in Advanced, take one of each | Each saves a picture; the report keeps the fps with sharpen on (FAIL below 20 fps) |
| P11 | Voice memo (1.2) | "Start a memo", speak 5 s, "stop the memo" | A playable recording |
| P12 | Flashlight, timer, alarm, volume (1.8) | "Flashlight on", "set a timer for one minute", "volume up" | Each happens on the phone |
| P13 | Remember this, ask my memory; parking, where am I (1.5) | "Remember my room is 412", "what's my room number"; "I parked here", "where did I park" | Correct spoken answers, the map opens |
| P14 | Inspection log, blur faces (1.5) | "Log this: test"; with blur on, ask about a photo with a face | Log entry with photo and place; the sent picture has the face blurred (shown in the report) |
| P15 | Find my glasses tone (1.5) | Put the glasses down, say on the phone "find my glasses" | Tone heard from the glasses, volume restored after |
| P16 | Low battery alert, app lock, hide in Recents (1.6) | Report reads the threshold; lock and reopen the app | Lock asks for the fingerprint; Recents shows a blank card |
| P17 | Gemini's voice (only when billing is on) and Claude (only with a Claude key) | — | SKIPPED unless set up; two skips and they stay Advanced-only and leave the pass |

Each FAIL moves to the top of 0.1 for the next release with the report line as evidence; each PASS moves the item to
WORKS and, where section 1 says HIDE only for lack of proof (P6, P8, P11, P13), it can come back to the main UI.

---

## 1. Feature audit

### 1.1 Screens (today: 5 tabs + 9 extra screens)

| # | Screen | Evidence | Verdict | Recommendation |
|---|---|---|---|---|
| S1 | Import tab (copy from the glasses' drive, `MediaImporter`, `ImportScreen`) | Pogo connector is charge-only; `7110` says `noStorageDevice`; `5713` counts stay 0 (HARDWARE-MAP rows 22, 24) | DOESN'T WORK | CUT |
| S2 | Gallery tab | Photos save and open (LOG-11-23 "Saved photo, 71 KB") | WORKS | KEEP |
| S3 | Glasses tab | Connect, sign in, battery, photo (every log) | WORKS | KEEP, becomes Home |
| S4 | Assistant tab | Voice chat with Gemini STT and phone voice | WORKS | KEEP |
| S5 | Settings tab | Plain prefs | WORKS | KEEP, trimmed (1.6) |
| S6 | Diagnostics screen | Tools listed in 1.7 | mixed | HIDE (Advanced), trimmed |
| S7 | Live view screen | 29.7-30.2 fps, 0 dropped (LOG-11-25-v340/v360) | WORKS | KEEP |
| S8 | About / What's new | Plain text | WORKS | KEEP as one Settings row |
| S9 | SupRevolt screen (`SupRevolt*`) | Server never deployed | DOESN'T WORK | CUT from the app (the `server/` folder can stay in the repo) |
| S10 | Conversation screen (two-way live translation, sessions, `ConversationService`) | No device run; depends on back-to-back STT that is slow on Gemini | UNPROVEN | CUT (one-shot translate stays in Assistant) |
| S11 | Wi-Fi screen (`WifiScreen`, `WifiControl`, `WifiFinder`, `WifiMath`) | The glasses have no Wi-Fi; phone Wi-Fi tools don't help the glasses | DOESN'T WORK | CUT (with the Wi-Fi permissions) |
| S12 | Hardware tests screen (T1-T19) | One-off experiments, results already written into HARDWARE-MAP | done | CUT |
| S13 | Features screen (4.2 grab-bag) | See 1.5; almost all UNPROVEN | UNPROVEN | CUT as a screen; survivors become Settings › Assistant rows or Advanced opt-ins |
| S14 | Full glasses test screen | Produced the tap map (4.2.0, 4.2.2 runs) | WORKS | HIDE (needed only for new glasses or firmware) |

### 1.2 Glasses tab contents

| Item | Evidence | Verdict | Recommendation |
|---|---|---|---|
| Pair new glasses (scan, connect) | Paired and connected in every log | WORKS | KEEP (in Setup) |
| Connect / Disconnect / Refresh | Every log | WORKS | KEEP |
| Glasses key setup (from a bug report, snoop log, LensMoo app info, Developer options) | Rick signed in with it | WORKS | KEEP (Setup flow only) |
| "Without your key the glasses answered" card, Test without key (`probeWithoutKey`) | One-off probe | done | CUT |
| Device and battery card (`1001`, `1003`, push every ~6 min) | LOG-11-23 battery lines, T13 | WORKS | KEEP (status chip on Home) |
| Take photo (`57B0` → `57B1` → `7320` → `7300` ×n → `7500`) | 54-75 KB, 640x480, about 5.7 s | WORKS | KEEP |
| Self-timer (phone-side countdown) | No log | UNPROVEN | KEEP as a photo option (tiny, phone-only) |
| Record video on the glasses (`5780`, `57A0`/`5790`) | `57A0` refused (status 03); no storage on the glasses; T10 never confirmed | DOESN'T WORK | CUT |
| Open last photo | Gallery works | WORKS | KEEP |
| Open live view | Works | WORKS | KEEP |
| Flashlight card + flashlight Quick Settings tile (phone torch) | Phone feature, not the glasses | WORKS (phone) | HIDE: voice command only; CUT the tile and `TorchService` card |
| Voice recorder card (`VoiceRecorder`, `RecorderService`) | No log; uses the headset mic when connected | UNPROVEN | HIDE: voice command "start a memo" only |
| Connection log card | Used for every report | WORKS | HIDE (Advanced) |
| Tips card | Text | n/a | CUT |
| Scan with SupRevolt | No server | DOESN'T WORK | CUT |
| Wi-Fi button | No Wi-Fi | DOESN'T WORK | CUT |
| Photo Quick Settings tile (`PhotoTileService`) | Same photo path | WORKS (path) | KEEP |
| Background link (`GlassesService`, `GlassesWakeReceiver`) | Reconnects in logs | WORKS | KEEP |

### 1.3 Live view

| Item | Evidence | Verdict | Recommendation |
|---|---|---|---|
| H.264 320x240 Baseline, `5720 [01]` (Smooth), ack per fragment | 30 fps, 340-440 kbps, minutes long | WORKS | KEEP; pin `[01]` and `PER_FRAGMENT` |
| Try higher quality / quality probe (`[01 01..03]`, `[02]`, `[03]`) | All 320x240 or no video | DOESN'T WORK | CUT |
| Ack-strategy search (`LiveAckPicker` across 4 strategies) and the 6 s auto probe (`AUTO_PROBE_MS`) | PER_FRAGMENT proven; others never needed | done | CUT the search; keep one re-open retry |
| Snapshot mode (JPEG polling when no video) | Fallback from 3.1, before video worked | obsolete | CUT |
| Rotate / fill, keep screen on, turn off by itself | Phone side | WORKS | KEEP |
| Photo while live view is open (closes preview, shoots, reopens; T14) | T14 not reported | UNPROVEN | KEEP (behaviour, no UI) |
| Live sharpen (per-frame GL/CPU) | No log | UNPROVEN | HIDE, default off (costs frame time) |
| Keep last 16 live pictures + sharp snapshot from live view (`BurstSR`, `liveBurstRing`) | No log | UNPROVEN | HIDE |
| Record live view to MP4 with phone mic (`PreviewRecorder`, `MicAac`) | No log | UNPROVEN | HIDE |
| Save the last 30 seconds (`VideoClipRing`, `ClipProvider`) | No log | UNPROVEN | HIDE |
| Look with me (newest live picture rides on each question) | No log | UNPROVEN | KEEP as part of "What am I looking at" |

### 1.4 Voice, AI and taps

| Item | Evidence | Verdict | Recommendation |
|---|---|---|---|
| Voice chat (tap to talk, session, history) | Works with Gemini STT and phone voice | WORKS | KEEP |
| On-phone recognizer, phone mic | LOG-11-25-v360: "Works: phone mic (heard 'this is the voice test')" | WORKS | KEEP, **default first stage** (2.4) |
| Gemini STT (WAV, Ogg Opus) | Works; slow or busy at times | WORKS | KEEP for the glasses data-link mic and as fallback |
| Glasses Opus mic (`5750`, head `0x1F`, `OggOpus`) | 700 packets decoded; sound after 3873 ms | WORKS | KEEP (needs Gemini) |
| Glasses call-audio mic (SCO) | SCO up in 511-751 ms; 3.4 log recorded -83 dBFS silence | UNPROVEN (mixed) | KEEP only inside the automatic route choice; no manual picker |
| Piped audio into the recognizer (`EXTRA_AUDIO_SOURCE`) | Failed twice (3.4, 3.6); `pipeState` UNUSABLE | DOESN'T WORK | CUT |
| Gemini TTS (Gemini's voice, voice picker, preview) | Needs billing on Rick's key | DOESN'T WORK here | HIDE, default **off** (today it's on and fails first, 2.5) |
| Phone TTS | Works (LOG-11-23 "first audio 1545 ms") | WORKS | KEEP, default |
| Speech rate, pitch, reply language, speak answers | Phone side | WORKS | KEEP |
| Claude as provider | No device log; no function tools, no audio | UNPROVEN | HIDE (Advanced › AI provider) |
| Model name override, history length | Settings plumbing | WORKS | HIDE |
| Gemini model discovery (`refreshGeminiModels`, cached 7 days) | Works | WORKS | KEEP |
| Live web answers (Google Search grounding) | No log | UNPROVEN | KEEP (one switch, default on) |
| Ask about a photo (choose photo, glasses' last photo) | No log, same request as chat with an image | UNPROVEN | KEEP (core use of the camera) |
| One-shot translate ("how do you say", translate mode) | No log | UNPROVEN | KEEP (Assistant) |
| Interrupt by talking (barge-in) | No log | UNPROVEN | HIDE |
| Reply volume follows the noise, "no louder than" | No log | UNPROVEN | CUT |
| Clean up the mic (DSP) | No log | UNPROVEN | HIDE |
| Pause live view to listen | Policy; T6 not reported | UNPROVEN | HIDE (keep default on) |
| Use the mic when the glasses start it (unsolicited `0x1F`) | Never seen | UNPROVEN | CUT (4.2.5's voice-button `5760` gesture replaces it if it proves out) |
| What can I say? (help sheet) | Text | WORKS | KEEP |
| Tap (`MEDIA_PAUSE`) → talk | 4.2.0-4.2.3 full tests | WORKS | KEEP |
| Double tap (`MEDIA_NEXT`) → what am I looking at | Key arrives | WORKS (key) | KEEP |
| Rear button (`MEDIA_PAUSE` + `C101`) → repeat or stop | Full tests | WORKS | KEEP |
| Photo button (`57B1`/`7320`, auto download) | Every photo log | WORKS | KEEP |
| Photo button double press / glasses voice button (`5760`, new in 4.2.5) | Not yet seen | UNPROVEN | HIDE until a log shows it |
| Touch-push gesture rows (`C107` tap, double, long, swipes) | Never arrive on the E13C-5 | DOESN'T WORK | CUT the rows (keep parsing for logs) |
| `MEDIA_PREVIOUS`, `MEDIA_DOUBLE`, `MEDIA_LONG` rows | Don't arrive with current key handling | DOESN'T WORK | CUT the rows |
| Voice-dial key (HFP `AT+BVRA`) | Never seen | UNPROVEN | CUT |
| Glasses taps control (this app / my music app) | 4.2.2-4.2.4 | WORKS | KEEP |
| Media keys always; keep audio link open for taps | Workarounds | UNPROVEN | HIDE |
| Gesture map editor (13 rows) | | | KEEP as 4 rows: tap, double tap, rear button, photo button |
| Wake word / offline commands on the glasses (`offline_asr_auth`) | No event seen (T15/T17) | UNPROVEN | no app feature |

### 1.5 4.2 features (Features screen and their voice commands)

| Feature | Verdict | Recommendation |
|---|---|---|
| What am I looking at (`LOOK`, `ai.look`, `identify`) | UNPROVEN, core | KEEP |
| Find in view / read label / money / color / people ahead / detailed descriptions (separate tools and switches) | UNPROVEN | CUT as separate features; the LOOK question to the model answers all of them |
| Remember this / ask my memory / forget (`MemoryStore`) | UNPROVEN | HIDE (opt-in) |
| I parked here / where am I / directions (`Geo`, `PhonePlace`), feet and miles | UNPROVEN | HIDE (opt-in) |
| Spoken reminders, timers, alarms (Android clock intents, `ReminderScheduler`) | UNPROVEN, phone side | KEEP timers and alarms (clock app); CUT the app's own reminder scheduler |
| Check-in ("check on me in 15 min") | UNPROVEN | CUT |
| SOS text | UNPROVEN, safety-critical | CUT (an untested SOS gives false safety; bring back only with an end-to-end test) |
| Daily briefing, next calendar event, weather, batteries summary | UNPROVEN | CUT |
| Notification reader, VIP (`NotificationReader`) | UNPROVEN | CUT (and its listener service) |
| Log this, inspection log (photo + place + note, export) | UNPROVEN | HIDE (useful on a job site) |
| Save the last 30 seconds | UNPROVEN | HIDE (live view overflow) |
| Step-by-step guides (`guide.*`) | UNPROVEN | CUT |
| Multi-page document reader (`doc.*`) | UNPROVEN; 640x480 pages are hard to read | CUT |
| Meeting recorder and summary (`MeetingService`) | UNPROVEN | CUT |
| Listen for alarms (`SoundWatchService`) | UNPROVEN, battery cost | CUT |
| Blur faces before sending (bystander privacy, `FaceTools`) | UNPROVEN | HIDE |
| Find my glasses (tone over the glasses' speaker, since 5110/5120 are unsupported) | UNPROVEN | HIDE (voice command only) |
| Reply helper (`reply_helper` tool) | UNPROVEN | CUT |
| Announce recording, sound on/off | UNPROVEN | CUT |

### 1.6 Settings

| Setting | Recommendation |
|---|---|
| Theme (system, light, dark), colors from wallpaper, pure black | KEEP (Compose M3 dynamic color) |
| Accent color seeds (`Accent`, the `Tonal` scheme builder in the UI) | CUT from the UI; keep `Tonal` only to build the fallback scheme on API 30 |
| High contrast, text size, reduce motion, vibrate on taps (app-level copies of system settings) | CUT (follow the system's contrast, font scale and animator scale) |
| Open the app on (start tab) | CUT (three tabs, Home first) |
| Connect when the app opens, reconnect after a drop, keep connected in the background | KEEP |
| Connection notification, photo saved notification, low battery alert | KEEP (one Notifications group) |
| Show connection log | HIDE |
| Shutter sound, vibrate when saved, open photo after | KEEP |
| Burst photo settings | HIDE |
| Live view size (display) | HIDE |
| Import when plugged in, photos/videos/voice recordings, keep screen on while importing, file names | CUT (Import is cut) |
| App lock (lock after), hide content in Recents, hide keys completely | KEEP (Privacy) |
| Settings backup and restore (`SettingsBackup`) | HIDE |
| Gemini key entry and AI setup | KEEP |

### 1.7 Diagnostics

| Tool | Recommendation |
|---|---|
| Quick check (1 min) | HIDE (Advanced), keep |
| Share log, connection log | HIDE (Advanced), keep |
| Test voice, play back what the glasses heard | HIDE (Advanced) |
| Full glasses test | HIDE (Advanced) |
| Test live view (probe), try higher quality | CUT |
| Test without key | CUT |
| Hardware tests T1-T19, T13 raw setup logging (`7100`, `2B` hex), T16-T19 | CUT |
| Find full-size photos (`FullRes`, album and stored-transfer probes `7200`, `7310`, `7600`) | CUT (640x480 is the only size over Bluetooth) |
| Prompt language round trip (`2410`/`2420`) | CUT |
| Find device switch (`5110`/`5120`) | CUT |
| `5770` / `1007` reads | CUT |
| Sign-in reads `5712`, `1017`, `2600` (`SignInReads`) | CUT (they also slow the first command, 2.1) |
| Quick fixes (Bluetooth settings shortcuts) | HIDE |

### 1.8 Offline voice commands (`VoiceCommands`, `VoiceRoutes`)

| Commands | Recommendation |
|---|---|
| `glasses.photo`, `glasses.photo_timer`, `glasses.battery`, `glasses.status`, `glasses.connect`, `glasses.live_open`, `glasses.live_close` | KEEP |
| `glasses.burst_photo`, `glasses.sharp_snapshot`, `glasses.live_snapshot` | HIDE |
| `glasses.video_start`, `glasses.video_stop`, `glasses.counts`, `import.start`, `suprevolt.scan`, `nav.diagnostics` | CUT |
| `gallery.last_photo`, `gallery.describe_last`, `gallery.count`, `gallery.delete_last` (spoken confirm) | KEEP |
| `ai.look`, `ai.identify`, `ai.read_text`, `ai.translate_view`, `ai.repeat`, `ai.clear`, `ai.voice_chat_start`, `ai.voice_chat_stop` | KEEP |
| `tr.say_in`, `tr.reply_language`, `tr.start`, `tr.swap`, `tr.set_pair` | KEEP |
| `tr.conversation`, `tr.conversation_stop` | CUT |
| `util.time`, `util.date`, `util.timer`, `util.alarm`, `util.volume`, `util.phone_battery` | KEEP |
| `util.torch`, `rec.memo_start`, `rec.memo_stop`, `rec.status`, `acc.where_am_i` | HIDE |
| `acc.text_size`, `acc.high_contrast` | CUT |
| `set.speak_answers`, `set.speech_rate`, `set.tap_to_talk`, `set.self_timer` | KEEP |
| `nav.tab` (new targets: home, assistant, gallery, settings) | KEEP |
| `meet.*`, `doc.*`, `guide.*`, `brief.run`, `cal.*`, `notif.*`, `sos.start`, `checkin.*`, `sound.*`, `people.ahead`, `color.*`, `ai.money`, `ai.find`, `ai.label`, `ai.detailed`, `set.detailed`, `tr.suggest`, `tr.say_choice` | CUT |
| `mem.*`, `park.*`, `loc.where`, `log.*`, `clip.save`, `look.start`, `look.stop`, `glasses.find`, `set.blur_faces` | HIDE (live only when the opt-in is on) |
| `sys.help`, `sys.yes`/no, `feat.again` | KEEP |

### 1.9 Gemini function declarations (33 today, all sent on every chat turn)

- KEEP always (10): `take_photo`, `live_view`, `get_status`, `glasses` (connect only), `last_photo`, `translate`,
  `set_language`, `set_timer`, `set_alarm`, `set_setting`.
- KEEP but slimmer: `open_screen` (new screen names), `assistant`.
- Only when that opt-in is on: `memory`, `parking`, `location`, `inspection_log`, `save_clip`, `look_with_me`,
  `find_glasses`, `set_flashlight`, `record` (audio only).
- CUT: `scan` (SupRevolt), `notifications`, `meeting`, `task_guide`, `find_in_view`, `read_label`, `document`,
  `briefing`, `sound_alerts`, `identify` (LOOK covers it), `reply_helper`, `reminder` (timers and alarms cover it),
  and the `video` kind of `record`.

Default tool count: 12 instead of 33.

### 1.10 Totals

Counting each row in 1.1-1.7 once (commands and tool lists in 1.8-1.9 follow the features they belong to):

| | Rows |
|---|---|
| KEEP | 46 |
| CUT | 43 |
| HIDE (Advanced or voice only) | 32 |
| No app feature (wake word) | 1 |

Main UI after the cut: 3 tabs, and the Settings screen in section 4. Source files that go away entirely: `ImportScreen`, `MediaImporter`, `WifiScreen`,
`WifiControl`, `WifiFinder`, `WifiMath`, `SupRevolt`, `SupRevoltClient`, `SupRevoltScreen`, `SupRevoltWire`,
`HardwareTestsScreen`, `FullRes`, `ConversationScreen` (and the conversation mode in `Assistant`), `FeaturesScreen`,
`SoundAlerts`, the `MeetingRecorder`/`SoundWatch`/`NotificationReader` parts of `FeatureServices`, and in the end
`Ui.kt` and the View screens (section 3). Their unit tests go with them.

---

## 2. Latency budget

Numbers marked **log** come from Rick's device logs. Numbers marked **est.** are estimates from the code path and
typical Android, Bluetooth and HTTPS figures; measure them with the existing `Voice timing:` log line plus the stage
stamps proposed in 2.8 before and after each change.

### 2.1 App start → connected

| Stage | Today | Source |
|---|---|---|
| Process start, `MainActivity.onCreate` constructs all 14 `Screen` objects, builds nav and shell, then starts the connection | 0.4-1.0 s cold | est. |
| RFCOMM open, last winner first (`prefs.linkMethod`) | 79 ms on ch8-secure; 0.5-2.8 s when sdp-secure is tried first; +0.7-1.5 s sleep per failed attempt | log (LOG-11-23) |
| Session `0001`/`0002`, `102E` bind + `BIND_SETTLE_MS` 300 ms, `7110`, `1001`, `1003` | 0.8-1.5 s | log + est. |
| `5713` counts (always 0 on this unit) | up to 1.5 s timeout | code |
| Background sign-in reads `5712` (2.5 s timeout, answers late), `1017`, `2600` (1 s each) on the **same single-thread `io`** that runs photos and live view | blocks the first command for up to 4.5 s | code (`XkGlasses.io`, `signInFactsLater`) |

Speedups:
- **Cut the sign-in reads and `5713`** (1.7): the first photo or live view after connecting no longer waits behind them.
  Saves up to 4.5 s on a command given right after connect (0 otherwise), and 0.1-1.5 s of every connect.
- Start `reconnectSaved()` before building any UI (the Compose `setContent` happens after), and build screens lazily.
  Saves 0.1-0.3 s to "connected".
- Keep the last-winner order; drop `sdp-insecure` (never wins on this unit) so a failed connect gives up 12 s sooner.

### 2.2 Tap → listening

| Stage | Today | Source |
|---|---|---|
| AVRCP key reaches the app | 50-100 ms | est. |
| `RearButtonFilter`: a `MEDIA_PAUSE` waits `holdMs` = 350 ms to rule out the rear button's `C101` (the rear button has an action by default) | 350 ms on every tap | code (`HardwarePolicy.kt` 300-330) |
| Mic open: phone recognizer (create, bind, start) | 0.2-0.5 s | est. |
| Mic open: glasses call audio (SCO) | 0.51-0.75 s, +0.4 s probe if unproven | log (v360) + `MicCapture.PROBE_MS` |
| Mic open: glasses data link (`5750` Opus) | first sound 3.0-3.9 s | log ("sound after 3873 ms") |

Speedups:
- **Start at once, cancel if `C101` follows**: begin the voice turn on the `MEDIA_PAUSE` down and stop it silently when
  the rear button's `C101` arrives within 350 ms. Saves 350 ms per tap.
- Keep one `SpeechRecognizer` created between turns (destroy only on errors or after the session idles). Saves 0.1-0.3 s.
- In voice chat keep the chosen glasses route warm between turns (SCO linger already 10 s; hold the `5750` stream for
  the session as HARDWARE-MAP §7 item 1 says). Saves 0.5-3.5 s from the second turn on.
- For a single tap with no proven fast glasses route, listen on the phone mic first (0.2-0.5 s) rather than the data
  link (3-4 s).

### 2.3 End of speech → transcript

| Path | Today | Source |
|---|---|---|
| On-phone recognizer: 700 ms completion silence + final result | 0.8-1.4 s | code (`EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS` 700) + est. |
| Gemini STT: VAD end 900 ms (`GEMINI_END_MS`), new TLS connection, upload (WAV about 32 KB/s; Ogg about 2 KB/s), full Flash model with default thinking, no streaming | 2-5 s; 4.2.4 Full test: Ogg got 503 "busy", the WAV fallback took 51,302 ms | code + est. + CHANGELOG 4.2.5 |

4.2.5 (in progress) caps each transcription at 15 s and retries a busy answer once; that stops the 51 s stall but
still leaves two network round trips per turn.

Speedups:
- **On-phone recognizer first** for the phone mic and call-audio routes (it already worked on this phone), with partial
  results shown and the offline command matcher run on each partial, so "take a photo" fires on the partial without
  waiting for the final result. Gemini STT only for the data-link mic, or when the phone recognizer returns no match.
  Saves 1-3.5 s per turn on those routes.
- **One request instead of two for glasses audio**: send the Ogg Opus clip as an `inline_data` audio part of the chat
  request itself (with the tools), and ask for the transcript in a parallel, non-blocking request for the screen and the
  history. Saves the whole STT round trip: 1.5-4 s.
- Thinking off for transcription (`thinkingConfig`, see 2.4). Saves 0.3-1.5 s on models that think by default.
- After the first word, end of speech at 700 ms instead of 900 ms for chat (keep 900 ms for translation). Saves 0.2 s.

### 2.4 Transcript → first answer text

Today (`Assistant.askAi`, `AiClient.askWithTools`): Gemini `streamGenerateContent` with all 33 declarations, the
tools system prompt, up to 12 history messages, `prefs.geminiTextAuto` (the newest full Flash; `pickText` skips Lite),
no `thinkingConfig`, and a new HTTPS connection per request because every call ends with `conn.disconnect()`
(`AiClient.kt` lines 162, 304, 337, 354). Typical first text 1.5-3.5 s (est.; LOG-11-23 measured 1545 ms to first
audio for an **offline** command, which shows the TTS half alone).

Speedups:
- **HTTP keep-alive**: drop `conn.disconnect()` after a fully read body (close the stream instead), so Android's pooled
  connection is reused for STT, chat and TTS. Saves one TCP+TLS setup per request: 150-400 ms each, 2-3 requests per
  Gemini turn, so 0.3-1 s per turn. Also open a warm connection (a cheap `models` GET or a HEAD) when a voice turn
  starts, so the first request of the session doesn't pay it either.
- **Thinking off or minimal for voice turns**: `generationConfig.thinkingConfig` with `thinkingBudget: 0` on 2.5-family
  models, the lowest `thinkingLevel` on newer ones (decide by the model id from discovery; keep a no-config fallback if
  the API refuses it). Saves 0.5-2 s to first token.
- **Smaller model for spoken turns**: let `pickText` keep a Flash-Lite id as `geminiFastAuto` and use it for voice
  chat and function routing, full Flash only for photo questions (vision) and when the Lite answer is a refusal.
  Saves 0.2-0.6 s.
- **Trim the tools to 12** (1.9) and the tools prompt with them; add feature tools only when that opt-in is on. Fewer
  input tokens (prefill) and fewer wrong calls. Saves 0.1-0.3 s.
- History: keep 12 messages but cap each stored answer at about 400 characters for the request. Saves a little prefill.
- Keep: model discovery is already cached for 7 days; the offline matcher already runs before the model.

### 2.5 Answer → first audio

Today: `prefs.geminiVoiceOn` defaults to **true**, so with a Gemini key every answer first opens a Gemini TTS
stream; on Rick's key it fails (billing), and only then does the phone voice start (`Speech.beginStream` →
`onFail` → `startAndroid`). The failure is remembered for `GEMINI_RETRY_MS` = 60 s only, so any answer more than a
minute after the last pays it again. Answers are already split into sentences (`SentenceSplitter`), and the phone TTS
is warmed at Assistant start. A 350 ms lead-in silence is added when the call link was let go less than 1.2 s ago.

| Stage | Today | Source |
|---|---|---|
| Failed Gemini TTS round trip (new TLS + error) | 0.3-0.8 s on most answers | code + est. |
| Phone TTS start of the first sentence | 0.2-0.5 s | est. |
| Bluetooth A2DP start, plus lead-in after SCO | 0.15-0.3 s, +0.35 s | est. + code (`leadIn`) |

Speedups:
- **Phone voice by default, and remember a billing or permission refusal** (403, 429 with a billing message) until the
  key changes or the owner presses "Try Gemini's voice again" in Advanced. Saves 0.3-0.8 s per answer. 4.2.5 (in
  progress) already blocks Gemini's voice for 12 h after a billing refusal; the next step is default off and no expiry.
- Speak the first clause sooner: let the splitter release at a comma or after about 60 characters for the first piece
  only. Saves 0.2-0.5 s on long first sentences.
- Answer on the route already open (stay on call audio for the reply when the question came over call audio) to skip
  the 350 ms lead-in and the SCO → A2DP switch.

### 2.6 Photo capture (about 5.7 s today)

`57B0` → `57B1` is about 3 s inside the glasses (shutter and encode, not controllable), `7320` announce, then 5-6 parts
in about 1.15 s (log), `7500`, save to MediaStore. If live view is open, it is closed first (`closePreviewNow`) and
reopened after. The command waits behind any queued `io` work (2.1).

Speedups (mostly felt, not measured):
- Haptic and "Got it" the moment `57B1` arrives, and show the newest live frame as a placeholder when live view was
  open. Feels 1-2 s faster.
- Cut the sign-in reads (2.1) so a photo right after connect starts at once.
- Do the save, thumbnail and any enhancement after the photo is shown, on a separate executor (not `XkGlasses.io`).
  Saves 0.1-0.3 s to the photo on screen.
- Burst stays an Advanced opt-in (each extra shot is another 5.7 s).

### 2.7 Live view open

`5720 [01]` → `5710 01` (about 1 s, longer when `5710 02` says busy), then the first IDR picture; the decoder is made
when the SPS arrives; a saved ack strategy is reused; if no video comes in 6 s an automatic probe runs.
First picture: 1-2 s (est.).

Speedups:
- Configure `MediaCodec` for 320x240 Baseline as soon as the screen opens, in parallel with `5720`, and feed the SPS when
  it arrives. Saves 50-150 ms.
- Send `5720` from the ViewModel when navigation starts, not after the `TextureView` is laid out; attach the surface
  when ready. Saves 0.1-0.3 s.
- Pin `[01]` and `PER_FRAGMENT`; replace the 6 s probe with one plain re-open. Saves up to 6 s in the bad case.

### 2.8 Expected voice turn after the changes

| | Today (est.) | After (est.) |
|---|---|---|
| Tap → listening (phone mic) | 0.6-0.9 s | 0.25-0.6 s |
| End of speech → transcript | 0.8-1.4 s phone, 2-5 s Gemini | 0.5-1.0 s phone (partials), 0 extra for glasses audio (one request) |
| Transcript → first text | 1.5-3.5 s | 0.5-1.2 s |
| First text → first audio | 0.6-1.6 s | 0.3-0.7 s |
| **End of speech → first audio** | **about 3-10 s** | **about 1.3-2.9 s** |

Add stage stamps to the existing timing line so this table can be filled from a log: key down, mic open, first
speech, end of speech, transcript, request sent, first token, first audio.

### 2.9 Top latency wins, ranked

1. One request for glasses audio, phone recognizer with partials for the others (2.3): 1.5-4 s per turn.
2. Thinking off or minimal for voice and STT (2.4): 0.5-2 s per turn.
3. HTTP keep-alive and a warm connection (2.4): 0.3-1 s per turn.
4. Phone voice by default and a remembered Gemini TTS refusal (2.5): 0.3-0.8 s per answer.
5. Start the turn on the key down instead of after the 350 ms rear-button window (2.2): 0.35 s per tap.

Also worth it: cut the sign-in reads (up to 4.5 s for a command right after connect), Flash-Lite for spoken turns
(0.2-0.6 s), 12 tools instead of 33 (0.1-0.3 s), decoder ready before `5720` (0.05-0.15 s).

Most of these are logic changes in `AiClient`, `AiWire`, `Assistant`, `Speech`, `HardwarePolicy` and `XkGlasses`,
independent of the UI. They can ship in the first, View-based release (3.6 step 1), and each has a JVM test.

---

## 3. Compose Material 3 architecture

### 3.1 Screens (7 destinations instead of 14)

| Destination | Contents |
|---|---|
| **Home** (tab) | Status chip (connected, battery, charging), Take photo (big), Live view, Talk, last photo, a setup card when there's no key or no pairing |
| **Live view** (full screen, from Home) | Video, shutter, rotate and fill, close; overflow shows Advanced opt-ins (sharpen, save clip, record) only when on |
| **Assistant** (tab) | Conversation list, a large mic FAB, ask about a photo, one-shot translate, "What can I say?" |
| **Gallery** (tab) | Lazy grid, photo viewer with share and delete, details |
| **Settings** (top-bar action) | Connection, Glasses buttons (4 rows), Voice and AI (key, voice, language, rate), Photos, Notifications, Privacy, Appearance, Advanced, About |
| **Advanced** (from Settings) | Device check (0.2, the grown Quick check), Test voice, Full glasses test, logs and share, opt-ins (1.3-1.5 HIDE rows), Gemini's voice, AI provider, model, history, backup |
| **Setup** (first run, or from the Home card) | Pair, key (bug-report flow), quick test |

Navigation: a `NavigationBar` with Home, Assistant, Gallery; Settings as a top app bar action. No navigation library:
a sealed `Route` and a small back stack (`mutableStateListOf<Route>`) in the activity's ViewModel, `BackHandler` to
pop, and `AnimatedContent` between routes. Deep links from intents (`ACTION_PHOTO`, `ACTION_LIVE`, `ACTION_VOICE`,
`ACTION_GLASSES`) map to routes in one function. Edge to edge with `enableEdgeToEdge()` and `Scaffold` insets.

### 3.2 State holders

Allowed libraries only: Compose (BOM), Material 3, `activity-compose`, `lifecycle-viewmodel-compose`.

- `GlassesViewModel(app)`: gets the existing `XkGlasses.get(context, prefs)` singleton, registers its `Listener`, and
  on each callback sets `MutableStateFlow<GlassesUi>` to `GlassesUi.from(glasses)`. Actions call the existing methods
  (`connect`, `takePhoto`, `openPreview` …). Removes the listener in `onCleared`.
- `AssistantViewModel(app)`: the same around `Assistant` (its `Listener`, `phase`, `partial`, the line lists).
- `SettingsViewModel(app)`: `Prefs` plus `SharedPreferences.OnSharedPreferenceChangeListener` → `StateFlow<SettingsUi>`.
- `GalleryViewModel(app)`: MediaStore queries on a background thread → `StateFlow<List<PhotoItem>>`.
- `AppViewModel`: the route back stack, snackbar messages (`Channel`), permission requests in flight.
- Composables read with `collectAsState()` (no `lifecycle-runtime-compose` needed) and get the ViewModels with
  `viewModel()`.
- The mapping functions (`GlassesUi.from`, `AssistantUi.from`, `SettingsUi.from`) and every reducer live in plain
  Kotlin files outside the `ui` package, with no androidx imports, so the local typecheck and the JVM tests cover them.

### 3.3 Reuse of the existing non-UI code

Unchanged: `XkGlasses`, `XkProtocol`, `LiveStream`, `LiveAck`, `H264`, `VideoPipeline`, `PreviewRecorder`, `MicAac`,
`GlassesMic`, `OggOpus`, `MicCapture`, `VoiceChain`, `VoiceRoutes`, `Speech`, `GeminiSpeech`, `GeminiVoice`,
`Assistant`, `AiClient`, `AiWire`, `FnCalls`, `VoiceCommands`, `MediaKeys`, `HardwareKeys`, `HardwarePolicy`,
`GlassesService`, `Prefs`, `QuickCheck`, `FullTest`, `BurstSR`, `PhotoStats`, `JpegInfo`, `ImageEnhance`.

Needs a small seam: `FeatureRunner` and `CommandRunner` take `MainActivity` (about 110 `a.` uses). Add an
`interface AppHost` with exactly the calls they make (`snack`, `toast`, `withMic`, `show(route)`, `prefs`, `glasses`,
`assistant` …); the old `MainActivity` implements it first, the new Compose `MainActivity` later. Their logic stays
as it is. `LiveViewScreen` (UI) is replaced; `VideoPipeline` and the rest of `LiveView.kt` above it are kept.

Replaced: `Ui.kt`, the 14 `*Screen` classes, the bottom nav in `MainActivity`, `Themes`, the `Accent` picker. `Color.kt`
`Tonal` stays only to build a fallback `ColorScheme` on API 30.

### 3.4 Theme and dynamic color

```kotlin
@Composable
fun P3Theme(dark: Boolean, dynamic: Boolean, pureBlack: Boolean, content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    var scheme = when {
        dynamic && Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        else -> FallbackScheme.from(Tonal, dark) // the existing seed math, API 30
    }
    if (dark && pureBlack) scheme = scheme.copy(background = Color.Black, surface = Color.Black)
    MaterialTheme(colorScheme = scheme, content = content)
}
```

Typography and shapes are M3 defaults; font scale, contrast and motion come from the system.

### 3.5 Live view inside Compose

- `AndroidView(factory = { TextureView(it) })`, created once per Live view visit inside `remember`, with a stable
  `Modifier` so recomposition never recreates it. TextureView (as today) keeps the transform matrix for rotate and fill
  (`ViewMath`) and `getBitmap()` for snapshots and the 16-picture ring.
- `SurfaceTextureListener` → `onSurfaceTextureAvailable` hands `Surface(st)` to `VideoPipeline`;
  `onSurfaceTextureDestroyed` detaches it and returns `true`. `DisposableEffect(Unit)` closes the preview (`5720 [00]`)
  when the destination leaves.
- The ViewModel sends `5720 [01]` and configures the decoder when navigation starts (2.7), independent of the surface.
- The fps line and status overlay are Compose `Text` over the `AndroidView` in a `Box`, updated from a `StateFlow`
  at most 4 times a second, so video frames never trigger recomposition.
- `FLAG_KEEP_SCREEN_ON` via `DisposableEffect` on the activity window when the setting is on.

### 3.6 Build changes

```kotlin
// build.gradle.kts (root)
plugins {
    id("com.android.application") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.1.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.21" apply false // must equal the Kotlin version
}

// app/build.gradle.kts
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    compileSdk = 35
    defaultConfig { minSdk = 30; targetSdk = 35 }
    buildFeatures { compose = true }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.06.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.1")
    testImplementation("junit:junit:4.13.2")
}
```

- Kotlin 2.1.21: the Compose compiler is the Kotlin plugin `org.jetbrains.kotlin.plugin.compose` 2.1.21 (on Maven
  Central, checked); no `composeOptions.kotlinCompilerExtensionVersion`.
- BOM: Google Maven (`dl.google.com`) is not reachable from this sandbox, so the newest BOM couldn't be checked here.
  `2025.06.01` (Compose 1.8.x, Material 3 1.3.x) is a known-good floor for compileSdk 35 and AGP 8.7. The code
  specialist should take the newest BOM that is at least 4 weeks old **and** still builds with compileSdk 35 and
  AGP 8.7.3; newer AndroidX releases (Compose 1.9+, activity 1.11+) ask for compileSdk 36 and AGP 8.9.1+. If that
  route is taken, raise only `compileSdk` (and AGP); `minSdk 30` and `targetSdk 35` stay, so runtime behaviour doesn't
  change.
- `MainActivity` extends `ComponentActivity` (needed for `setContent` and `viewModel()`); the `REQ_*`
  `onActivityResult` codes move to `rememberLauncherForActivityResult` contracts one screen at a time.
- Release builds: turn on R8 (`isMinifyEnabled = true`, `shrinkResources = true`) for the APK Rick installs; Compose
  debug builds are noticeably slower to start and scroll. Keep the reflection in `XkGlasses.reflect`
  (`createRfcommSocket` on a framework class, unaffected) and check `org.json` and `SharedPreferences` keys survive.
  CI builds `assembleDebug` today: add `assembleRelease` with the same signing key.
- The README's "no libraries" line and `THIRD_PARTY_NOTICES.md` change with this (Apache 2.0 AndroidX notices).

### 3.7 Verification: typecheck harness, CI and JVM tests

- The local harness (`/home/user/p3/typecheck`) compiles `app/src/main/java` against `android-all` from Maven Central
  only; Compose and AndroidX aren't there (and Google Maven is blocked here). So:
  - Put every Composable and ViewModel under `com.zdycomp.p3companion.ui` (one folder,
    `app/src/main/java/com/zdycomp/p3companion/ui/`).
  - Exclude that folder in the harness: `sourceSets.main { kotlin.exclude("com/zdycomp/p3companion/ui/**") }`.
    Everything else (protocol, voice, AI, prefs, the `*Ui.from` mappers, `AppHost`) keeps typechecking locally.
  - Nothing outside `ui/` may import `androidx.*`; a grep in CI enforces it.
- Compose UI is verified by the CI build (`./gradlew testDebugUnitTest assembleDebug`, plus `assembleRelease`) and by
  Rick on the device. No UI tests are added (they'd need more libraries).
- JVM tests: the 535 existing tests stay in `app/src/test` and keep running in both the harness and CI; tests for cut
  features are deleted with them. New logic (`GlassesUi.from`, route back stack, keep-alive, thinking config, TTS
  refusal memory, speculative tap start, tool trimming, model pick for Lite) gets plain JUnit tests, no Robolectric.

### 3.8 Migration order (releasable at every step)

| Step | Version | What | Risk |
|---|---|---|---|
| 0 | 4.2.5 | Finish the release in progress | — |
| 1 | 4.3.0 | Section 0.1 items 1-3 fixed, every other 0.1 item and section 1's CUT rows removed, section 2's logic speedups, the Device check (0.2), Settings regrouped as in 4.1 (still Views). No Compose yet. | Low; mostly deletions, each speedup has a test |
| 1b | 4.3.x | Rick runs the Device check; its FAILs become the new 0.1 and are fixed first (the section 0 loop) | — |
| 2 | 4.3.1 | Build switch: Compose plugin and dependencies, `MainActivity : ComponentActivity`, `AppHost` seam, harness exclude. UI still the View screens. | Build only |
| 3 | 4.4.0 | Compose shell: `P3Theme`, `Scaffold`, `NavigationBar` (3 tabs), route back stack; each destination hosts the old View screen through `AndroidView` until ported | Medium; interop |
| 4 | 4.4.x | Port one destination per release: Settings → Advanced → Gallery → Assistant → Home and Setup → Live view (last, most hardware-sensitive). Delete each old `*Screen` as it's replaced. | Low each |
| 5 | 5.0.0 | Delete `Ui.kt`, `Themes`, the `Screen` interface and the leftover View code; R8 on for release; README and notices updated | Low |

Each step goes through the Device check (0.2) on the glasses before the next; its FAILs go to the top of 0.1.

---

## 4. Settings and UI style

### 4.1 Settings, tightened

Today: about 40 rows across Appearance, Connection, Photos, Live view, Voice, Import and Privacy, plus 13 gesture rows,
the AI setup card on the Assistant tab and Features switches on their own screen. New: one
screen of 8 short groups, 27 rows, every name a plain description of what happens. Everything else is in Advanced
(4.2) or gone (section 1). "(changed)" marks a default that differs from today.

**Glasses**

| Row | Control | Default |
|---|---|---|
| NovaSight P3 · connected · 76% | Status row; opens Setup (pair, key, forget these glasses) | — |
| Stay connected | Switch. Replaces "Connect when the app opens", "Reconnect after a drop" and "Keep connected in the background" | On |
| Warn when the battery is low | Choice: Off, 10%, 20%, 30% | 20% |

**Glasses buttons** (one row per input that actually arrives; tap a row for a bottom sheet of actions)

| Row | Default |
|---|---|
| Tap | Talk |
| Double tap | What am I looking at |
| Rear button | Repeat or stop the answer |
| Voice button | Talk (4.2.5 `5760`) |
| Photo button | Takes a photo (info only; the glasses do it) |
| Taps control | Segmented: This app / My music app. Default This app |

**Voice and assistant**

| Row | Control | Default |
|---|---|---|
| Gemini key | Set / Change, masked | — |
| Answer language | Choice; replaces "Reply language" | Phone's language |
| Read answers aloud | Switch | On |
| Speaking speed | Slider 0.5x-2x | 1.0x |
| Microphone | Segmented: Automatic / Phone / Glasses. Replaces the route scores and the call-audio and data-link options | Automatic |
| Answers from the web | Switch; replaces "Live web answers" | On |

**Photos and live view**

| Row | Control | Default |
|---|---|---|
| Shutter sound on the phone | Switch | Off |
| Vibrate when a photo is saved | Switch | On |
| Open the photo after taking it | Switch | Off |
| Self-timer | Segmented: Off, 3 s, 5 s, 10 s | Off |
| Keep the screen on in live view | Switch | On |

**Privacy**

| Row | Control | Default |
|---|---|---|
| Lock the app | Choice: Off, at once, after 1 min, after 5 min (merges "Lock the app" and "Lock after") | Off |
| Hide the app in Recents | Switch; replaces "Hide content in Recents" | Off |

**Appearance**

| Row | Control | Default |
|---|---|---|
| Theme | Segmented: System / Light / Dark | System (changed: today Dark) |
| Colors from your wallpaper | Switch (Android 12+; hidden on Android 11) | On |
| Pure black | Switch (dark only) | Off |

**Advanced ›** one row. **About ›** one row (version, what's new, firmware updates through LensMoo, licences).

Dropped from Settings (section 1): accent colors, high contrast, text size, reduce motion, vibrate on taps (the system
settings apply), start tab, connection notification and photo-saved notification (the connection notification is
required for the background service and stays without a switch; photo-saved becomes the vibration), all Import rows,
show connection log, live view size, reply volume follows the noise, "no louder than", the 9 gesture rows that never
fire, voice-dial key, media keys always and keep audio link open (Advanced), "Use the mic when the glasses start it".

### 4.2 Advanced (one level, one screen)

| Group | Rows |
|---|---|
| Check and share | Device check (0.2), Test voice, Full glasses test, Connection log, Share log, Bluetooth quick fixes |
| Experiments (each off; a row says "not proven on your glasses yet" until 0.2 passes it) | Remember things, Parking and where am I, Inspection log, Save the last 30 seconds, Record live view, Sharpen live view, Keep the last 16 live pictures (changed: today on), Burst photo, Blur faces before sending, Find my glasses tone, Voice memo, Flashlight by voice |
| Voice | Gemini's voice (needs billing) with voice picker and test, Interrupt by talking (On), Clean up the mic (On), Pause live view to listen (Off) |
| AI | Provider (Gemini / Claude), model override, how many earlier messages to send (12) |
| Keys | Media keys always (Off), Keep audio link open for taps (Off) |
| Settings file | Back up, Restore, Hide keys completely (Off) |

### 4.3 UI style (Material 3)

- **Color**: dynamic color from the wallpaper on Android 12+ (`dynamicLight/DarkColorScheme`); on Android 11 a
  fallback scheme from the existing `Tonal` math with the app's current default seed. Pure black swaps `background`,
  `surface` and `surfaceContainer*` to black in dark theme. Status uses roles, not raw colors: connected =
  `primary`, connecting = `tertiary`, disconnected or failed = `error`, low battery = `error` on `errorContainer`.
- **Type**: the M3 type scale with the system font and font scale. Screen titles `titleLarge`; Settings group
  headers `titleSmall` in `primary`; row titles `bodyLarge`, row descriptions `bodyMedium` in `onSurfaceVariant`;
  the battery and fps numbers `labelLarge` with tabular figures; assistant answers `bodyLarge`.
- **Spacing**: 4 dp grid. 16 dp side margins, 8 dp between items in a card, 12 dp between cards, 24 dp before a
  group header, 48 dp minimum touch targets, 56-72 dp list rows (M3 `ListItem` heights). One column on phones; no
  horizontal scrolling.
- **Shapes**: M3 defaults (cards 12 dp, buttons full rounding, sheets 28 dp top corners).
- **Components**:
  - `NavigationBar` with 3 items (Home, Assistant, Gallery), icons from the app's own vector drawables
    (`painterResource`; no extra icon library).
  - Home: `TopAppBar` with a Settings action; an `ElevatedCard` for the glasses status (name, battery, connect /
    disconnect as a `FilledTonalButton`); a large `Button` "Take photo" and an `OutlinedButton` "Live view"; the last
    photo as a rounded thumbnail; a setup `Card` in `secondaryContainer` only when setup is unfinished.
  - Assistant: a `LazyColumn` of messages (yours right-aligned on `primaryContainer`, answers left on
    `surfaceContainerHigh`), the live partial transcript in italics, and a `LargeFloatingActionButton` mic whose
    container shows the phase (listening `primary`, thinking `tertiary`, speaking `secondary`) with a
    `LinearProgressIndicator` while thinking.
  - Gallery: `LazyVerticalGrid` (3 columns, 2 dp gaps), full-screen viewer with a bottom action row.
  - Live view: full bleed, black background, controls in a translucent bottom bar (`surfaceContainer` at 70%), the
    shutter as a `LargeFloatingActionButton`, the fps line as a small `AssistChip` that hides after 3 s.
  - Settings and Advanced: `LargeTopAppBar` that collapses on scroll; rows are `ListItem` with a trailing `Switch`,
    choices open a `ModalBottomSheet` of radio rows, 2-4 options use `SingleChoiceSegmentedButtonRow`, speed uses
    `Slider` with steps.
  - Feedback: `SnackbarHost` for results ("Photo saved", "Glasses connected"); `AlertDialog` only for destructive
    actions (delete photo, forget glasses, restore settings).
- **Motion**: M3 defaults; `AnimatedContent` fade-through between destinations; nothing animates when the system
  animator scale is 0.
- **Accessibility**: every icon button has a `contentDescription`; status changes are announced with
  `LiveRegionMode.Polite`; touch targets stay 48 dp at the largest font scale.
