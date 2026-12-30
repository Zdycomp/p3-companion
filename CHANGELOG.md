# Changelog

## 4.8.1 (versionCode 31)

Rick's ask (Dec 30): fix only errors, add nothing. App only; the glasses' protocol and link code are unchanged.

- Buttons: `StyledButton` set its padding before its background, and the `InsetDrawable` background replaced it with 0 at
  the sides. The padding is now set after the background.
- Assistant, both keys saved: "Answers in English" got 0 dp beside the two-line status chip and wrapped into 18 lines
  (288 dp). It now sits under the chip.
- Setup steps: the row was baseline-aligned to the number, which pushed the last line about 2 dp out of the row.
- Settings › Advanced: removed the second copies of read aloud, Gemini's voice (switch, voice, retry), speed and message
  history. The Speaking speed slider in Settings now moves in 0.1 steps, as the removed one did.
- Tap to talk: the second switch is gone. A button mapped to Talk shows "Nothing" while tap to talk is off (voice command),
  and choosing Talk turns it back on.
- Names: "Glasses tab" and the title "Glasses" are "Home", as the tab says; "Reply language" is "Answer language".
- Pure black is hidden while the theme is Light. Video lengths no longer follow the phone's number format.
- The published build is not debuggable.
- Build: the signing key restored from `SIGNING_KEYSTORE_B64` was ignored (Gradle looked in `XDG_CONFIG_HOME`), so 4.6.0,
  4.7.0 and 4.8.0 each had a different key and none could install over another. `ANDROID_USER_HOME` now points to it.
  4.8.1 needs the old app uninstalled once; later versions install over it.

## 4.8.0 (versionCode 30)

Rick's ask (Dec 30): "Build the wake word". From the LensMoo iOS log study (FINDINGS §1.4, R1).

- On connect the app reads the glasses' wake word switch (`C10A`, action 3) right after `7100`, as LensMoo does, and
  logs it ("Wake word on the glasses: on/off").
- Settings › Glasses › "Wake word on the glasses": shows the switch as read. Flipping it sends `C109` `[01]`/`[00]`
  and reads `C10A` back; both are logged. Nothing else ever sends `C109`.
- Wake handling: the wake event's frames aren't known, so the likely ones start one voice turn, like a tap (glasses'
  mic first, phone fallback, Claude/Gemini as before): `0x1F` mic audio starting after 3 s of none, and any unmapped
  `C1xx` push. `5760 = 1` with no app command keeps running the voice button's action and blocks a second turn. Never
  during a turn, voice chat or memo; one turn per wake (10 s). Works with Tap to talk off; not in the background.
- Head `0x1F` mic frames are parsed at all times (before, only while the sniffer ran, so an unasked stream was lost).
- Device check W1 "Wake word": reads the switch, shows the phrase to try ("Hey NovaSight" is a guess; use LensMoo's
  Voice Wake-up screen or the manual), listens 20 s. PASS when a voice turn starts from a glasses event; FAIL lists
  every `C1xx`, `5760`, `1F` start, `2B` and unknown frame seen, with times.
- Full glasses test reads `C10A` too (safe list); `C109` is on no list.
- `0x2B` is still never answered or sent (the vendor cloud login is not implemented).
- Request builder unchanged: `[len BE2][00]` equals LensMoo's `[format 00][len LE2]` for these nodes.
- Docs: PROTOCOL-NOTES §5 (`C10A`/`C109` valid with action 3 on the E13C-5), HARDWARE-MAP §9.5.

## 4.7.0 (versionCode 29)

Rick's ask (Dec 22): move the app to gemini-4-hydrogen. App only; the server is unchanged.

- Gemini answers use `gemini-4-hydrogen` (the default, and the automatic pick whenever the key's model list has it;
  otherwise the newest current Flash). A model typed in AI setup is still used as typed.
- Thinking: hydrogen gets "low" for voice turns and transcription (it has no "minimal"). Transcription leaves 2,048
  tokens of room for that thinking on top of the words.
- Writing down speech: Gemini's transcription model first, then a current Flash-Lite, then hydrogen. The retired
  `gemini-2.5-flash-lite` fallback is gone.
- Speech (TTS) stays on the 3.8 Flash speech models; hydrogen gives text only.
- The app never picks a deprecated model (2.5, 2.0, 1.5 and older, gemini-4-argon).
- First start of 4.7.0: an automatic chat model moves to hydrogen, a deprecated automatic model is dropped, and the
  model list is read again.

## 4.6.0 (versionCode 28)

Rick's asks (Dec 20): "Sharpen the image whatever way you can ... let's make it a dynamic shot", and "make the
settings count and stop using so many different parameters and so many different options."

**Sharper pictures** (measured on a 320x240 test scene through a simulated H.264 stream; numbers are PSNR dB /
SSIM / MTF50 in cycles per pixel, higher is better; see `SharpenTest.kt`)
- Live view: the decoder hands pictures to the app. Each is cleaned, edge-sharpened with a noise and halo limit
  (`LiveClear.kt`), then drawn with a bicubic GPU shader (Android 13+). 4.5.0 plain stretch 20.09 / 0.793 / 0.245,
  now 21.18 / 0.836 / 0.390. Grain in flat areas 2.4 (old live sharpen 8.8). Over 28 ms a picture for 3 s turns it
  off and logs why.
- Sharp shot ("dynamic shot"): button plus voice command, last 12 live pictures (8/12/16) into one 640x480 picture in
  the gallery, time logged. 16 pictures: 23.23 / 0.883 / 0.487 (4.5.0: 23.11 / 0.881 / 0.481), and about 2.5x
  faster on the same test (0.3 s against 0.8 s on a PC). From 320x240 on a PC: 8 pictures 0.55 s, 12 0.64 s,
  16 0.77 s.
- Photo and snapshot Enhance: noise-matched denoise, Lanczos 2x, 10 rounds of deblur for the camera's own blur, halo
  clamp. Photo 18.70 / 0.729 / 0.178 to 19.35 / 0.743 / 0.255. Snapshot ("2x + Sharpen" 20.69 / 0.812 / 0.265) to
  22.13 / 0.853 / 0.422. On by default for the saved copy; the original is always kept.
- AI: "What am I looking at" takes a new photo by default; from live view it gets a clean 2x picture, JPEG 90, no
  extra sharpening.
- Dropped: CLAHE as a default, the snapshot "2x + Sharpen" path, and the old screen-space live sharpen.
- Tried and not shipped: merging several live pictures into each shown picture. It gave no gain in the test (the
  stream's own motion compensation already does it), so live view stays single-picture.

**Fewer settings**
- Fine-tuning: 74 rows and 4 presets down to 9 rows (below). The other values are fixed at their 4.5.0 defaults.
- Removed: presets (Default, Fast, Reliable, Battery saver) and the P3T1 share code. Reports no longer end with a code.
  Old backups and settings files still restore; removed keys are skipped.
- The 9 rows: pause that ends a question (0.9 s), keep the glasses' mic ready (Off), mic beep (Off), "What am I
  looking at" uses (a new photo; was the live picture when live view is open), sharpen live view (On, new), Sharp shot pictures (12, new), give up on an answer
  (Off), background taps (On), log detail (Normal; Detailed keeps 2,000 lines and 300 in the report).
- Fixed values (old row, what it did, value; each is the 4.5.0 default):
  - Voice: V1 glasses' mic wait 6 s, V3 pause ends a chat turn 800 ms, V4 nothing said, question 8 s, V5 nothing said,
    chat 12 s, V6 longest question 20 s, V7 phone pause 700 ms, V8 recognizer start wait 4 s, V9 rest between listens
    300 ms, V10 command when heard 350 ms, V11 voice chat idle 1 min, V12 chat misses 3, V13 chat stall 4 s, V14 mic
    rest 10 min, V15 spare battery below 20%, V18 interrupt Normal, V19 echo tail 500 ms, V21 glasses' mic path Data
    link, V22 call audio first sound 4 s, V23 call audio settle 500 ms, V24 mic on key press On.
  - AI: A1 STT budget 6 s, A2 busy retry wait 1 s, A3 audio to Gemini Automatic, A4 transcription model Automatic, A5
    Gemini thinking Lowest, A6 Claude effort Low, A12 Claude thinking Adaptive, A13 Claude caching On, A7 reuse
    connection 10 s, A8 warm-up On, A9 second copy after 2.5 s, A11 photo question limit 60 s.
  - Speech: S2 silence before speaking Off, S3 start speaking after Normal, S4 phone voice after a failure 1 min.
  - Live view: L1 reopen live view after 4 s, L2 no picture after 9 s, L3 live close/open wait 1.5 s, L6 photo wait 12
    s, L7 photo patience Normal, L10 save that keeps 30 s, L11 look with me ends 2 min.
  - Buttons: B1 rear wait 350 ms, B2 rear window 1000 ms, B2M one tap within 300 ms, B3 listen on tap at once On, B4
    voice button ignore 5 s, B4D one press within 1000 ms, B5 claim clip 400 ms, B6 settle after connect 3 s.
  - Connection: C1 reconnect for 3 min, C2 reconnect pace Normal, C3 hands-free wait 4 s, C3E then wait 1.5 s, C4
    connect try limit Off, C4S skip sdp-insecure Off, C5 battery every 10 min, C6 lock grace 10 min, C7 link
    keep-awake 2 s.
  - Device check: G4 step wait 120 s, G5 live view passes at 20 fps, G5W live view measured for 10 s, G6 reconnect
    passes within 10 s.
  - Removed outright: L5 (old live sharpen rate), L9 (burst photo count, now 4), G1 and G2 (log lines kept and in the
    report; now follow log detail: 400 / 80, or 2,000 / 300).
- Also removed: Live view "Sharpen snapshots", "Snapshots at 2x size", "Enhance snapshots" (snapshots are always
  enhanced at 2x); the hidden enhance strength and scale (fixed); Experiments "Sharpen live view" and "Keep the last 16
  live pictures" (built in now). "Save a sharpened copy of each photo" is now on by default.
- Device check: P10 needs a Sharp shot and fails it over 3 s. No separate "Sharpness check": without a printed chart
  there is no honest pass or fail, and the Sharp shot time is the measured part.

## 4.5.0 (versionCode 27)

Rick's ask (Dec 13): make every P3 feature work, use every resource, and add settings that make fine-tuning easier.
Built from FEATURE-AUDIT.md, EXTERNAL-RESEARCH.md and TUNING-SPEC.md (p3-research-2026-12-13).

**Fine-tuning (Settings › Advanced › Fine-tuning)**
- 74 rows in 7 groups: Voice & mic 23, AI & network 13, Speech out 3, Live view & photos 10, Buttons & taps 9,
  Connection 9, Logging and Device check 7. Every default is the value the app used before (`Tuning.kt`).
- Presets: Default, Fast, Reliable, Battery saver. Reset per group or all. Every change is logged.
- Share code `P3T1;…` (copy, share, paste; checked and clamped). The backup file is format 2 and keeps tuning;
  format 1 files still restore.
- Every shared log and Device check report starts with "Tuning: …" (only the changed values) and the report ends
  with the share code.
- Trimmed from the spec: the typed TTS model (it's in Advanced › Assistant options), live view's own picture limits
  (to keep 30 fps safe), the enhance strength (the copy has its own switch), and "Quiet" logging (it would hide
  Device check lines).

**Feature audit fixes**
- Device check: P1 needs a real drop; P2 shows Gemini's words on the glasses' try, tries once more with the voice
  chain off if it fails, and tries call audio when chosen; P3 checks one press = one turn; P4 reads a long passage
  and checks stop and repeat; P5 checks the interrupt and that your words were heard; P6, P7, P12, P13, P14, P16 and
  the new H1 (hold to talk) are measured from the log; P8 checks the timer photo and live view coming back; P10 says
  how long the first picture took and waits for the snapshot and burst; P15 is logged after the tone starts.
  Steps marked by hand say "(marked by hand)" in the report.
- K1 also sends Ogg Opus (the last glasses clip, or a made tone).
- An overall time limit for an answer (off by default), and one "AI: …" line for photo questions (with where the
  picture came from) and translations.
- "What am I looking at" uses the live picture when live view is open.
- Assistant options (hold to talk and the rest) are back in Advanced.
- "Save a sharpened copy of each photo" has its own switch, off by default.
- Cut: the photo button's double press (nothing sends it) and "Keep audio link open for taps" (cost live view frames).
- The raw Dec 6 4.3.0 log was not found in the project files, so it isn't in docs/.

**From the research**
- Gemini thinking is sent per model; a refused setting falls back to "low", then to none.
- Gemini's own transcription model is used first (with the app's command words as vocabulary), Flash-Lite after it.
  Fine-tuning › AI can pick either.
- Gemini's voice falls back to a model that isn't retiring.
- While the glasses' mic streams, a small battery read every 2 s keeps the link awake (Fine-tuning › Connection).
- A media-button receiver catches taps when the app is in the background (Fine-tuning › Buttons, on).
- The glasses' mic opens on the key press, can stay ready between voice-chat turns, and can beep when it starts.
- "Glasses call audio (experimental)" as the glasses' mic, off by default; the Device check tries it when chosen.
- Claude: prompt caching on the tools and instructions, low effort, and a thinking-off choice.
- A short silence before speech when the audio link is cold (0 ms by default).
- Next options, not built: streaming transcription over Gemini's live socket, and Android's on-device speech (ML Kit).

## 4.4.1 (versionCode 26)

Rick said "Yes, build 4.4.1" to fixing all 37 bugs from the Dec 7, 2026 bug hunt (bug-hunt-2026-12-07/REPORT.md).
Numbers below are the report's.

**Voice path (1-6)**
- 1: a 5710 = 02 after the app closed live view no longer marks live view busy (`LivePreviewState.onPush`).
- 2: voice chat on the phone's mic stamps "last heard" on every heard turn, so it no longer ends after 60 s.
- 3: a 429 is busy for that answer only (15 s pause of Gemini's voice), never billing, whatever its text says; only a
  quota of 0 (`limit: 0`) or a 400/402/403 billing refusal locks. The answer text no longer says "billing" after a 429.
  Error details are kept to 600 characters so the quota part is read.
- 4: the glasses' data-link mic is never kept off by its score alone; after two failures in a row it rests 10 minutes
  or until the next connect (`MicCooldown`), then is tried again.
- 5: the transcription "no headers" guard counts from the end of the upload, never closes the first request, and only
  runs on a reused connection: a second request goes out on a fresh connection alongside it and the first answer wins
  (`AiClient.postHedged`). Per-host connection clocks (30), the warm-up stamps its host and runs as often as
  connections go stale (31). The transcription's token cap has 1,024 tokens of room for thinking unless thinking is
  fully off (`SttPlan.transcriptCap`), against "MAX_TOKENS, 0 out".
- 6: a refused or empty Ogg is sent once as WAV (the decoded clip) inside the 6 s, then the phone's recognizer; a saved
  Ogg refusal sends WAV first.

**Device check (7-13)**
- 7: V1 asks "tell me a short fact about the moon", then "and another one"; voice chat is ended before every next
  step; offline command answers count; measured steps time out with a FAIL that says what they looked for.
- 8: a step's watcher runs only for its own step token; a measured verdict counts only for its own step.
- 9: V1-V3 expect Claude only when Claude is the one that answers (Answers from).
- 10: P1 resets its leave/return times when it starts.
- 11: "Hide in Recents" changes the window in place; the run lives in the process (`DeviceCheckRun.active`) and a
  rebuilt screen re-attaches to it.
- 12: P10 counts pictures shown on screen, for 10 s from the first one, and says how sharpening really ran.
- 13: the app logs "Voice memo: saved", "Live view: Recording saved", "Live view: clip saved" and "Find my glasses:
  playing a loud tone" where they happen; P9, P11 and P15 read those.

**Other (14-37)**
- 14: a photo answer (or "how do you say") during voice chat drops only the listening turn. 15: a glasses voice-chat
  turn with no sound for 4 s (link dropped, stream stalled) moves to the phone's mic. 16: a tap sends the glasses' turn.
- 17: a photo part's retry resets the link's media demux. 18: a button photo during an app photo waits for it.
- 19: a new Surface starts from the units since the last key picture. 20: the 2 s key-picture wait covers every path
  and counts from the first drop. 21: a busy open is decided from its reply and says so when it stays busy.
- 22: in the background the rear button's C101 and the voice button's 5760 drop their play/pause. 23: the Full glasses
  test ends before onStop clears the handlers. 24: hold to talk on the phone's recognizer listens again after each
  pause until release. 25: a stop queued before a new glasses mic stream can't stop it. 26: words that name an app
  action don't go to web search. 27: "find my glasses" saves the drop app-wide.
- 28: ending voice chat cancels the phone's recognizer. 29: "clear the chat" by voice says "Cleared." and keeps voice
  chat. 32: "Mic for the next question" uses the real mic plan. 33: the reconnect loop's 3-minute cap holds while
  settling, and the retry count resets only after a link stays up 5 s. 34: recording starts from the last key picture.
  35: MainActivity.onDestroy lets go of the screen on show, its posts and the gallery's threads; the background key
  watcher is per process. 36: compass headings use true north (GeomagneticField declination). 37: the pulsing
  Recording chip animates only while attached.

Tests: EvidenceRegressionTest (4, all failed on 4.4.0) and Bugfix441Test (25); 489 JVM tests pass; server tests pass.
Needs the phone and glasses: see the bugs marked "device" in the 4.4.1 report.

## 4.4.0 (versionCode 25)

Rick's order: "the voice chat and the voice assistant [with] the two keys that I put in their API keys for Gemini and
for Claude are not working correctly at all fix or trash". Evidence: his 4.3.0 glasses log (Dec 6, 03:25-03:38).

**Found (from the log and the code)**
- The 15 s stall: `408` was the app's own time limit (`GeminiStt.TIMEOUT_CODE`, `AiClient.tooSlow`), not an HTTP status
  from Google. A 1.3 s (42 KB) and a 2.0 s (64 KB) WAV both sat the full 15 s, far too long for Gemini to be the cause.
  Suspected (now logged per request): 4.3.0's keep-alive reused a pooled connection the mobile network had dropped
  while idle; a POST written into it never gets an answer. Also confirmed in the request: no answer cap and
  temperature 0 sent to a Gemini 3 model (which can loop below its default temperature), on the full Flash model.
- The Claude key was never called: one hidden "AI provider" (default Gemini) decided everything; Claude also had no
  app functions (`tools = … provider == GEMINI`).
- The glasses' mic over call audio (SCO) was silent on every try (RMS -120/-94 dBFS) although SCO connected in
  81-851 ms; voice chat had its own mic order that put call audio first and sent WAV.
- The glasses' data-link mic worked (212 packets, 4.1 s, peak -25 dBFS): 5750 accepted at once, first Opus packets
  3.5-4.5 s later.
- `MicPick` mapped Settings › Microphone › Glasses to call audio. A tap with live view open closed live view
  ("Closing live view: the mic is starting").
- Gemini's voice: previews played in 0.7-0.9 s; one 429 was read as billing (the app's own 429 wording contains
  "quota") and locked Gemini's voice for 12 h.

**Answers use both keys** (`AiRoute`, `Prefs.aiProvider` now derived)
- Automatic: Claude answers when its key is saved (text, photos and the 12 app functions), else Gemini; Gemini writes
  down the glasses' mic. One key does everything it can. Settings › Advanced › AI › "Answers from: Automatic / Claude /
  Gemini" replaces "AI provider". Questions about today go to Gemini with Google Search when its key is saved.
- Claude tool use: the same 12 (plus opt-in) declarations as Messages API `tools` (`AiWire.claudeTools`), streamed;
  `ClaudeStream` assembles `tool_use` blocks from `input_json_delta` and they run through the existing `FnCalls.plan`
  and command runner (an input that doesn't parse is asked back). `output_config.effort: low` for voice turns on models
  that take it (`ClaudeEffort`), retried without it if refused. Default Claude model `claude-haiku-5-5`; a saved model
  wins. One log line per answer: "AI: Anthropic Claude (model) answered|chose …|failed … in N ms".

**Mic** (`VoicePlan.micOrder`): the glasses' data-link mic (head `0x1F`), then the phone's recognizer, for single
questions and voice chat alike. Call audio is never used. The stream starts at the tap; the screen says "Starting the
glasses' mic…" until sound arrives (`Assistant.micStarting`, up to 6 s, `VoicePlan.FIRST_SOUND_MS`), then "Listening".
Live view open: the phone's mic, and live view stays open (mic and video together on the E13C-5 is unproven, T6).
Voice chat on the phone listens with its recognizer turn after turn; three misses in a row end it.

**Transcription** (`SttPlan`): the glasses' own Opus packets as Ogg Opus (no WAV re-encode), to the newest Flash-Lite
from discovery (`GeminiVoice.pickLite`, `Prefs.geminiSttAuto`; built-in `gemini-2.5-flash-lite`), thinking off, an
answer cap (`maxOutputTokens` 64-400 by length), no temperature 0 on Gemini 3, on its own executor, within 6 s (a busy
answer asked once more inside it). No words in time, or none: the phone's recognizer listens on the phone's mic for
that turn, with the reason in the log ("the app's own time limit, not an error from Google", "HTTP 503 from Google…").
Each request logs its stages: upload done, headers, body, the app's time limit if it fired, HTTP status, finish reason
and token counts.

**Connections** (`AiClient.Pool`, `KeepAlive.stale`/`headerGuardMs`): a pooled connection idle over 10 s is never
reused (a new socket factory, so a fresh connection); the warm-up when the mic opens (Gemini, and Anthropic when Claude
answers) runs on its own threads (4.3.0 ran it on the watchdog thread) and its connection is the one reused; a
transcription with no response headers after 3.5 s is closed and sent once more on a fresh connection.
`setFixedLengthStreamingMode` sets Content-Length and the body stream is closed before reading.

**Speech out**: phone TTS by default (unchanged). Gemini's voice: a 429 is "busy" (phone voice for that answer, no
lock) unless Google's own message says billing or a quota of 0; the log shows the HTTP status and Google's reason.

**Key check**: AI setup shows both keys and models, "Answers from" and "Test both keys" (`KeyTestRun`): Claude text,
Claude app functions ("Open the gallery" must come back as `open_screen(name=gallery)`), Gemini text, and a 2 s tone
clip on the transcription path, each PASS/FAIL with ms and the exact error. Settings: a "Claude key" row (28 rows) and
Advanced › AI › "Test both keys". Device check: new first steps K1 Test both keys, V1 Voice chat, V2 Voice assistant
(the words skip the offline commands so the AI's function is tested), V3 Claude link (both Claude checks, and no voice
turn of the pass answered by Gemini except web answers), each its own line with the reason; P2 no longer tries call
audio; P17 is Gemini's voice only.

**Cut** (code, settings rows, strings and tests)
- Call audio in the voice path: the SCO branches of single questions and voice chat, `NoKey.offlineRoutes` (call audio
  first without a key), `MicPick`, the SCO try in Test voice and the Device check, `Prefs.SpeakThrough` and the
  "Speak through" row, the call-volume sync in voice chat.
- The app's own WAV recording for Gemini (`VoiceClipRecorder`, `listenGeminiMic`, `PhoneFirst.useRecognizer` and
  `fallBackToGemini`): the phone's mic is the recognizer's only; this was the path that stalled 15 s.
- Audio inside the chat request (`AudioInChat`, `askWithAudio`, `Prefs.audioInRequest`) and its parallel transcript.
- "Gemini writes down what you say" (automatic with a Gemini key), "Pause live view to listen", the "AI provider" row.
- Tests removed with them: `AudioInChat`, `MicPick`, `useRecognizer`/`fallBackToGemini`, `offlineRoutes`, speak-through.

**Tests**: 460 JVM tests (new `Voice440Test`, 19: provider routing with both keys, one key and the override; voice
chat, voice assistant and Claude link routing each with its Device check line; Claude tool-use request and streamed and
whole responses; effort; Ogg passthrough framing and request; transcription request shape and model pick; the 6 s
fallback; no call audio in any route; stale connections; Test both keys; 429 is not billing; Settings). Server tests
unchanged (65).

## 4.3.0 (versionCode 24)

Follows `docs/NEXT-ITERATION-PLAN.md`: fix what doesn't work first, cut what can't work on the E13C-5, take the
latency wins, one Device check, and a tightened Settings. The View UI stays; 5.0.0 moves it to Compose.

**Fixed first (plan §0.1)**
- Voice with Claude as the provider: the mic route, recognizer and voice-chat controls work as with Gemini; Settings
  says that doing things by talking (functions, audio in the request) needs Gemini.
- Gemini TTS refused for billing: the phone's voice is used until the Gemini key changes (`TtsBilling` keyed by a
  SHA-256 tag of the key, never the key), said once; Gemini's voice is now off by default and labelled "needs billing".
- Live view: one open with Smooth `[01]`, one plain re-open if no picture in 4 s, then a plain message; the ack picker
  is pinned to per-fragment, the probe ladder and detail steps are gone.
- The glasses' own mic starting by itself is logged and not used (adopting it broke turns).
- About: "Firmware updates: through the LensMoo app".

**Cut (plan §1; code, screens, settings, voice phrases and their tests removed; memories, logs and photos kept)**
- Import over the cable, Wi-Fi (screen, finder, permissions), SupRevolt, recording video on the glasses (5780), the
  glasses' storage and counts (5712/5713), the sign-in fact reads (1017/2600), prompt-language commands (2410/2420),
  the full-resolution probe, the quality probe and snapshot view, Hardware tests (folded into the full glasses test),
  conversation translate, reminders and check-ins, SOS, the notification reader, meetings, guides, the document reader,
  the briefing and calendar, sound alerts, the reply helper, find/label/money/colour/people by voice, the Features
  screen, the start tab, text size, contrast, reduce motion and haptics, the connection and photo notifications'
  options, reply volume, the flashlight tile and its service, the voice-command intent and `IntentGuard` (its only
  internal actions were SOS and the meeting stop).
- Manifest: no Wi-Fi, calendar, exact-alarm, boot or special-use permissions; no USB host feature.
- Tests removed with their features: SupRevolt client/wire, Wi-Fi math/net, full-res, conversation, video quality,
  notification policy, sound alerts, reminders, guides, framing, briefing, SOS, reply helper, colour names, sign-in
  reads, storage, Wi-Fi names, live probe paths, hardware-tests gating, intent guard; table rows for cut voice phrases.

**Kept as experiments (Settings › Advanced › Experiments, all off)**
- Memory, parking and where am I, the inspection log, save the last 30 s, record live view, live sharpening, the last
  16 live pictures (sharp snapshot), burst photo, face blur, the find tone, voice memos, the flashlight by voice. Each
  adds its own Gemini function only when on (`FeatureFns.OPT_IN`).

**Latency (plan §2)**
- `Latency.kt`: `VoiceStamps` logs one "Voice stages" line per turn (key, mic, speech, end, transcript, request, first
  token, first audio; end of speech → first audio).
- Phone recognizer first on the phone and call-audio mics (`PhoneFirst`); a stable partial that is a whole offline
  command ends the listen after 350 ms; Gemini listens only after a recognizer miss.
- Glasses' Opus in the chat request (`AudioInChat`, `AiOptions.audio`), with the transcript fetched in parallel for the
  chat line; a 400/413/415/422/500 falls back to the two-step way for that turn.
- Thinking off for voice and transcription (`Thinking`: `thinkingBudget` 0 on 2.5 Flash, `thinkingLevel` minimal on 3+,
  retried without it if refused).
- HTTPS keep-alive (`KeepAlive`): connections read to the end go back to the pool; a warm-up GET when a turn starts.
- A speculative tap: play/pause that starts a voice turn from idle runs at once; a C101 within 350 ms cancels it
  silently (`RearButtonFilter.key(speculative)`, `Assistant.cancelQuietly`).
- 12 core Gemini functions instead of 33 (`FnCalls.declarations`); stored answers capped at 400 characters in the
  request (`HistoryCap`).
- Settings › Microphone (`MicPick`): Automatic, Phone or Glasses.

**Device check (plan §0.2)**: Settings › Advanced › Device check runs P1-P17, speaks each step, measures what it can
(reconnect, each mic, voice button, rear button, barge-in, photos, clips, live fps, memo), takes Pass/Fail/Skip, and
makes one report (header, every step, voice timings with the median, what to fix first, the log). A step skipped twice
for a missing setup (billing, a Claude key) leaves the pass. Diagnostics' separate checks, Quick check, live and
quality tests and "test without key" are replaced by it.

**Settings (plan §4.1-4.2)**: `SettingsSpec` is one plain model of 8 groups and 27 rows (Glasses, Glasses buttons,
Voice and assistant, Photos and live view, Privacy, Appearance, Advanced, About) and Advanced (Check and share,
Experiments, Voice, AI, Keys, Settings file), drawn by the View screens now and the Compose screens in 5.0.0. Theme
defaults to System; Colors from your wallpaper defaults on; Stay connected, Microphone and Lock the app are single rows.

**Navigation**: `Route`/`RouteStack` and the `AppHost` interface the runners use (the View activity implements it;
Compose will too). Tabs: Home, Assistant, Gallery, Settings.

**CI**: pushes to `next/**` build and run the unit tests; only `main` publishes the "latest" release.

**Tests**: 443 JVM tests (new `Next430Test`: routes, stage stamps, phone-first, audio in chat, mic choice, history cap,
thinking, keep-alive, the speculative tap, the Device check, the Settings spec); server tests unchanged.

## 4.2.5 (versionCode 23)

After the 4.2.4 Full glasses test (Gemini key now set): tap once and long press NOTHING, the double-tap step got
`KEYCODE_MEDIA_PAUSE` @213 ms (held 179 ms) then `MEDIA_NEXT` @5705 ms, the Media keys step FAILED although the guided
steps caught 5 keys (and normal use right after got PAUSE and NEXT), four 5760 pushes (one 5760 00 not started by the
app; 5760 01 also ~3.5 s after the app's 5750 01), Ogg Opus transcription 503 "busy" with the WAV fallback taking
51,302 ms, and Gemini TTS refused for billing.

**Found**
- Confirmed: each guided step closed after a fixed 7-8 s window and kept only the keys inside it; the glasses send a
  key's down 0.2-0.5 s after the press, so the tap's PAUSE landed in the double-tap step (213 ms after it opened).
- Confirmed: the Media keys step FAILED whenever its own window got no key, even when the guided steps had proved the
  keys reach the app's session.
- Confirmed: 4.2.4 treated only an unsolicited 5760 = 1 while the app's mic stream was off as a gesture
  (`PHOTO_DOUBLE_PRESS`); a 5760 00, or one while the stream ran, did nothing.
- Confirmed (the 51 s): `AiClient` had one 60 s read timeout (restarted by every byte) and a 20 s connect timeout per
  request and no overall limit, so a busy Gemini could hold the WAV request for 51 s; a 503/429 was never retried.
- Confirmed: a Gemini TTS billing refusal only paused Gemini's voice for a minute, so every later reply asked again.

**Full glasses test** (`GuidedSteps`, `FullTestScreen`)
- Each guided gesture step shows and speaks its prompt, shows "Now: Tap once. Waiting… N s left", waits until
  something arrives (up to 10 s; the photo button 12 s), then listens 1.5 s more (a held key up to 4 s after its down).
- Every key and push of the pass is kept with its time; a key belongs to the step on screen when its DOWN arrived, or to
  the step that closed at most 1 s before (`GuidedSteps.stepFor`); the step's result waits that second.
- Per step: each keycode with its held ms (and how late, if after the close), "5760: seen/none", other pushes.
- Media keys: says what to do and ends when the taps arrive; when the guided steps already got media keys it asks for
  one more tap and passes either way (`mediaKeyVerdict(provenPasses = true)`), else five slow taps (20 s).

**Glasses voice button** (`VoiceButton`, `Gesture.GLASSES_VOICE_BUTTON`)
- A 5760 state change with no 5750 from the app in the last 5 s is the gesture "Glasses voice button" (Settings ›
  Glasses buttons › More inputs; default `VOICE_TURN`). The app's 5750 on and off are timed in `XkGlasses`.
- One press never runs twice: a media key within 1 s after the voice button is dropped, and a 5760 within 1 s after a
  media key is the same press. Every 5760 is logged with its verdict and the time since the app's last 5750.

**Gemini speech-to-text** (`GeminiStt`, `AiClient.transcribe(timeoutMs)`)
- Busy (503, 429): the Ogg Opus is asked again once after 1 s, then sent as WAV once; refused or empty Ogg goes to WAV at
  once as before; with no Ogg a busy WAV is asked again once. Every request gets what is left of 15 s as a hard limit
  (a watchdog closes the connection; `408` = out of time). Then "Gemini is busy, try again" is said (no phone
  recognizer result is captured on these routes to use instead). Each try and its time are logged.
- The Full test's Gemini step uses the same 15 s limit and busy retry.

**Gemini's voice and billing** (`TtsBilling`, `Speech`, `AiSetup`)
- HTTP 400/402/403/429 with a billing, credit or quota message (the service's own status and message are now kept in
  `AiException.detail`): the phone's Google voice for the rest of the run and 12 h (`Prefs.geminiVoiceBillingUntil`),
  "Gemini's voice needs billing on your Google account; using the phone voice" said once; AI setup shows it with
  "Try Gemini voice again". Gemini text and speech-to-text are unchanged.

**Tests**: `Glasses425Test` (late-key attribution and waiting, per-step lines, the proven media-key step, 5760 voice
button vs app-caused and the 1 s debounce, STT retry/time-limit policy with a fake clock, billing classification and the
12 h cooldown, the kept error detail).

## 4.2.4 (versionCode 22)

After 4.2.3 ("THE COMPANION APP IS AMAZING", then "still issues: voice, taps and live view", no details yet, no Gemini
key set). Investigated from the code (`git diff 432e4c9 bacbb13` and the voice, live view and key paths); what is
confirmed in the code is fixed, what needs the glasses to tell is measured by the new Quick check.

**Found**
- Confirmed: 4.2.3's `OWN` mode looped a silent `USAGE_MEDIA` music clip the whole time the app was on screen (or a
  feature ran), so A2DP streamed without a break next to SPP live video (~350 kbps), the glasses' Opus mic and photo
  transfers, and across call audio (SCO) and speech. Suspected (to measure): fewer live view pictures a second and
  stalls; SCO and speech starting while A2DP streams.
- Confirmed: the session's playback state was set again on every key down and up, with a new time each time (an AVRCP
  play-status report to the glasses for every tap).
- Confirmed: without a key the voice key (`VOICE_CHAT_TOGGLE`, its default) only showed the key message; offline
  commands were skipped when the voice-commands switch was off (so a no-key tap did nothing useful); a missed command
  was written on screen but not spoken.
- Confirmed: a tap in live view left live view (closing the video) for every question.
- Suspected: one press arriving as two play/pause keys (play and pause) started a voice turn and ended it 350 ms later.

**Keys without a loop** (`MediaKeys.audioPlan`, `MediaKeys.audioBusy`, `HardwareKeys`)
- The keys are claimed with one short silent clip (`MediaKeys.CLAIM_MS`, 400 ms, a music stream so Android counts the
  app as the latest player; 4.2.2's clip was "sonification"): when the app takes the keys, comes on screen
  (`reclaim`), or after another app's music started. The session keeps `STATE_PLAYING`; nothing loops.
- The app's own audio stays off the link while it's busy (`MediaKeys.Busy`: call audio, the glasses' mic, a photo,
  voice chat, a voice turn, speech, a recording, live view); a due clip waits for it, except in live view after
  another app's music took the keys. The glasses' and the assistant's changes re-check at once
  (`HardwareKeys.audioCheck`), and every 3 s while the keys are held.
- No clip right after a key (its action, often a voice turn, is about to use the link).
- Settings › Glasses buttons › "Keep audio link open for taps" (`Prefs.keepAudioLink`, off, backed up) brings back the
  4.2.3 loop for phones that need it, still paused while busy.
- The playback state is set only when it isn't already "playing" and active (`MediaKeys.needsPlayingState`), once per
  press (on the down).

**Taps** (`RearButtonFilter`, `MainActivity`)
- A second play/pause within 300 ms of the last is the same press (`RearButtonFilter.mergeMs`).
- A tap in live view keeps live view on screen (as look with me already did); the answer is spoken.

**Without a Gemini key** (`NoKey`, `Assistant`, `MainActivity`)
- `NoKey.action`: voice chat → one offline listen (`VOICE_TURN`), like a tap.
- `NoKey.commandsOn`: offline commands always run without a key.
- The mic chosen for an offline listen is shown (`Assistant.onMicChosen`, `NoKey.listeningLine`); a miss, no speech or
  no working mic is spoken (`NoKey.missLine`, naming the mic).
- `NoKey.offlineRoutes`: the glasses' call-audio mic is tried first for an offline command even before Test voice
  proved it (when the glasses are the headset and the route policy allows; live view, a photo or a fresh link keep the
  phone's mic); its sound probe and the usual scoring decide, so two misses leave it out. Else the phone's mic.

**Diagnostics › Quick check** (`QuickCheck`, `QuickCheckRun`, `Assistant.checkCommand`, `HardwareKeys.testAudioLink`)
- One button, about a minute: live view's pictures a second for 15 s without app audio and 15 s with the audio link
  open; "say: take a picture" (heard, matched offline, spoken back, never run); three guided taps (keys, gestures,
  time after the prompt). One screen (PASS/WARN/FAIL per part and what to do about the setting) and a log to share.

**Also**
- 17 new tests in `Keys424Test` (535 in all); no existing test changed.

## 4.2.3 (versionCode 21)

A fix for the glasses' taps after Rick's 4.2.2 Full glasses test (app on screen, test screen open): a tap and a long
press arrived as nothing, both swipes as `KEYCODE_MEDIA_PAUSE`, a double tap as `KEYCODE_MEDIA_PREVIOUS` (4.2.0:
everything `MEDIA_PAUSE`, double tap `MEDIA_NEXT`), and the media-key step failed with "the keys went to another app"
while the log said the session held them.

**Why** (from the code; the device behaviour is the leading explanation, still to confirm on the glasses)
- The E13C-5 sends play or pause, and next or previous, by the playback state the phone reports over AVRCP. The app
  was only the media player for the 300 ms silent clip when its session started; nothing kept it the player after
  that, so once the phone stopped reporting the app as playing a tap came as `MEDIA_PLAY`, which Android hands to the
  last media app (media resumption), and the double tap flipped to "previous".
- The session had no transport callbacks, so a controller's `play`/`pause` (rather than a key event) did nothing.
- The media-key step's "holds the keys" only meant the session object existed.

**Fix** (`MediaKeys.keyMode`, `HardwareKeys`, `KeyOwnership.featureRunning`, `MainActivity`, `FeatureRunner`)
- Three modes. `OWN` while the app is on screen, the Full glasses test (or a hardware test) runs, or a glasses
  feature runs (voice chat, conversation, a guide, a page scan, a meeting, look with me), with the glasses connected
  (or voice chat or "Media keys always"): the session is active with `STATE_PLAYING` and every action (play, pause,
  play/pause, next, previous, stop), and a silent clip really loops (`USAGE_MEDIA`, music, 0.5 s of 8 kHz silence
  looped in place). `HOLD`: the 4.2.2 background hand-off, unchanged. `RELEASE`: loop stopped, session released.
- After every key and session call the state is set to playing again (and the loop restarted if another app played
  since), so the glasses keep sending the same key. A 3 s check while the keys are held catches a feature ending or
  the loop stopping.
- Every key is a gesture: play, pause, play/pause and the headset hook (and `onPlay`/`onPause`/`onStop`) are the
  tap; next and previous (and `onSkipToNext`/`onSkipToPrevious`) are both the "Double tap" row
  (`MediaKeys.forGlasses`). Every raw key and call is logged with its time and the key mode, and recorded.
- The app's own loop isn't counted as another app's music (`MediaKeys.otherMusic`), also for a moment after it stops.
- In the background, a running feature keeps the keys; a guide or page scan takes the key first, then the
  screen-free actions.

**Full glasses test**
- Owned from start to end (pinned). The media-key step re-asserts the keys, counts the keys the session itself got
  (`HardwareKeys.rawSince`), says how they were held (`HardwareKeys.describe`), and lists the key each guided step
  got (`FullTest.keysByStep`).

**Also**
- The sign-in storage read (5712) waits 2.5 s instead of 1 s (`SignInReads.STORAGE_TIMEOUT_MS`).
- 11 new tests in `MediaKeys423Test` (518 in all); no existing test changed.

## 4.2.2 (versionCode 20)

A stability release after "there's too many bugs" in 4.2.1. Two read-only reviews' findings were checked in the
code first; the real ones are fixed below. Framework only, no libraries. Four tests were updated for deliberately
changed behaviour (guide-only `guide.check`, "My music app" never holds the keys, the page-check prompt); 19 new tests
in `Stability422Test` (507 in all).

**Media keys never get in the way** (`MediaKeys.shouldHold`, `HardwareKeys`, `KeyOwnership`, `MainActivity`)
- The session is held only while the app is on screen, or off screen when the tap's own action works there
  (`KeyOwnership.BACKGROUND_ACTIONS`: photo, burst, flashlight, volume, after the no-key fallback). A talk tap in the
  background used to swallow the key and pause nothing.
- Another app's music: the keys are never taken back when it stops (`yieldedToMusic`), so the glasses can resume it;
  only `onStart` (`HardwareKeys.reclaim`) or a new connection takes them again. Already-playing music is seeded from
  `activePlaybackConfigurations`; the 1.5 s blanket ignore after the silent clip is gone (`MediaKeys.isMusic`).
- "My music app" fully releases the keys (voice chat and "Media keys always" included); only a pinned test holds them.
- The self-timer beep is a system sound (`STREAM_SYSTEM`, sonification), not "other music".
- `onStop` refreshes the keys after voice chat has ended, so a stale `lastVoiceChat = true` no longer forces them held.
- `HardwareKeys.install` builds its lambdas from the application context; `log`, `watchVolume`, `photoFilter` and
  `onNeedKey` no longer keep an activity (`onNeedKey` is set in `onStart`, cleared in `onStop`).

**Without a Gemini key** (`NoKey`)
- `LOOK` falls back to `TAKE_PHOTO` (the double tap's default), on screen and in the background; Settings says so.
- A tap still listens for offline voice commands when the phone has a recognizer; otherwise "Add a Gemini key to talk
  to me" is said once a run, then only a silent snackbar.
- Document scan and meeting recording say the no-key limit at the start (`FeatureWire.docStartLine`,
  `meetingStartLine`).

**Crash and ANR risks**
- `MeetingService` / `SoundWatchService`: a refused `startForeground` stops the recorder or listener and the service
  (`MeetingRecorder.foregroundRefused`) instead of leaving a service that never went foreground.
- Colour and people checks decode a downsampled photo and run `FaceDetector` on the feature thread.
- Sign-in reads (5712, 1017, 2600) run once per device per app run, queued after the link is ready, 1 s timeouts
  (`SignInReads.due`); they held the command thread up to 4.5 s at every reconnect.
- `SoundWatch`: a generation number ends an earlier capture thread (stop then start made two).
- `VideoClipRing`: the item cap keeps the last key picture (with rare key pictures "Save that" failed after ~2 min).
- `NotificationReader` does nothing past the app list while the reader is off (no glasses link, no TTS).

**Data safety** (`MemoryStore`, `MemoryRules`, `Reminders.lastCreated`)
- Memory updates go through `MemoryStore.modify(id)` on the entry as it is now (a stale copy undid the photo or address).
- One `GLASSES_SEEN` entry (`putSingle`), never recalled, never deleted by "forget that" or "forget all".
- "Forget it / that" needs a spoken yes, naming the entry (`needsConfirm`, `MemoryRules.forgetQuestion`).
- "Cancel the last reminder" cancels the most recently created `REMINDER` (it cancelled the furthest one, maybe a check-in).

**Behaviour**
- Guide: closes after 30 idle minutes (`GuidePolicy`), isn't reopened at start; "resume the guide" (`guide.resume`).
  `MEDIA_NEXT` counts as a double tap (repeat); "what's next" in a guide is the next step; `guide.check` only in a guide.
- Document scan: the rear button or a hold ends it (`FeatureGestures`). Page check: "the whole page is visible and in
  focus" is no longer "blurry"; one-word edge answers work; the prompt asks for one word.
- SOS only on "SOS" / "send SOS". Leaving the app no longer cancels the SOS countdown or the find tone
  (`Assistant.stop(cancelFeatures = false)`, `CommandRunner.release`). From the background the SOS text opens from a
  notification, and the reply says so (`Sos.openedLine`).
- Find tone: the volume before it is saved (`Prefs.findToneVolume`) and restored on stop, at the next tone or app start.
- Full glasses test: ends when its screen or the app is left, restores the prompt language whenever the write may have
  changed it (`FullTest.mustRestoreLanguage`), back returns to where it was opened (`fullTestFrom`).
- `C101` is always the rear button, even when T1 learned it as something else.
- Meetings: play (phone speaker), share (audio parts through `ClipProvider`, plus transcript/summary) and delete.
- Reminders are rescheduled on `SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED` and when the permission changes while
  the app was away; the Safety card and "check on me" warn when notifications are off.
- Notification access banner explains App info › ⋮ › Allow restricted settings for sideloaded apps, with an App info button.
- Guide help text matches the E13C-5. `ACTION_SOS` / `ACTION_MEETING_STOP` run only with this install's token
  (`IntentGuard`, `Prefs.internalToken`), so other apps can't start them.
- Settings › Glasses buttons: the four real inputs on top, then "More inputs" (`GlassesInputs.MORE`) for the rest.

Not changed: the meeting recorder and a voice turn can still both ask for the microphone (review A #17).

## 4.2.1 (versionCode 19)

From the owner's 4.2.0 Full glasses test on an E13C-5 (firmware 1.0.0). Framework only, no libraries. Two earlier tests
were updated for the deliberately changed gesture defaults; 10 new tests (488 in all).

**Gestures that match the glasses** (`HardwarePolicy.kt`, `MainActivity`)
- Measured: tap, long press, swipe forward and swipe back all send `KEYCODE_MEDIA_PAUSE` (held 124-203 ms, not
  distinguishable); double tap sends `KEYCODE_MEDIA_NEXT`; the rear button sends `MEDIA_PAUSE` plus a `C101` push; the
  photo button takes its own photo (`57B1`, then `7320:06`).
- New defaults: `MEDIA_PLAY_PAUSE` = voice turn (start, send or stop), `MEDIA_NEXT` = "What am I looking at" (not a
  photo: the photo button already takes one), `REAR_BUTTON` (`C101`) = repeat the last answer, or stop it while it's
  spoken (`REPEAT_LAST`, configurable). `MEDIA_DOUBLE`, `MEDIA_LONG` and the touch-push gestures (`TAP`…`SWIPE_BACK`)
  default to nothing, so a play/pause runs at once instead of waiting 400 ms for a second press.
- `GestureMap.migrate421` / `Prefs.migrateGestures421` (once): gestures still on their 4.2.0 default move to 4.2.1's;
  the owner's own choices stay.
- `RearButtonFilter`: a play/pause within 1 s after a `C101` is dropped; while the rear button has an action, a
  play/pause waits 350 ms for a `C101` before it counts as a tap. An unlearned `C101` is the rear button.
- Settings › Glasses buttons shows only `GlassesInputs.ROWS` (Tap, hold or swipe; Double tap; Rear button; Photo
  button double press) with the note that tap, hold and swipes send the same signal.
- A `C107` within 5 s of the app starting the glasses' mic stream is logged and ignored (the E13C-5 sends one then).

**Full glasses test: the "Media keys" step** (`FullTestScreen`, `HardwareKeys`, `FullTest.mediaKeyVerdict`)
- 4.2.0 reported nothing although the guided steps caught keys: the session could be handed back mid-pass (any
  `refresh()` from a link change, or the playback watcher counting the app's own beeps as another app's music).
  Now `HardwareKeys.pinned` holds the session for the whole pass (also hardware test T1), the step re-takes the keys
  if they were let go, `CONTENT_TYPE_SONIFICATION` players and the find tone no longer count as other music, and the
  verdict reports what the guided steps caught when the step itself caught nothing.

**Glasses facts** (`GlassesInfo.kt`, `XkGlasses.readSignInFacts`, Glasses tab)
- At sign-in (read only): `5712` → "Glasses storage: X MB free of Y MB" on the Glasses tab (`GlassesStorage`);
  the raw `1017` and `2600` values are logged (`SignInReads`). Nothing is written.
- Every `5760` voice-memo state is logged with its wall time and the time since the app's mic stream started.

**Find my glasses** (`FindTone`, `FeatureRunner`)
- `5110`/`5120` answer status 04 on the E13C-5 (`ModelQuirks`): never sent except by the opt-in Full test step,
  whose switch now says so. Find my glasses plays a loud repeating tone on media audio (A2DP) at full media volume,
  restored after, and says when and where they were last connected; the time is saved even without location.

**No Gemini key** (`KeyNudge`, `AiSetup`, `Assistant.onNeedKey`, `MainActivity.keyNudge`)
- On app start (once a run, at most every 20 h, not on the same start as What's new) and on any Gemini feature:
  "Add a free Gemini key in AI setup to use voice chat, the Gemini voice and the smart features", with an AI setup
  button; spoken once a run, a short line by voice after that. AI setup shows the steps in plain words (Google AI
  Studio, sign in, Get API key, Create, copy, paste, Test) and a Test key button. No key is built in. What works
  without a key (photos, live view, flashlight, local commands, burst sharpening, parking, phone-voice reminders)
  is listed and keeps working.

## 4.2.0 (versionCode 18)

Goal: the owner's ask, *"find every possible use for the glasses, add as many useful features to the app … don't stop
until all options are tried and tested."* Built from docs/FEATURE-RESEARCH.md §b (ranked top 25) and
docs/PROTOCOL-RESEARCH.md (§4 safe tests, §5 the A2DP/AVRCP tap finding). Framework only, no libraries. All 423 earlier
tests pass unchanged; 55 new tests (478 in all).

**Taps as media keys** (`MediaKeys.kt`, `HardwareKeys`)
- A `MediaSession` is held whenever the glasses are connected (and kept with the app in the background when the link
  is kept), and a 300 ms silent clip (`AudioTrack`, usage media) makes Android route media buttons to it. It is handed
  back while another app plays music (`AudioPlaybackCallback`), and retaken with a silent clip when that music stops.
- `MediaKeyMapper`: play/pause once = `MEDIA_PLAY_PAUSE` (talk), twice within 400 ms = `MEDIA_DOUBLE` (take a photo),
  held 600 ms (or Android's long-press flag) = `MEDIA_LONG` (what am I looking at); next/previous/voice as before.
  Headsets that send only key-downs are judged on the down. Every key is logged with down/up, hold time and the gap.
- Settings › Glasses buttons › Glasses taps control: P3 Companion / My music app (`Prefs.tapsControl`). In the
  background only screen-free actions run (photo, burst, flashlight, volume).

**Features** (each: voice command(s), a Gemini function, a Features-screen entry, spoken output through the glasses)
1. Remember this / ask my memory: app-private JSON-lines store (`MemoryStore`), photo + one-line caption + place;
   recall sends the newest 200 entries as text with "Answer only from these memory entries…"; offline word match
   without a key; list, delete, "Forget all memories" (spoken yes or a confirm dialog).
2. Where did I park / mark this spot: GPS up to 10 s for ≤20 m, address, optional photo; distance and o'clock
   direction from the compass (`Geo`); walking directions in Maps.
3. Spoken reminders: offline time grammar (in 20 minutes, at 5, at 5:30 pm, tomorrow at 9), `AlarmManager` (exact
   when allowed), spoken + notification, "what's coming up", rescheduled after a restart.
4. Look with me: live view + voice chat; each turn attaches the newest live frame with the look prompt; ends after 2
   idle minutes or "stop looking".
5. Notification reader with a VIP filter: `NotificationListenerService` (`BIND_NOTIFICATION_LISTENER_SERVICE`), only
   chosen apps (and people), quiet hours, pause; queued during calls and voice turns; read only.
6. Meeting recorder: spoken consent question, spoken notice, a foreground notification as the indicator, 5-minute AAC
   parts in app storage; Gemini transcript with speakers and a summary with decisions and action items.
7. Step-by-step task guide: Gemini steps as JSON, tap = next, double tap = repeat, back, steps left, timers, "does this
   look right" (photo with the step), kept if the app closes.
8. Find it in view (clock direction, distance, landmark; live frame when open), "again".
9. Label reader (name, ingredients, allergens, expiry, directions; short version spoken).
10. Multi-page document reader: framing check per page, all pages transcribed in order, read, summarise, ask.
11. Daily briefing: time, optional weather (Gemini with Google Search), batteries, next event, VIP messages, reminders.
12. Live web answers: questions about current facts get Google Search grounding instead of the app's functions; the
    chat lists the cited sites.
13. Sound alerts: Goertzel filters on the phone mic; smoke (T3) and CO (T4) temporal patterns, sweeping sirens,
    repeated beeps; vibration, notification and speech; not a certified safety device.
14. Inspection log: photo + note + place + a five-word Gemini tag into named logs; CSV report and photos to share.
15. Find my glasses: a loud repeating tone through them until tapped; otherwise where and when they last disconnected.
16. SOS and check-in: 5-second cancellable countdown, then the messages app opens with a text and a map link (you press
    Send); a check-in unanswered for 2 minutes offers the same.
17. Calendar: "what's next", "what's on today" (`READ_CALENDAR`, read only).
18. Where am I (street address, also added to "where am I") and "take me to …" (Maps walking navigation).
19. Money identifier and an offline colour identifier (median of the centre 20%, ~30 plain names).
20. Detailed-description mode and people ahead (offline face count with `android.media.FaceDetector`, positions only).
21. Translation reply helper: two short replies with pronunciation; "say the first one" speaks it.
22. Bystander privacy: blur faces before a photo goes to the AI (unless the question is about a person), announce
    recording for memos, video and meetings.
23. "Save that" clip (#13): while live view runs, the last 30 s of its H.264 are kept in memory (`VideoClipRing`, always
    from a key picture, about 1.5 MB); "clip that" or "save the last 30 seconds" writes them to an MP4 in the album
    through the existing `PreviewRecorder`, adding the stream's SPS/PPS when the first unit lacks them. "Save that" alone
    stays the live snapshot. Switch: Features › Save that › Keep the last 30 seconds (on by default). Tap action
    "Save the last 30 seconds (live view)". Live view must be open (the glasses send video only then).
- Skipped: live captions on the phone (#14) and the walk/run coach (#19, needs location in the background). See
  docs/FEATURE-RESEARCH.md.
- Voice: 60 new rules (`VoiceCommands.featureEarly/featureLate`, docs/VOICE-COMMANDS.md §2.11); state words for meetings,
  guides and page scans; long notes and reminders still match. Gemini: 18 functions (`FeatureFns`) in the same single
  tool, after the 15 of SIMPLE-COMMANDS (`AiWire.GEMINI_FUNCTIONS`, unique names, one `functionDeclarations` entry); deleting all memories, recording a meeting and SOS are never offered to the model.
- Permissions (all asked when first used): `ACCESS_COARSE/FINE_LOCATION` (already declared; when in use only, no
  background location), `READ_CALENDAR`, `SCHEDULE_EXACT_ALARM`, `RECEIVE_BOOT_COMPLETED`, Notification access (Android's
  own screen). New services: `NotificationReader`, `MeetingService`, `SoundWatchService` (microphone); `ReminderReceiver`.

**Diagnostics › Full glasses test** (`FullTest.kt`, `FullTestScreen`)
- One guided pass: tap, double tap, long press, swipes, photo button, rear button (media keys and link pushes captured
  with timing instead of running their actions), the media-key test (five taps), the safe reads 1017, 5712, 5770,
  1007, 2600, 4110, a count of every 0x2B command id (never answered), listening for 5410/5210/5220/C101/C107/5760,
  Gemini and the glasses' Ogg Opus (T4), echo and barge-in, photo timing; opt-in, asked first: the 2420 prompt-language
  round trip (read, set to the same or English, read back, restore) and Find device 5110/5120 (the glasses may ring).
- `XkGlasses.testRequest` sends only what `SafeNodes.allowed` permits; unbind/power, dials, media delete, OTA, reboot,
  reset and unknown nodes are refused before the link. One shareable report at the end, keys masked, also saved on the phone.

Also: `typecheck/gradle.properties` gives the type-check compile's Kotlin daemon 3 GB (the app outgrew the default heap).

## 4.1.2 (versionCode 17)

Goal: the owner's 4.1.1 quality test on the E13C-5 (fw 1.0.0): `5720/3 [01]` 320×240 30.0 fps 378 kbps (≈12.6
kbit a picture), `[01 01]` 16.0 fps 221 kbps (≈13.8), `[01 02]` 16.7 fps 238 kbps (≈14.3), `[01 03]` 16.0 fps 233 kbps
(≈14.6). The second byte caps the rate near 16 fps for only ~15% more bits a picture; plain `[01]` reaches 30 fps.
Everything else is unchanged (all earlier tests pass; the 4.1.1 ladder tests are updated for the new order).

**Live view opens Smooth again** (`VideoQuality.LADDER`, `VideoQuality.DETAIL_LADDER`, `VideoQuality.OpenLadder`)
- The default order is `[01]`, `[01 03]`, `[01 02]`, `[01 01]`, with the same step-down as 4.1.1 (refused: next;
  accepted with no picture in 3 s: close `[00]`, wait, next; busy never steps down; the working one is remembered).
- Settings › Capture › Live view: "Smooth (30 fps, default)" or "Detail (about 16 fps, a little more detail per
  frame)" (`Prefs.liveDetailFirst`, key `live_detail_first`, backed up). Detail opens `[01 03]`, `[01 02]`, `[01 01]`,
  `[01]`. A new choice clears the remembered setting so the next open starts from that choice's top.
- Migration, once (`Prefs.migrateLiveDetail`, `VideoQuality.migrateRemembered`): a remembered `[01 0x]` becomes `[01]`
  unless Detail was chosen; anything else is kept.
- Sharp snapshot prefers Smooth: when the live view runs a `[01 0x]` setting, its saved message says Smooth gives it
  about twice the pictures a second. The Picture card shows Smooth or Detail and the setting in use.

**Quality test summary** (`VideoQuality.recommendation`, `VideoQuality.detailSummary`)
- Weighs Smooth (`[01]`) against Detail (the `[01 0x]` with the most kbit a picture) by fps × kbit a picture, e.g.
  "Smooth [01] 30.0 fps × 12.6 kbit, Detail [01 03] 16.0 fps × 14.6 kbit: Smooth gives the most frames; Detail gives
  ~16% more per frame. Recommended by fps × bits: Smooth." The setting it teaches the live view follows the chosen ladder.

**Hardware map T13 follow-ups** (docs/HARDWARE-MAP.md §9.8)
- Every `0x2B` frame's bytes are logged (up to 32 B; 64 under T13), so the 7-byte frame after each sign-in can be
  compared (`Xk.customFrameLine`).
- T15 also lists `57B1`, `7320` and `0x4A` media that arrive with no photo command from the app, and `0x2B` frames;
  the Live card counts them (`XkGlasses.unaskedPhotoPushes`). Listed and logged only, never acted on.
- `7100` stays log-only (read under T13): it is the watch platform's template, and no app feature depends on it.

## 4.1.1 (versionCode 16)

Goal: the owner's 4.1.0 quality test on the E13C-5 (fw 1.0.0, moto g 2025, Android 16): `5720/3 [01]` 320×240 10.7 fps
162 kbps, `[01 01]` 14.0 fps 180 kbps, `[01 02]` 15.7 fps 199 kbps, `[01 03]` 15.3 fps 203 kbps, `[02]`/`[03]` accepted
with no video. The second data byte reads as a bitrate level: more bits a picture at the same size, less blur.
Everything else is unchanged (all earlier tests pass).

**Live view opens with the most detail that works** (`VideoQuality.LADDER`, `VideoQuality.OpenLadder`, `XkGlasses.openLadder`)
- The open now sends `[01 03]` by default. A refused setting goes straight to `[01 02]`, then `[01 01]`, then `[01]`;
  an accepted one with no picture in 3 s is closed with `[00]` and, 1.5 s later, the next one is opened. Busy
  (5710 = 02, the mic or a call) never steps down.
- The setting that gave pictures is remembered (`Prefs.liveDetailData`, key `live_quality_open`, not backed up) and
  tried first next time. The log says which setting was used and why it stepped down.
- Quality › High (a bigger picture the probe found) still goes first when chosen, then the ladder. "Try higher
  quality" now also sets the remembered setting to the most-detail one that sent pictures, and says so in its report.
- The close `[00]`, the media acks, the ack picker, 30 fps decoding, the 5710 reopen and the live view test are
  unchanged; the 6 s automatic live view test waits until the open has finished trying settings.
- The Picture card shows the detail setting in use; the rate line shows it with the size.

**Glasses mic is hot; the chain turns it down** (`VoiceChainTest.hotGlassesMicIsTurnedDownAndNeverOverMinus1Dbfs`)
- glasses-data-link.wav showed speech at about −8 dBFS RMS with 0 dBFS peaks. Checked on a synthetic −8 dBFS signal
  with clipped 0 dBFS peaks: the AGC cuts about 12 dB, speech comes out at −20 dBFS RMS and no sample passes −1 dBFS
  (the limiter catches the first frames). No code change was needed.

**Wi-Fi screen** (`WifiText`, `WifiScreen`)
- The glasses have no Wi-Fi (8 scans and Bluetooth probes never found a network or Wi-Fi Direct device), and the
  screen now says so. "This is a device's network" moved under an "Advanced: another device's own network" note
  that says it's not for the glasses or a home router; a marked network shows a warning with Unmark. Nothing removed.
- With the glasses not connected over Bluetooth, the Wake button says "Connect the glasses first" and doesn't scan.

**Hardware tests** (`HardwareTestsScreen`)
- Without the glasses on Bluetooth, a warning at the top says so, and T1, T2, T4, T5 and T7 show "Needs the glasses
  connected" instead of running. T13 can still be armed.

## 4.1.0 (versionCode 15)

Goal: the owner's ask: *use every part of the glasses' hardware dynamically, especially the voice chat and the
glasses' own microphone, and sharpen the picture further.* Spec: `docs/HARDWARE-MAP.md` and
`docs/SHARPEN-AND-AUDIO-MATH.md`. Connect and bind, reply matching, live view, photos, translation, SupRevolt, the
Wi-Fi screen, drop recovery, the flashlight, Gemini speech-to-text and voice, and the simple commands are unchanged
(all earlier tests pass).

**Hands-free voice chat through the glasses** (`Assistant` "4.1" section, `GlassesMicStream`, `OggOpus`, `EchoGate`)
- A session keeps the glasses' Opus mic stream (`5750`) running for the whole conversation (started once, ~4 s),
  decoded by `MediaCodec` `audio/opus` with the synthesized OpusHead for the level meter, the speech detector and the
  voice chain. Each turn keeps 300 ms before the speech and 400 ms after it.
- Each turn goes to Gemini as Ogg Opus (`audio/ogg`, RFC 7845 pages with CRC, 50 packets a page, granule = packets ×
  960) built from the glasses' own packets, about 2 KB/s; a format refusal (400/415) or an empty transcript while our
  detector heard speech resends the decoded 16 kHz WAV at once, and the outcome is remembered (`Prefs.geminiOggState`,
  shown in Settings, resettable).
- Multi-turn history as before; replies in Gemini's voice on media audio. The echo gate closes from the start of a
  reply to its end plus the tail (500 ms until measured), freezing the noise floor, gain and detector; voice barge-in
  (no reference: 8 dB over the reply's 80th percentile in 7 of 10 frames, after 500 ms of learning) and a tap both
  interrupt.
- Glasses tap: idle → listen now; listening → send; thinking → cancel; speaking → interrupt. Ends after 60 s with no
  question, on "stop voice chat", a double tap, Stop, or when the stream stops.
- Mic audio the glasses start by themselves (head `0x1F` while the app didn't send `5750`) is adopted
  (`XkGlasses.adoptMicStream`, the last 2 s kept) instead of being dropped; `stopMicStream` still sends `5750 [00]`.
- The data-link route outside voice chat sends Ogg Opus the same way. `AiClient.transcribe` takes a MIME type.

**Dynamic route policy** (`RoutePolicy`)
- Voice chat: glasses Opus stream → call audio (SCO) → phone mic. A single question: call audio first (fastest),
  or in a noisy place (floor > −42 dBFS) because it has the phone's noise suppression. Live view open (unless "Pause
  live view to listen"), a photo transfer, a link under 3 s old or a glasses battery under 20% (not charging) use the
  phone's mic; a stream the glasses started is used even right after connecting. Re-checked before every turn; the
  active route and why are shown on the Assistant tab and logged.

**Voice chain on every route** (`VoiceChain`, `MicDsp`, `VadPlus`)
- 80 Hz Butterworth high-pass, √Hann STFT (640/320/1024) noise suppressor with minimum-statistics floor and
  decision-directed Wiener gain (floor −10 dB for speech-to-text), AGC to −20 dBFS on speech only, 2 ms look-ahead
  limiter at −1 dBFS; the speech detector uses energy, zero crossings and noise-whitened spectral flatness with a
  hangover. On call audio and the phone mic (already cleaned by the phone) the suppressor is skipped, never stacked.
  Settings › Voice chat › "Clean up the mic" turns it off (back to the 4.0 detector).

**The rest of the hardware** (`HardwarePolicy`, `HardwareKeys`, `XkGlasses` 4.1 hooks)
- Every touch push (`C101`/`C107`) is logged with its full payload and the gap since the last; 5760 pushes the app
  didn't cause, battery/charging changes and unsolicited mic audio are logged as hardware events.
- Gestures: tap / double tap by timing (400 ms), plus codes learned in hardware test T1 (long press, swipes, rear
  button); photo button double press (unsolicited `5760 = 1`); media keys through a `MediaSession` active during voice
  chat (or always, by setting); the HFP voice-dial key (`ACTION_VOICE_COMMAND`). Each maps to an action in Settings ›
  Glasses buttons.
- Volume: phone media volume changes are logged (T8); during voice chat on call audio, call volume follows media; the reply
  volume in voice chat follows the noise floor within a cap and is restored afterwards.
- Battery and charging pushes are surfaced ("Glasses charging (77%)").
- Prompt language: Settings › Glasses buttons › "Glasses' prompts in English" reads `2410`/`2420` and writes `2420`
  (action 2, 6-byte NUL-padded tag, as the hardware map documents) only when `2410` lists "en" and `2420` isn't
  already "en". On the E13C-5 it already reads "en", so nothing is written there.
- Diagnostics › Hardware tests: T1-T15 with steps; T1 (learn touch codes, media keys), T2 (Opus size histogram),
  T4 (Ogg Opus vs WAV to Gemini), T5 (energy above 4 kHz on call audio and the data link), T7 (double press),
  T13 (at the next sign-in, read `7100` and log the whole `1001` JSON with the MAC hidden, and the `0x2B` hex) run in
  the app.

**Multi-frame sharpening** (`BurstSR`, `Fft`, `BurstCapture`, `LiveRing`)
- Pure Kotlin on `FloatArray`, off the main thread: YCbCr → deblock (8×8 JPEG / 4×4 H.264 grid, two passes) →
  sharpest frame as reference, blurred ones dropped → photometric match (moments, then least-squares gain/offset) →
  phase correlation (Hann, Gaussian sub-pixel fit) → pyramidal inverse-compositional Lucas-Kanade (affine only when it
  beats a shift by 20 %, Huber-robust) → per-tile motion rejection (compared at low frequency, so aliasing isn't taken
  for motion; H.264 skip blocks get no weight) → shift-and-add gather on the 2×/3× grid with a bicubic hole prior →
  iterative back-projection through each sample's pixel footprint → light Richardson-Lucy with TV for the remaining
  system blur and a halo clamp → chroma averaged at low resolution and upsampled by a guided filter on the new luma.
  Areas no other frame covers fall back to a lightly deconvolved bicubic, so it's never worse than one frame.
- On the synthetic aliased test scene (N = 8, σ = 2) it beats bicubic by about 6 dB (oracle shifts 7 dB) and the 4.0
  enhance by over 1 dB; registration is within 0.05 px RMS. About 3 s for 4 × 640×480 → 1280×960 on a desktop JVM
  (4 threads); expect a few times that on the phone.
- "Burst photo" (4 photos, 3-6 in Settings, progress shown, voice chat on the glasses' mic pauses for it, refused
  under 20% glasses battery) and "Sharp snapshot" (the last 16 live pictures from a zero-lag ring). Saved as a
  separate `-burst` JPEG with an honest comment ("Burst ×4, 1280×960 from 640×480 (Bluetooth photos) on the phone…");
  the originals are kept. The 4.0 quick enhance is unchanged.

**Voice commands**: "start voice chat", "stop voice chat", "burst photo", "sharp snapshot" (plus variants); the old
phrases keep their meaning.

**Tests**: 348 → 406. New: `OggOpusTest` (CRC against the definition and a known value, OpusHead bytes, pages,
flags, granules, lacing, trim, SILK size hint), `VoiceChainTest` (high-pass, STFT transparency, re-blocking, noise
floor, suppressor, AGC, limiter, detector timing, hum/hiss/clicks, lost packets, drop-in for `Vad`), `EchoGateTest`
(gate timing, round-trip delay, barge-in on speech, none on echo alone), `BurstSRTest` (FFT, phase correlation integer
and sub-pixel, LK translation/rotation/noise, moving object, tile weights, skip blocks, SR vs bicubic and the 4.0
enhance, oracle, single frame, exposure change, flat, deblocking, deconvolution without halo, guided chroma, a 3× live
burst), `HardwarePolicyTest` (route policy, gesture map, touch classifier, volume policy, upload format, prompt
language, spectrum share). No JDK-only image APIs.

**Needs a device check**: Gemini accepting `audio/ogg` Opus (T4; the WAV fallback covers a refusal), the glasses'
touch codes beyond tap (T1), whether the photo button's double press sends `5760` (T7), echo level and barge-in on the
real speaker (T3), mic versus live view on the E13C-5 (T6), media keys and the voice-dial key from these glasses,
burst timing and alignment on real photos, and the phone's speed for burst and sharp snapshot.

## 4.0.0 (versionCode 14)

Goal: the owner's ask: a microphone that works as well as it should, the best picture the hardware allows, a
flashlight that really runs, simpler AI-style commands, and Gemini's voice instead of the "Chinese voice". Hardware
limits stay as measured: Bluetooth photos are 640×480 JPEG (~60-75 KB), live view 320×240 H.264 at 30 fps, and the
glasses have no Wi-Fi. Connect and bind, reply matching, live view, photos, translation, SupRevolt, the Wi-Fi screen
and drop recovery are unchanged.

**Microphone: Gemini speech-to-text first** (`VoiceClipRecorder`, `Vad.gemini()`, `Assistant.listenGeminiMic`)
- With a Gemini key (Settings › Assistant › "Gemini writes down what you say", on by default) the app records the
  mic with `AudioRecord`: `VOICE_RECOGNITION` on the built-in mic, or `VOICE_COMMUNICATION` with the glasses' SCO
  input as the preferred device; the data-link mic (5750 Opus) is decoded as before. `NoiseSuppressor`,
  `AutomaticGainControl` and `AcousticEchoCanceler` are switched on when available.
- Our own detector starts on speech, ends after 900 ms of quiet, gives up after 8 s of nothing, at most 20 s; the
  clip is trimmed to 300 ms before the speech and 400 ms after, sent as 16 kHz mono WAV with a strict "transcribe
  exactly, never answer or translate" prompt to the newest Flash model.
- The Android recognizer stays: offline, with no Gemini key, if our recording can't open, or if Gemini fails (then
  it listens again on the same mic; a network failure keeps Gemini off for a minute).
- Live level meter on the Assistant screen; hold to talk as an option (records until release, 20 s max).
- Log: route and routed device, effects, length, peak and floor level, how it ended, Gemini's model and latency.
- Default mic: the glasses' call audio when it passed Test voice (or worked; one later failure is still tried),
  otherwise the phone's mic. A never-proven call-audio route is no longer probed before every question.

**Gemini models** (`GeminiVoice.pickText` / `pickTts`, `AiClient.refreshGeminiModels`)
- With a key, `GET v1beta/models` (key in the `x-goog-api-key` header, never the URL or the log), at most weekly,
  on key save, and from AI setup's "Find the newest models". Chat and speech-to-text use the newest stable Flash
  text model that supports `generateContent` (stable before preview, Flash before Flash-Lite, never image, live,
  TTS or embedding models). Voice: `gemini-3.8-flash-tts`, then `gemini-3.8-flash-lite-tts`, then any `*-tts`.
- A model typed in AI setup (or the new speech-model field) wins. A picked model that returns 404 triggers a new
  list read and one retry.

**Gemini's voice for every spoken reply** (`GeminiTtsSession`, `Speech.beginStream`)
- `models/{tts}:streamGenerateContent?alt=sse` with only `contents` and `generationConfig { responseModalities:
  ["AUDIO"], speechConfig { voiceConfig.prebuiltVoiceConfig.voiceName, languageCode } }`: no systemInstruction,
  temperature, topP, topK or candidateCount. Streamed 16-bit LE PCM at 24 kHz (or a WAV from a plain request,
  read chunk by chunk) plays through `AudioTrack` from the first chunk, on the call link when it's up, otherwise
  media audio (the glasses when connected). Long answers are split by sentence; the next piece is fetched while
  one plays. Speed and pitch apply through `PlaybackParams`.
- 30 voices, default Kore, with a preview button in Settings.
- Fallback (offline, no key, any error, and for a minute after one): Android TTS on Google's engine
  (`com.google.android.tts`) when installed, with a voice in the reply language; a voice in another language
  (the Chinese default) is refused with a message instead of being used. The engine and voice are logged.

**Flashlight** (`TorchLogic`, `TorchController`, `TorchService`, `FlashlightTileService`)
- `CameraManager.setTorchMode` on the back camera; stays on until turned off. A big toggle and chips on the
  Glasses tab, a Flashlight Quick Settings tile, a persistent "Flashlight on" notification with Turn off (a
  special-use foreground service keeps the app, and so the torch, alive), and an optional auto-off timer
  (Settings › Flashlight, off by default). Camera in use and no flashlight are handled and said.
- Voice: "flashlight on/off/toggle", "lights off", "turn on the flash"… only ever reach `util.torch`; a test checks
  no flashlight phrase matches a glasses or camera rule.

**Sharper pictures** (`ImageEnhance`, `PhotoEnhancer`, `JpegCom`)
- Pure Kotlin on ARGB `IntArray`: 3×3 bilateral denoise, separable Lanczos-3 upscale (2× → 1280×960, or 3×), an
  adaptive unsharp mask (noise threshold, clamped to the 3×3 range so no halos), mild contrast and saturation.
- "Enhance photos" (on by default) saves a separate `-enhanced` copy of each Bluetooth photo off the main thread;
  the original is kept. Strength slider and 2×/3× in Settings › Pictures. Live-view snapshots use the same pipeline.
- A JPEG comment records it, and Gallery › Details says "Enhanced 1280×960 from 640×480 … The glasses themselves
  sent the smaller size".
- Live view: the picture keeps its shape with bilinear filtering; "Sharpen the live picture" (Android 13+) runs a
  3×3 kernel on the GPU at the video's own pixel size and turns itself off if the screen drops below 25 fps.

**Simple commands** (docs/SIMPLE-COMMANDS.md, `FnCalls`)
- 12 core commands offline first (new phrases: "snap one", "lights on/off", "how's the battery"); "what can I say"
  speaks them. Everything else in a Gemini voice-chat turn goes with the 15 function declarations (`AUTO`); a
  `functionCall` becomes the same `Match` as the offline matcher and runs through `CommandRunner` (at most three,
  in order, the chain stops at a command that needs a spoken yes). Missing values get one short question back.
- New `ai.ask_view{question}`, an optional question on `gallery.describe_last`, and a bare "battery" names both
  devices. All old phrases still match offline.

**Tests** (348, was 307)
- `GeminiVoiceTest`: TTS JSON (no forbidden fields), stream and unary URLs, PCM and WAV parsing, streamed events,
  sentence pieces, model selection from a canned models list, the phone-voice picker, the transcription prompt.
- `ImageEnhanceTest`: sizes, Lanczos weights, flat pictures unchanged, edge clamping, sharpening without halos,
  denoise, tone, the JPEG comment. `TorchAndVadTest`: the torch state machine, flashlight phrases, the Gemini VAD
  (900 ms, 20 s, hold), trimming, data-link mode. `SimpleCommandsTest`: the 40-row table and the extra checks.
- `VoiceRoutesTest`: the new default mic order.

## 3.9.1 (versionCode 13)

Goal: reconnect cleanly when the glasses drop their whole Bluetooth connection. The owner's 3.9.0 log: after
1.9 h up, right after a touch (`C107`), the SPP link, the ACL and hands-free all went down within 2 s (the glasses
restarting their radio, or reacting to the gesture). The 2 s retry opened a link while they were still coming back
(`Link open (sdp-secure) in 3395 ms`), bound, and died 2.1 s later; the link came back on `ch8-secure` at the next
backoff step. Additive only: the normal first connect, its order and timings are unchanged.

**The glasses dropped Bluetooth** (`DropRecovery`, pure and JVM-tested)
- A link loss within 2 s of an ACL disconnect for the saved glasses, in either order, is logged as "The glasses
  dropped Bluetooth (the whole connection went down, not just the app's link)". When the ACL event comes after the
  loss (as in the log, 1.98 s later), the 2 s retry already scheduled is cancelled.
- The reconnect after a drop waits for ACL connected, then hands-free to settle (connected, or 4 s after the ACL,
  whichever first), then 1.5 s, before opening SPP and binding. Each phase is logged once. If the ACL hasn't come
  back 10 s after the drop it tries anyway (the app's connect pages the glasses).
- A reconnect whose link dies within 5 s of opening (like 19:17:16) makes the next attempt wait the same way.
- The wait is used once per trigger; a failed attempt after it goes back to the usual backoff (2, 5, 10, 20, 40,
  60 s, 3 min active window, unchanged). Wake events ("glasses in range" and the like) don't cut the wait short.
  Disconnect and pause forget the drop.
- After recovery, once the new link has stayed up 5 s: "Back after the glasses dropped Bluetooth: N s, M tries".
- The Glasses tab shows "The glasses dropped Bluetooth; reconnecting when they're ready" while it waits.

**Tests**
- `DropRecoveryTest`: drop classification (ACL before/after the loss, the 2 s edges), the early-death rule, the
  settle phases and their deadlines, the 10 s ACL cap, one wait per trigger, the summary and its try count, and
  the unchanged backoff.

## 3.9.0 (versionCode 12)

Goal: a real Wi-Fi network controller. The owner's 3.8.0 log showed "Couldn't join "Rippleinstillwaters"" twice:
3.8 joined every network with a `WifiNetworkSpecifier` request, which is Android's local-only, no-internet
request for a device's own network. It is the wrong tool for an ordinary router, and the old message couldn't
say whether Android timed out, the dialog was declined or the network was missing. Live view, photos, voice,
translation, SupRevolt and connect are unchanged.

**Join ordinary networks properly**
- **Join on this phone** (any network that isn't the glasses): `Settings.ACTION_WIFI_ADD_NETWORKS` with one
  `WifiNetworkSuggestion` built from the scan result: the exact SSID, open, enhanced open (`setIsEnhancedOpen`),
  WPA2-PSK (`setWpa2Passphrase`), WPA3-SAE (`setWpa3Passphrase`, only when the capabilities say SAE without
  PSK), and WPA2/WPA3 transition with the WPA2 builder. WEP and enterprise go to the Wi-Fi panel. Android asks,
  saves it like any network, and uses it with internet.
- The result list (`EXTRA_WIFI_NETWORK_RESULT_LIST`) is read in plain words: `ADD_WIFI_RESULT_SUCCESS` "Saved …",
  `ALREADY_EXISTS` "already saved, nothing changed", `ADD_OR_UPDATE_FAILED` "Android couldn't save …", and a
  closed dialog "Nothing was saved". "Saved" in the list means saved from this app (Android doesn't let apps read
  the phone's saved networks).
- Passwords: 8 to 63 plain ASCII characters, checked before anything is sent (64 hex digits are no longer
  accepted). Typed by the person, handed to Android's builder, never stored or logged.
- "Open Android Wi-Fi panel" stays on the screen and in every network's details.

**For this app only** (the glasses, or a network marked "This is a device's network")
- Exact SSID and BSSID from the scan, the right builder method, 30 s limit (`WifiControl.JOIN_TIMEOUT_MS`).
- On failure the real reason (`WifiText.joinFailure`): Android's dialog stayed open until the timeout; it never
  showed its dialog (not found in its own scan); the dialog closed early (declined, or the password was refused);
  ended at once; not in the latest scan; the phone can't use that band (5/6/60 GHz) or that security (WPA3,
  enhanced open). The dialog is tracked through the app's own pause/resume while the request waits.
- Ordinary networks can't be joined this way any more unless marked as a device's network.

**Lists**
- Every scanned network, hidden ones included ("Hidden network"): signal bars and dBm, band, security, how many
  access points share the name, connected / saved / device-network flags. Tap for details.
- Every Wi-Fi Direct device with its name, primary device type (phone, printer, TV, camera…) and status, sorted
  by `WifiMatch.score` (likely glasses first). Tap for details and "Is this the glasses?" (`WifiMatch.verdict`);
  Wi-Fi Direct connect is requested only when Connect is tapped (Android shows its own prompt).

**Wake the glasses' Wi-Fi**
- The SDK docs (NODES.md, PAYLOADS.md) name no Wi-Fi or network command for these glasses; the log says "No
  Wi-Fi command is known for these glasses". While the phone scans, the app asks the transfer nodes the docs do
  name, read-only (action 1, no data) and only those on the full-size probe's safety list: 7200, 7310, 7600
  (`WifiWake`, `XkGlasses.askWifiWake`). Never 7300, 7400, 7500, 9000 or 9001. Refused while live view, a photo,
  a recording or the mic is running; any media that arrives is closed with 7500.
- Scans again 5 s and 15 s after those requests. The scan line and the last line say plainly when no glasses
  network or Wi-Fi Direct name has been seen in any scan so far.

**Phone Wi-Fi**
- State, network, signal with bars and a 60 s trace, link speed up/down, Wi-Fi standard, frequency, access
  point, IPv4, IPv6, gateway, DNS and private DNS (from `LinkProperties`), internet, metered.
- The Wi-Fi switch opens `Settings.Panel.ACTION_WIFI` and says why: apps can't switch Wi-Fi since Android 10.

**Bluetooth drop diagnostics** (logging only; connect order, timings and retries unchanged)
- The connection log records the glasses' ACL connect/disconnect, hands-free connection and audio (SCO) changes,
  and A2DP connection and playing changes, each with a millisecond clock and whether the SPP link was up
  (`BtDiag`), to see whether a profile change coincides with an SPP drop.
- "Link lost" now also says how long since the last byte received, the last request (and its node) and the last
  write, and how long the link was up.
- Live view already reopens itself after an automatic reconnect while the person stays on it (3.6); unchanged.

**Tests**: `WifiNetTest` (security and builder from capability strings, passwords, result-code wording and
constants, band from frequency, bars and trace, failure reasons, glasses scoring and verdicts, scan summary, the
wake's request list) and `BtDiagTest`. 288 JVM tests.

## 3.8.0 (versionCode 11)

Goal: answer "where are my 20 MP photos?" with measurements, and a Wi-Fi controller. The owner's Bluetooth photos
are 54-75 KB (the SDK says 640x480); the glasses show up as a drive in the Import tab over the charging cable.
Plan and safety rules: docs/FULL-RES-PLAN.md (Theoretical Physicist). Live view (30 fps), photos, the voice
routes, translation, SupRevolt and connect are unchanged.

**Photo size everywhere**
- `JpegInfo`: pure-Kotlin JPEG frame-header reader. From FFD8 it walks the `FF xx [len BE2]` segments and stops at
  SOS; SOF0-SOF15 except C4/C8/CC give width, height, components and sampling (4:2:0, 4:2:2, 4:4:4, grey). It
  counts SOFs, notes EXIF (APP1) and an EXIF thumbnail, counts SOIs in the file, and gives null (size unknown,
  never blocks saving) for anything unreadable.
- Every Bluetooth photo logs `Photo WxH, N KB (0.31 MP, 4:2:0, baseline, 1 SOF, no EXIF, 1 picture) in 6 parts,
  … ms, … KB/s, … retries`; the last 30 sizes are kept (`Prefs.bluetoothPhotoSizes`).
- Import: each photo's first 512 KB is kept during the plain stream copy (no decode, no recompression, EXIF kept)
  to read its pixel size (JPEG header, else Android's header-only decode for PNG/WebP), and the gallery copy is
  read back and compared by CRC-32 ("byte-for-byte copy"; a mismatch is reported, not failed, since Android may
  hide location data from apps). The result lists every file (`ImportedFile.line()`: name, WxH, KB) and one line
  `Cable photos: 1280x960 avg 400 KB; Bluetooth photos: 640x480 avg 70 KB` (`PhotoStats`), plus the pixel ratio
  when both sides have a clear size. The last 30 cable sizes are kept (`Prefs.cablePhotoSizes`).
- Gallery: press and hold › More › Details shows the real pixel size (from the photo's own header), MP,
  sampling, EXIF, file size and date (video: MediaStore width and height).

**Find full-size photos** (Diagnostics, opt-in, about 90 s; `XkGlasses.runFullResProbe`, `FullRes`)
- Exactly the plan's probe list: 5713/5712 before and after one normal 57B0 photo (raw 7320 bytes, each part's
  type and size, SOF size logged); one 7300 action 2 `[N+1]` during that transfer, before its 7500; action-1
  reads of 7200, 7310, 7600 with no data and with `[00]`; action-2 index tries only for 7200/7310 (`[00]`,
  `[01]`, `[00 01]`, `[photo_num]`) when no read said INVALID_URN, and `[00]` for 7600 only when it answered
  with something else; the Wi-Fi look (`WifiFinder`) during steps 4-5; a final 7500 and 5713.
- Hard allow-list in code (`FullRes.allowed`), checked before every probe request: never 7400, 102A, 102C, 5610,
  5620, 9000, 9001, 1017, 102E; reads only on the plan's nodes; action 3 only 57B0 and 7500.
- Per request: 3 s for the reply, 3 s more listening; logs type (binary/JSON/no data/status), status name,
  bytes, the first 64 bytes or the JSON, unsolicited pushes, and the 0x4A frames (count, bytes, largest). A 7320
  is downloaded into `P3_probe-<node>_…jpg`; stray 0x4A is collected (20 s / 2 MB at most) and any JPEG in it
  saved and measured; 7500 always follows media; then 1.5 s of quiet. Each request is persisted before it is
  sent; one that dropped the link is skipped in later runs.
- Ends with one line, e.g. "Bluetooth photos are 640x480; no larger copy found. The photo count didn't rise: the
  glasses keep no photos." Live view reopens afterwards if a screen wanted it.

**Wi-Fi screen** (Glasses tab and Settings; `WifiScreen`, `WifiControl`, `WifiMath`)
- The phone's Wi-Fi: on/off, network name, signal (dBm and words), link speed, frequency with band and channel,
  address, gateway, internet. Refreshes every 3 s. Wi-Fi panel shortcut (`Settings.Panel.ACTION_WIFI`). The app
  never turns Wi-Fi on or off or changes saved networks.
- Permissions asked only when the screen opens, none required: Nearby Wi-Fi devices (13+, never for location)
  and location (Android shows Wi-Fi names and scan results only to apps with it). The manifest drops the
  `maxSdkVersion=30` on ACCESS_FINE_LOCATION and adds ACCESS_COARSE_LOCATION, ACCESS_NETWORK_STATE and
  CHANGE_NETWORK_STATE.
- Find the glasses on Wi-Fi: a scan plus `WifiP2pManager.discoverPeers`, about 8 s; networks and Wi-Fi Direct
  devices listed with matches first and highlighted (`WifiMatch`: the glasses' name, model, last 4 address
  digits, P3, E13C, D6BE, XK, Shenju, NovaSight; words of 3 letters or fewer must stand as words, so "AP3000"
  and "XKCD" don't match).
- Connect: an access point through `WifiNetworkSpecifier` (`requestNetwork`, local-only, no internet asked;
  Android confirms), with a password the person types in the app's field for WPA2/WPA3 (used once, never saved
  or logged; the Wi-Fi panel is offered instead, and is the only way for WEP/enterprise); a Wi-Fi Direct peer
  through `WifiP2pManager.connect` (PBC). Disconnect releases the request or removes the group; leaving the
  screen disconnects too.
- Look for services: the glasses' side (gateway, else DHCP server, else .1), TCP ports 80, 8080, 554, 8554, 7070,
  5000 with 1 s timeouts; `GET /` on web ports and `OPTIONS` on RTSP ports, the first 200 characters logged. The
  app's process is bound to that network only while this runs. No credentials are ever sent.

**Tests**: 37 new JVM tests (276 in all): `JpegInfoTest` (real JDK-encoded baseline 16x8, progressive 640x480,
grey, EXIF with a thumbnail and APP2/APP13/COM before the frame header, fill bytes, hand-built SOFs and sampling,
cut-off and non-JPEG input), `PhotoStatsTest` (the summary line and its rounding, mixed sizes, settings round
trip, import file lines), `FullResTest` (the deny/allow list, the plan's index tries, reply and summary text,
JSON counts, dropped-request bookkeeping), `WifiMathTest` (glasses-name matching, signal/band/channel/security,
password length, gateway choice, port-probe requests, lines and summaries).

## 3.7.0 (versionCode 10)

Goal: the glasses' own mic as a usable voice input. Owner's 3.6.0 log (moto g 2025, E13C-5): the phone mic worked;
call audio (SCO) connected in 751 ms but the recognizer answered ERROR_TOO_MANY_REQUESTS; the data link (5750,
head-0x1F Opus) delivered 700 packets but the piped recognizer answered ERROR_NO_MATCH. Live view, photos,
connect, the phone-mic route, SupRevolt and translation are unchanged.

**Call audio (SCO)**
- One SpeechRecognizer app-wide (`RecognizerGate`, `Speech`): a fresh recognizer per attempt, made only when none
  exists and 300 ms after the last was cancelled and destroyed; destroyed as soon as its listen ends (3.6 kept the
  phone-mic test's recognizer alive and reused it); `cancelListening()` destroys too; a new `listen()` ends the one
  before; a recognizer never gets a second `startListening()`.
- `listen(networkFirst = true)` for call audio: Google's network recognizer (`com.google.android.googlequicksearchbox`)
  first, then the remembered one, the on-phone one and the rest. The recognizer opens the mic itself with the glasses
  as the communication device. `ERROR_TOO_MANY_REQUESTS` moves to the next service (after the cooldown).
- Every attempt is logged with the service, its kind (Google network / on-phone / service) and its result.

**Data link (5750, head 0x1F)**
- Record layout checked against the log: a frame is one type byte `02`, then whole records `[len 0x28][40-byte
  Opus packet]` (411 B = 1 + 10 × 41, 83 B = 1 + 2 × 41; TOC 0x48 = SILK WB 20 ms code 0, 0x4B = code 3 with
  padding, e.g. `4B 41 1E` = 1 frame, 30 bytes of padding). 3.6 read the frames as one byte stream, so each frame's
  `02` was "skipped" and unlocked the framer, and the first frame's second packet was lost (the 112 B skipped).
  `MicRecords.split` now splits each frame on its own (`OpusFramer.feedRecords`); it also takes `02` before every
  record.
- Opus decoder setup (`OpusCsd.csd`): OpusHead with pre-skip 312 (6.5 ms at 48 kHz) and input rate 16000, csd-1
  codec delay 6 500 000 ns (3.6: pre-skip 0 and delay 0), csd-2 seek pre-roll 80 ms.
- `Resampler`: Blackman windowed-sinc low-pass (97 taps at 48 kHz, cut-off 6.8 kHz) before the rate change, so
  48 kHz → 16 kHz is a low-pass and decimation by 3 (3.6 averaged 3 samples: 11 kHz came through at -7.5 dB, now
  under -50 dB). Non-whole ratios interpolate between filtered samples.
- Pipe (`PcmPipe`, `PipePacer`): 16 kHz mono PCM16 little-endian written in real time every 20 ms, after 200 ms
  of pre-buffer, at most 100 ms ahead. Silence only when the input stalls for over 300 ms (3.6 slipped 20 ms of
  silence in after every 60 ms without data, between the glasses' 200 ms bursts). The write end stays open until
  our end-of-speech detector ends it. Encoding, channel count and sample rate extras set. Piped audio goes to
  Google's network recognizer first and never to the on-phone one.
- Pipe self-test (Test voice): 3 s of the phone's mic recorded with AudioRecord and piped in. If that gives no match
  while the recognizer's own phone mic worked, `Prefs.pipeState` = UNUSABLE and pipes are no longer used
  (`VoiceChoice.pipeVerdict`). Test voice forgets the 3.5/3.6 per-service "no pipe" marks before it.
- Gemini route (`VoiceChoice.sppMode`): when the pipe is unusable (or Android < 13) and a Gemini key is set, the
  glasses' audio is recorded with our VAD (`Vad.clip()`: 800 ms of quiet after speech, at most 15 s), sent to
  `gemini-2.5-flash` as inline `audio/wav` base64 with "transcribe exactly, reply with the text only"
  (`AiWire.geminiTranscribe`, `AiClient.transcribe`, `AiWire.parseTranscript`, "(no speech)" → nothing heard). The
  log and the Assistant screen say so. With only a Claude key: "the glasses' data-link mic needs a Gemini key
  (Claude doesn't take audio)" and the phone mic is used. A tap while listening ends the recording.

**Test voice**
- Order: phone mic, glasses call audio, glasses data link (pipe self-test, the glasses clip through the pipe, then
  Gemini), with 1.5 s between routes. The default is a glasses route if one worked (call audio first, it opens in
  under a second; the data link takes about 4 s), else the phone mic (`VoiceChoice.defaultRoute`). `routeOrder` now
  puts proven call audio before the proven data link. One summary line, as before.
- "Play back what the glasses heard" (Diagnostics): the last 8 s from each glasses route (the data-link stream's
  ring buffer, the call-audio recording) saved as WAV in `cache/voice/`, played with MediaPlayer on the phone's
  built-in speaker (not the glasses, which are the media output), and Share (ACTION_SEND_MULTIPLE through
  `ClipProvider`, a framework-only read-only provider serving `cache/voice/*.wav`).

**Tests**: 24 new JVM tests (`GlassesMicTest`): the 1F splitter with the log's exact byte prefixes and built frames,
the old framer's loss shown, OpusHead/CSD, the resampler (tone in at 440 Hz/1/3 kHz → same frequency and level out,
11 kHz removed, pieces = whole, 44.1 kHz), the WAV writer, the clip ring, the clip VAD, the recognizer gate, the
pipe pacer, `sppMode`, `pipeVerdict`, `defaultRoute`, the network-first service order, the Gemini request and reply,
the clip provider's names. Three 3.5 tests changed with the behaviour (call audio first, no on-phone recognizer for
piped audio, the filter's 16-sample lag).

## 3.6.0 (versionCode 9)

The owner asked for the best real-world live video and a translation log that can be read or spoken back.
Live video at 30 fps on head 0x1E (5720 action 3 `[01]`, media ack per fragment), connect, photos, the 3.5 voice
routes and SupRevolt are unchanged.

**Conversation translate** (`Conversation.kt`, `ConversationScreen.kt`, `Assistant` `Mode.CONVERSATION`)
- A continuous loop on the 3.5 voice routes (the chosen mic; a conversation keeps the mic that worked and, on the
  glasses' call audio, keeps the link up between phrases without re-measuring it). Partial results show greyed;
  each final result is translated with the configured AI. Silence just listens again; three real problems in a row
  pause it with the reason. Never opens the system speech dialog.
- Reply format `[Language]` + translation (`ConversationWire`), so every entry has the detected language. One-way,
  auto-detect, or two-way (`TwoWay`: A→B, B→A, anything else →B; the next phrase is listened for in the other
  language, and after silence too).
- Speaks each translation in its target language (`speech.speak`, on the call link when it is held, otherwise
  media audio: the 3.5 low-latency route). Listening pauses while it speaks so it never translates itself.
- `TranslationStore`: one app-private JSON-lines file per session (`files/translations/conv-<date>-<n>.jsonl`),
  appended per phrase on its own thread; listed newest first; read back in order; export as text; delete one
  (confirm); delete all (confirm). API keys, the SupRevolt token and the glasses key are replaced with `[hidden]`,
  and key-shaped strings (Gemini, Anthropic, OpenAI, bearer) are too.
- No AI key: the original words are logged with "Not translated: no AI key" and the setup card is shown.
- Pause/Resume, Stop, swap languages, "Listening for" chips in two-way, a tap on the glasses pauses or resumes.
  Leaving the screen or the app stops it unless "Keep translating in the background" is on
  (`ConversationService`, microphone foreground service, notification with Stop).
- Voice commands: `tr.conversation` ("translate conversation", "start translating", …; "start translating" moved
  from `tr.start`) and `tr.conversation_stop` ("stop translating"). `VoiceCommands.isConversationStop`.

**Live view**
- Picture: frame sized to the SPS aspect ratio (`ViewMath.frameHeight`), Fit/Fill, rotate 90/180/270, pinch zoom
  (1-5×) with pan clamped to the picture, double-tap zoom/reset; the TextureView transform does the scaling
  (filtered). Full screen: landscape, system and app bars hidden, controls overlay hidden after 3 s. The activity
  now handles orientation changes itself (`configChanges`), so turning the phone never tears down the video or a
  recording; other screens are rebuilt in place.
- Latency: the decoder queue is 10 pictures (was 30); output is collected every 4 ms while pictures are inside the
  decoder and only the newest decoded picture is rendered (late ones are released unrendered and counted).
  "● Live · ~N ms" in the stats (last fragment → render, smoothed); the 5 s fps/kbps line stays.
- Snapshot: `TextureView.getBitmap(w, h)` at the SPS size (the view transform isn't applied), turned like the
  screen, optional 2× smooth upscale and unsharp mask (`ViewMath.unsharp`) on the copy only, JPEG 95 with size.
- Recording: native size as before, plus optional AAC-LC 44.1 kHz mono from the phone's mic (`MicAac`,
  `AacCsd`), timed on the same clock as the video.
- Auto-reconnect: on a link drop the screen saves any recording, says "Bluetooth dropped. Reconnecting…", asks
  for a reconnect itself if auto-reconnect is off, and opens live view again 1 s after the glasses are back.
- "Try higher quality" (opt-in, Live view and Diagnostics; `XkGlasses.runQualityProbe`, `VideoQuality`): with the
  preview closed, 5720/<saved action> with `[01]` (baseline), `[01 01]`, `[01 02]`, `[01 03]`, `[02]`, `[03]`, 3 s
  each, SPS size / fps / kbps logged, always closed with the same node/action `[00]` and 1.5 s apart. 2410/2420
  (language tags) are never written. A bigger SPS at >= 15 fps becomes Quality "High WxH" (saved; the open then
  sends that data); otherwise "The glasses send 320×240 only". Live view reopens with the chosen (default
  Standard) setting afterwards.

**Tests**: 215 JVM tests (31 new: session store, two-way choice and reply format, the new voice commands, SPS
sizes for probe results and the probe's choice, aspect/zoom/pan math, unsharp mask, AAC config).

## 3.5.0 (versionCode 8)

From the owner's 3.4.0 log (`docs/LOG-2026-11-25-v340.txt`, moto g 2025, Android 15, E13C-5 fw 1.0.0).
Live video at 30 fps is kept as it was (5720 action 3, 0x1E reassembly, media ack per fragment). Connect, bind,
reply matching, photos, SupRevolt and the 48 voice commands' matching are unchanged.

**Voice: why it never worked on the moto g (best reading of the log)**
- Glasses mic at -83 dBFS: digital silence, so the SCO link never carried audio. `AudioRoute` in 3.4 declared the
  link ready after 1.5 s with no SCO or headset signal at all ("assumed ready … no link signal") and then recorded.
- Phone mic: `ERROR_NO_MATCH` twice from "Speech Recognition and Synthesis" (Google's on-phone recognizer). The phone
  mic was the app's own `AudioRecord` piped in through `EXTRA_AUDIO_SOURCE`, started while the phone was still in
  `MODE_IN_COMMUNICATION` with the glasses as the call device. Either that recording was also routed to the dead SCO
  input, or this recognizer doesn't accept the pipe; either way it heard nothing. And because the error came after
  "ready", that service was saved as "the one that works" and tried first again.

**Voice: what 3.5 does**
- `VoiceRoutes.kt` (pure, tested): `MicRoute` (glasses data link, glasses call audio, phone), `VoiceChoice` (route
  order and scores, speech service order, what to do on each recognizer error), `Vad`, `OpusFramer`, `OpusCsd`,
  `Resampler`, `RateLimit`, `LiveDebounce`, `LiveResync`.
- Phone mic: no pipe. The recognizer opens the mic itself. Service order: the one that last gave words, Google's
  network recognizer (`com.google.android.googlequicksearchbox`), the other Google ones, the on-phone one, the rest,
  the default. A `NO_MATCH` with no partial words hands over once to the next service; if that one understands, the
  first goes on `recognizer_no_match` (tried last). Only words make a service the remembered one.
- Glasses call audio (SCO): ready only on `ACTION_SCO_AUDIO_STATE_UPDATED = CONNECTED`, the headset's
  `STATE_AUDIO_CONNECTED`, or the communication device switching to the glasses (+300 ms). `setCommunicationDevice`
  first, then `startBluetoothSco`, 2 s each; the one that gives a live mic is saved (`recognizer_sco_method`). Every
  state change is logged ("Voice: SCO: …"). Before a question, 0.4 s are measured on the glasses' input; below
  -60 dBFS the next mic is used. The recognizer then records the mic itself (routed to the call device).
- Glasses data-link mic (new): `5750` action 3 `[01]`/`[00]`. Where the Opus bytes travel is still unknown
  (PROTOCOL-NOTES 4.1), so while the stream is on every non-photo, non-video carrier (0x4A frames and elements of
  other types, 0x1E non-video elements, 0x2B, unknown heads, long 0x30 pushes, unframed bytes) is searched for
  `[28][40 bytes]` packets; the first that lines up three in a row is used and logged ("Opus packets found in …").
  Decoded with MediaCodec `audio/opus` (OpusHead, codec delay, 80 ms pre-roll), resampled to 16 kHz mono and fed to
  the recognizer through a pipe (`EXTRA_AUDIO_SOURCE` + encoding PCM16, 1 channel, 16000 Hz). The pipe is written
  continuously (20 ms of silence after 60 ms without sound) and closed by our `Vad` 1 s after speech ends (also after
  6 s without speech, or 12 s). `ERROR_CLIENT`, `ERROR_AUDIO`, or `NO_MATCH` while our VAD heard speech marks that
  service `recognizer_no_pipe` and the next mic is used.
- Route order (`recognizer_routes`): routes that worked first (data link, then call audio), call audio when not known,
  the phone's mic always last. A failure counts -1; two in a row skip the route until it works again or Test voice.
  The Assistant screen says which mic the next question uses and which one is listening.
- Diagnostics › Test voice: per route, 3 s recording with RMS dBFS (and the input Android used), then "Say: hello
  glasses" with the text heard or the error and the speech service. One summary line, saved and used as the default.

**Live view**
- The photo at 00:40:02-08 was not sent by the app: every request is logged as `→ node` and there is no `→ 57B0`, and
  the link thread was inside the open's busy wait (5710 = 02) when 57B1 came. Busy at open plus a shutter 2 s later is
  the glasses' own button (57B1 follows a trigger by about 2.6 s); the app downloaded it as a button photo, as it
  must (7320 needs 7300/7500). Now: such a 57B1 is logged as the glasses' own shutter, the photo is saved, and live
  view opens again afterwards. While live view is opening, on, or about to close, the snapshot view's automatic
  photos are refused (`XkGlasses.autoPhotoAllowed`); only a photo the person asked for is taken.
- Open/close churn: `closePreview()` waits 1.5 s; an `openPreview()` meanwhile keeps the stream running, sends
  nothing, and replays the last SPS and key picture to the new screen. An open within 1.5 s of a real close waits
  until 1.5 s after it. From the Live view screen the live view test runs with `keepOpen`: video it finds stays open.
  The mic and the snapshot view close at once (`immediate`); `micWillStart` now really sends the close (3.4 marked
  the preview off first, so the close was skipped).
- "Dropped an unfinished picture": logged 3 times per open, then once per 10 s with a count. No command is known to
  ask the glasses for a key frame, so the decoder waits for the next IDR, at most 2 s (`VideoPipeline.resync`).

## 3.4.0 (versionCode 7)

From the owner's first live video over Bluetooth (3.3.0, `docs/LOG-2026-11-25-liveview.txt`, E13C-5 fw 1.0.0).
Connect, pairing, sign-in, reply matching, photos, voice and SupRevolt are unchanged.

**Live video on head 0x1E (decode verified against the log's bytes)**
- `0x1E` is a known frame head now (it was only taken while the sniffer ran). Its divide is the `0x4A` layout:
  low 3 bits first/middle/last (`9D29 9D2A 9D2B` = 1, 2, 3), higher bits the element length with its header
  (`0x59D` = 1437 = 1432 + 5). The high byte is the length's low byte, not a picture id.
- `LiveStream`: fragment payload `[index LE4][chunk]`; index 0 starts a picture, the chunks join into
  `[02][length LE4][Annex-B]` and the length (body only; the header-counting reading is accepted too) closes it.
  A gap, an index without a start, or a new index 0 before the end drops the unfinished picture cleanly. Other
  element types are counted and logged. Runs on the reader thread, copies bytes only, never blocks.
- Whole pictures go to the existing MediaCodec Surface decoder and the MP4 recorder. Size comes from the SPS
  (the owner's: Baseline, level 4.0, 320×240). Decoding and recording start on an IDR, or on an all-I-slice picture
  that carries its own SPS and PPS (`H264.sliceType`, `VideoAu.entry`).
- Acks for `0x1E` (`LiveAck`, `LiveAckPicker`): a `1E 0009 [01]` per fragment echoing its order and divide, then a
  photo-style `1E 0009 [01]` per picture, then `1E 0004 [01, order]`, then none. Each gets 5 s of video; the first at
  2 fps or more is kept and saved (`live_ack`, with each one's fps in `live_ack_report`); if none reaches it, the best
  is kept. A saved one that falls under 2 fps is searched again once per session. Photo (`4A`) and control (`30`) acks
  are byte-identical to 3.3.
- Live view screen: size, fps and kbps (5 s averages), the ack in use and skipped pictures. The log gets the same once
  per 5 s, the first picture's size and NAL types, and every ack switch.
- If the glasses push `5710 = 00` while Live view is on screen, the app opens once more with the same command
  (5720, saved action, `[01]`); again only after 30 s of video. Leaving the screen still closes it with `[00]`, and a
  photo during live view still closes and reopens it.
- No more "a head-1E frame not used" sniffer lines: 1E frames go to the assembler. The sniffer stays, rate-limited,
  for heads that are really unknown. The live test logs the real time it listened (it stops at 3 pictures, so 3.3's
  "heard for 10 s" was not 10 s and its byte count says nothing about the frame rate).

**Logs**
- The second line of the shared glasses log is the app version and versionCode.

## 3.3.0 (versionCode 6)

From the owner's Diagnostics log of 3.1.0 (`docs/LOG-2026-11-23.txt`, moto g 2025 on Android 15, E13C-5 firmware 1.0.0).
Includes the 3.2.0 SupRevolt server work below. Connect order, pairing, the link attempts, framing defaults, photos, battery,
reconnect, gallery, import and all 48 voice commands are unchanged.

**Reply matching (root cause of every "← X 00" followed by "✕ X: no answer")**
- The glasses answer a successful execute (57B0, 7500, 5720 action 3, 102E…) with a device-numbered frame: payload
  action `0x8004` and the glasses' own counter in the request-id field (captured: 57A0 executed with id `0xB3` answered
  `1E 00 … 04 80 … 00 01 00 00`). Only read and error answers echo our id (action `0x8064`). 3.1 accepted another id
  only with action `0x8002`, so these answers were taken for pushes and the request timed out (2-4 s each); the
  glasses' counter colliding with a timed-out id also produced "Ignored a late 7500 reply".
- `Xk.matchReply`: same node and our id → exact; device-numbered (0x8004) → the answer, whatever number it carries;
  an echoed id of a request on the same node that timed out in the last 15 s → late; anything else for the node →
  the answer. The first three node-matched answers per node are logged with id and action. State nodes
  (5710, 5711, 57A0, 5750, 5790) still go through the push handling when they answer.
- 102E's "02 00" now completes sign-in at once; 7110 follows no sooner than 300 ms after 102E was sent (the
  validated harness used 150 ms). Order unchanged, 102E still never blocks a connect.
- `Xk.ackFor`: the link ack for every device control frame (replies and pushes alike) and the media ack on last
  fragments, byte-identical to 3.1.

**Live view**
- Receive sniffer while live view is open or tested: counts every byte read, bytes inside frames and skipped runs;
  logs (rate-limited, first 48 bytes) each skipped run with head/cmd/divide/length, every 0x4A frame outside a photo
  download, 2B frames and frames with an unknown head. The parser accepts an unknown head or small unknown cmd only
  then, and only with a matching CRC and a length under 16 KB.
- Any media element while preview is wanted goes to the live view: whole JPEG pictures (shown on the Live view
  screen) and H.264 behind an unknown header (`VideoAu.scan`).
- Probe: 102A (it started the glasses' mic) and 102C dropped; a refused command is skipped at once; after an accepted
  open it waits for the 5710 push, on 02 (busy) waits up to 4 s and opens once more, listens 10 s when 5710 = 01,
  then tries 5711 [00]/[01]/read, 5750 read and 7300 [01] (released with 7500), logging each reply and what arrived.
  Touches are ignored during the test. With Nearby Wi-Fi devices allowed (asked when the test starts, never for
  location), it scans for an access point or Wi-Fi Direct peer named like the glasses (name, model, last 4 of the
  address, P3/E13C/XK/Shenju) and logs matches only; it doesn't connect.
- Opening live view also waits for 5710: busy → wait and retry once. A pull the test found useful is repeated.
- A "none" saved by the 3.1 test is tested again (`live_probe_version`). Snapshot view asks for the next picture at
  once (no timeout stalls left), 1 s after a failure.

**Voice**
- Android 13+: the app records the mic itself (`MicCapture`, 16 kHz mono PCM through a pipe in
  `EXTRA_AUDIO_SOURCE`): the glasses' SCO input via `setPreferredDevice`, measured for 400 ms, and the phone's mic in
  the same stream when it's silent (below -60 dBFS). No match, speech timeout or an audio error retries once with
  the phone's mic and the recognizer's own recording. The chosen mic and its level are logged.
- Call audio (SCO) never starts while connecting, during a photo transfer or the live view test, or in the first
  3 s of a link; a glasses tap waits for that.
- Speaking: with the call audio up after a question, the answer plays on it at once (no switch to media audio, no
  lead-in), then the call audio is let go (Call audio mode keeps it 10 s as before). A command that starts a photo
  transfer lets the call audio go first.

**Tests**: 125 JVM tests (104 before): reply matching on captured and constructed bytes, push acks, sniffer skip
reports and lenient parsing, JPEG/H.264 detection, mic choice and levels, the audio gate and tap delay, the phone-mic
retry rule and Wi-Fi name matching.

## 3.2.0 (versionCode 5)

SupRevolt: P3 Companion becomes the front door to one scan server (docs/SUPREVOLT-ARCHITECTURE.md). The glasses
connect path (`XkGlasses.kt`) is untouched.

**Server (`server/`, Python 3.11+, standard library only)**
- `python -m suprevolt`: sqlite (WAL) job loop, one worker, scans in fixed catalog order, sha256-addressed blobs
  (text normalized CRLF → LF), results cached by (blob, scan version, config hash), daily sweep that re-runs stale
  results and audits 20 cached results for determinism (`/v1/health` shows `determinism: broken` on a mismatch).
- 12 scans: `blob.fingerprint`, `refix.gradle` (Python port of ReFix `match.js`), `dna.sequence`, `dna.binary`,
  `code.edapt`, `ever.heal`, `ever.run` (off by default; sandboxed child process, fixed argv, rlimits, 5 s),
  `accord.check`, `fineprint.lexicon` (offline, 34 of 34 planted traps in the analyzer corpus, controls clear),
  `fineprint.ai`, `jargonary.ai`, `image.read` (owner's Gemini or Claude key from the environment; UNKNOWN without one).
- Confidence 0 to 256 with everconf semantics: one unknown makes the verdict UNKNOWN with the reason; AI results enter
  at 120 and reach 200 only when the offline lexicon saw the same phrase. Verdict CLEAR / CAUTION / DANGER,
  `_UNCONFIRMED` under 128.
- REST: `/v1/health`, `/v1/catalog`, `POST /v1/scans` (JSON text or raw upload), `GET /v1/scans/{id}`. Bearer token
  generated on first run, printed once, stored as sha256; size limits (8 MB body, 256 KB text, 64 KB code,
  8 MB / 20 MP images); 30 requests a minute; the request log never holds headers or query strings.
- Vendored code frozen with hashes (`server/suprevolt/vendor/VENDORED.md`); golden outputs, run-twice and fresh-process
  determinism tests, API tests on a random port (`python -m unittest discover -s tests`); CI workflow `server.yml`.
- Deployment files: Dockerfile (arm64 friendly, non-root), docker-compose.yml, systemd unit, Caddyfile; phone-only
  Oracle Cloud Always Free steps and the Render fallback with its limits in `server/README.md`.

**App**
- SupRevolt screen (Settings › SupRevolt, Glasses tab, Assistant top bar, Gallery › Send to SupRevolt): server address
  and token (app-private, masked, excluded from settings backups and kept on reset), Test (health then catalog), scan a
  new or the last glasses photo (2048 px JPEG), a picked document (any type) or typed text; scan chips from the
  catalog (greyed without a key on the server); verdict header, one row per scan with a 0 to 256 confidence bar
  (hatched when unknown), cached/live tag, tap for details, skipped scans hidden; Share report without address or token.
- HTTPS required; plain http only to this phone or a private IPv4 address, after a warning, over a small socket client
  (no cleartext exception in the manifest).
- Voice command `suprevolt.scan` ("scan this", "run a scan", "SupRevolt scan"): takes a glasses photo, scans it and
  says e.g. "Caution. Three flags. Confidence 182 of 256." Translated, not run, during live translation.
- New files: `SupRevoltWire.kt` (pure, JVM-tested), `SupRevoltClient.kt`, `SupRevolt.kt`, `SupRevoltScreen.kt`,
  `ConfidenceBar.kt`, `ic_shield_scan.xml`. Tests: `SupRevoltWireTest`, `SupRevoltClientTest`, 6 new voice rows.

## 3.1.0 (versionCode 4)

Connect, pairing, sign-in and photo transfer are unchanged. All changes to `XkGlasses.kt` are additive (see
`docs/REGRESSION-CHECKLIST.md` §8).

**Live view**
- Live view test (`XkGlasses.runLiveProbe`): reads the 1001 `preview_*` fields, `57A0` (video-preview state), `2410` and
  `2420`, then tries `5720` action 3 and 2, `5710` action 3 and 2, `102A` and `102C` with `[01]`, listens 5 s after each
  for `0x4A` media (video elements, divideType 5), logs every reply's type and status byte in hex, and closes each with
  `[00]`. The working command is saved (`live_path`) and used by the live view from then on; "none" when no video came.
- Runs by itself when the live view shows no video within 6 s, and from Diagnostics › Test live view (Share sends the
  full log as text, key and address masked).
- Snapshot view when the glasses send no video over Bluetooth: takes a photo, shows it, takes the next (never while the
  glasses record, the voice recorder runs or an import runs). Snapshots are deleted after they're shown unless kept.
- The screen says which mode is active (live video, testing, snapshot view) and why.
- `57A0` pushes are recorded (the SDK's preview-state node); `takePhoto(onDone, announce)` per R-C5.

**Speaking (delay)**
- One TextToSpeech engine started with the app; language, rate, pitch and audio usage are only set when they change.
- AI answers are streamed (Gemini `streamGenerateContent?alt=sse`, Claude `stream: true`, read with `HttpURLConnection`
  and an SSE parser) and spoken sentence by sentence; plain requests remain the fallback.
- Settings › Speak through: Glasses audio (fast, default) plays answers on the media stream and lets go of the call link
  right after listening; Call audio keeps the link up for the whole session (10 s after the last turn).
- Timing lines in the connection log: recognised words → first text → first audio.

**Listening (voice service)**
- Recognition services are enumerated (`RecognitionService` intent) and tried in order: the one that worked last,
  Google (`googlequicksearchbox`, `tts`, `as`), the on-phone recognizer, others such as Samsung's, then the default.
  Service-side errors (client, server, busy, permissions, language, network, no answer in 4 s) move to the next one;
  last resort is the system speech dialog (`ACTION_RECOGNIZE_SPEECH`).
- The glasses' mic link is waited for (SCO broadcasts or communication-device change, up to 1.5 s), then the phone's
  mic is used; an audio error on the glasses' mic retries once with the phone's mic.
- The service used and the exact error (name, code, service) show in the Assistant and Diagnostics; Diagnostics › Test voice.

**Voice commands**: 47 offline commands plus help (`VoiceCommands.kt`, pure Kotlin; `CommandRunner.kt`), checked before
the AI, with a spoken yes for deleting a photo and clearing the chat. Settings › Voice commands and What can I say.

**Tests**: 104 JVM tests (82 before): the full voice-command table from `docs/VOICE-COMMANDS.md`, streaming and SSE
parsing, sentence splitting, and the new settings.

## 3.0.0 (versionCode 3)

The connection path (pairing, sign-in, link, photo transfer, live view) is unchanged from 2.0.0.

**Appearance**
- Material You colors from your wallpaper on Android 12+, built from `android.R.color.system_*`; on Android 11, or when
  turned off, a tonal palette generated from an accent preset (Violet, Ocean, Emerald, Sunset, Rose, Graphite) or any hue.
- Pure black (AMOLED), high contrast, four text sizes, reduce motion (match phone / on / off), vibration on taps.
- Every color pair is checked for WCAG contrast (4.5:1 text, 3:1 outlines) in unit tests, with a runtime guard for unusual wallpapers.
- New components: top app bar that tints on scroll, bottom navigation with vector icons and an animated indicator,
  tonal and outlined cards, filled / tonal / outlined / text buttons, chips and segmented buttons, M3 switches and sliders,
  snackbars, dialogs and bottom sheets, empty states, press scale and ripples. Refined launcher icon with a themed-icon layer.

**Glasses**
- Hero card with battery ring, connection chip and counts; capture card with a large shutter, record-on-glasses button,
  last-photo thumbnail and a 3 / 5 / 10 second self-timer.
- Options: connect when the app opens, reconnect after a drop, keep connected in the background, connection notification
  detail, photo-saved notification (off / text / with picture), low-battery alert (10-30 %), phone shutter sound,
  vibrate when a photo is saved, open the photo after taking it.
- Quick Settings tile "Glasses photo" and home-screen shortcuts: Take photo, Live view, Voice chat.

**Gallery**: multi-select share and delete, sort newest / oldest / largest / name, 2-5 columns, ask the Assistant about a photo.

**Assistant**: voice speed and pitch with a sample, how many messages are remembered (0 / 6 / 12 / 24), editable quick photo
questions, chat bubbles, speak or only show voice answers.

**Privacy, storage, backup**: app lock (fingerprint, face or screen lock), hide content in Recents, hide keys completely,
clear Assistant history and connection log, storage used and clear temporary files, save / restore settings as JSON
(glasses key, AI keys, saved glasses and drive are never written), reset to defaults, About screen with What's new.

## 2.0.0 (versionCode 2)

Reliable connect, pairing, background link, live view, diagnostics.
