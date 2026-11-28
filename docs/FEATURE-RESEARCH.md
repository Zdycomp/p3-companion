# P3 Companion: feature research (every use for the glasses)

Research date: 2026-11-28. Scope: the owner's ask, *"find every possible use for the glasses, add as many useful features
to the app, search all over GitHub."* This file is ideas only. No code was copied from any project below.

**Our hardware** (NovaSight P3, Shenju XK E13C-5, fw 1.0.0): camera photos 640×480 JPEG over Bluetooth (~6 s each),
live H.264 320×240 at 30 fps over SPP, glasses mic (Opus 16 kHz over SPP, and SCO call audio), speakers (A2DP + SCO),
touch pad / photo button / rear button, battery, volume, voice prompts. **No display, no Wi-Fi, no IMU or wear sensor
exposed (HARDWARE-MAP §2.13), no LED node known (§2.11), no on-glasses video storage on this unit (§2.12).** Phone:
moto g 2025, Android 16 (GPS, accelerometer, calendar, notifications, screen, vibration). App: Kotlin, Android framework
only, no added libraries.

**How it was researched, and limits**
- GitHub: about 40 repository searches and 3 code searches through `gh api search/...` (smart glasses companion apps,
  OpenGlass, Brilliant Labs Frame/Noa/Halo, MentraOS/AugmentOS, Even Realities G1/G2, Meta Ray-Ban unofficial apps,
  Rokid, "xk glasses", "E13C", LensMoo, camera glasses, blind/low-vision aids, lifelogging/memory, live captions,
  dementia aids, teleprompters, cooking, ESP32 camera glasses). Licenses come from the search API's `license` field.
- **Reading repositories was refused:** `gh api repos/OWNER/REPO/readme` returned HTTP 403 ("GitHub access to this
  repository is not enabled for this session") for all 29 repos tried. Following the instructions, I stopped that step and
  did not work around it. GitHub ideas below therefore come from each project's **search-result description**, plus
  third-party web pages about it (Seeed blog for OpenGlass, Mentra docs and Engadget for MentraOS).
- Web: product pages, user guides and reviews for Ray-Ban Meta, Brilliant Labs Halo/Noa, Solos AirGo Vision, Even
  Realities G1, Rokid, Halliday, Amazon Echo Frames, Xiaomi AI Glasses, Envision Glasses, Seeing AI, Google Lookout,
  Be My Eyes on Meta glasses, an assistive captioning project (Attune), enterprise maintenance uses and a wearable-safety
  research page. Commercial features are as reported by those pages, not checked by us.
- Nothing here was tested on the glasses. "Our HW" is judged from HARDWARE-MAP.md and the measured numbers above.

---

## Sources (codes used in the tables)

GitHub (owner/repo, stars at search time, license):

| Code | Project | License | What it is (from its description) |
|---|---|---|---|
| G1 | [BasedHardware/OpenGlass](https://github.com/BasedHardware/OpenGlass) (4.2k★) | MIT | Turn any glasses into AI glasses (ESP32-S3); life recording, people memory, object ID, text translation (per Seeed blog) |
| G2 | [Mentra-Community/MentraOS](https://github.com/Mentra-Community/MentraOS) (2.5k★) + its example apps | Apache-2.0 (examples MIT) | Smart-glasses OS: live captions, stream your view, AI, hands-free photos, app store, note taking, "chess" camera app |
| G3 | [Intent-Lab/VisionClaw](https://github.com/Intent-Lab/VisionClaw) (2.6k★) | NOASSERTION | Ray-Ban Meta: real-time voice + vision + agentic actions via Gemini Live |
| G4 | [rayl15/OpenVision](https://github.com/rayl15/OpenVision) | MIT | Ray-Ban Meta to 5 AI backends incl. Gemini Live, on-device models |
| G5 | [straff2002/OpenGlasses](https://github.com/straff2002/OpenGlasses) | NOASSERTION | Private assistant for Meta glasses, any AI model |
| G6 | [Intent-Lab/GlassFlow](https://github.com/Intent-Lab/GlassFlow) | NOASSERTION | Live speech-to-text, speaker diarization, Gemini Live vision+voice |
| G7 | [safishamsi/FirstSight](https://github.com/safishamsi/FirstSight) | NOASSERTION | First-aid guidance voice agent; camera heart-rate (rPPG) and facial-droop checks |
| G8 | [KeonyRus/tupo_vision](https://github.com/KeonyRus/tupo_vision) | MIT | Android: own AI on Ray-Ban Meta, Gemini Live voice, seeing through the camera |
| G9 | [antono/glaz](https://github.com/antono/glaz) | BSD-3-Clause | Frame: tap-and-tilt menu of apps (assistant, camera…) |
| G10 | [meyskens/fahrplan](https://github.com/meyskens/fahrplan) | BSD-2-Clause | "Life assistant" for Even G1 |
| G11 | [brilliantlabsAR/frame_realtime_gemini_voicevision](https://github.com/brilliantlabsAR/frame_realtime_gemini_voicevision) | BSD-3-Clause | Realtime voice and vision with Gemini |
| G12 | CitizenOneX/frame_vision_api, frame_audio_clip, frame_transcribe_googlespeech | BSD-3-Clause | Photo to a user's own API; audio clip list; live transcription |
| G13 | [hkust-spark/xg-glass-sdk](https://github.com/hkust-spark/xg-glass-sdk) | Apache-2.0 | One API (camera, mic, display, audio) across many glasses |
| G14 | [zjunlp/LightMem-Ego](https://github.com/zjunlp/LightMem-Ego) | MIT | AI memory for everyday life (egocentric) |
| G15 | [0xplayboi-ian/anchor-memory-assist](https://github.com/0xplayboi-ian/anchor-memory-assist) | MIT | Memory aid for dementia: tracks what someone is doing |
| G16 | [GhanshyamPaunikar/rayban-meta-god-mode](https://github.com/GhanshyamPaunikar/rayban-meta-god-mode) | MIT | Hands-free: rides, run your Mac, control your TV |
| G17 | [raunakpatil/smart-glasses-ai-agent](https://github.com/raunakpatil/smart-glasses-ai-agent) | MIT | Runs TV and laptop, sees what you see, remembers you |
| G18 | [5tu4/baseera](https://github.com/5tu4/baseera), [erjon-musa/myeyes](https://github.com/erjon-musa/myeyes), [rudra496/sightlineai](https://github.com/rudra496/sightlineai) | none / none / MIT | Blind aids: camera glasses + phone, object detection, crosswalk, TTS navigation |
| G19 | [marcplouhinec/speaking-glasses](https://github.com/marcplouhinec/speaking-glasses) | MIT | Takes a photo and describes it to a blind user |
| G20 | [Mentra-Community/Edge_AI_SmartGlasses](https://github.com/Mentra-Community/Edge_AI_SmartGlasses) | Apache-2.0 | Fully offline STT, TTS, LLM/VLM |
| G21 | [Tej-Sharma/even-reality-memory-system](https://github.com/Tej-Sharma/even-reality-memory-system) (MIT), [Aastik0/Yaad](https://github.com/Aastik0/Yaad), [josephkappala/parkingspot](https://github.com/josephkappala/parkingspot), [SeanLee12345/memento](https://github.com/SeanLee12345/memento) | MIT / none / none / NOASSERTION | Voice capture + recall, "where I left my belongings", "where I parked" with voice notes and photos, conversation recall |
| G22 | [v-modal/vmodal_sdk_smartglass](https://github.com/v-modal/vmodal_sdk_smartglass), [khadijahslawal/ego-recall](https://github.com/khadijahslawal/ego-recall) | none | Visual memory search over what you saw |
| G23 | Mentra-Community/LiveCaptionsOnSmartGlasses (Apache-2.0), [iamantonio/g2-captions](https://github.com/iamantonio/g2-captions) (Apache-2.0), [eileectrxity/caption-me](https://github.com/eileectrxity/caption-me) (MIT) | as listed | Live captions for deaf / hard-of-hearing users, multi-speaker |
| G24 | Mentra-Community/TeleprompterOnSmartGlasses (MIT), [hydrogenbondss/SPECTOR](https://github.com/hydrogenbondss/SPECTOR) (MIT) | MIT | Teleprompters; SPECTOR paces itself by punctuation |
| G25 | [fabioglimb/even-kitchen](https://github.com/fabioglimb/even-kitchen) | none | Cooking: recipes, step-by-step guidance, timers |
| G26 | [przemek-nowicki/meta-lens-ai](https://github.com/przemek-nowicki/meta-lens-ai) | MIT | Talk to AIs, stream to YouTube/Twitch/TikTok, analyse what you see |
| G27 | [DresdenGman/QuietFrame](https://github.com/DresdenGman/QuietFrame) | MIT | AI glasses "that stay quiet until they're sure" (proactive but restrained) |
| G28 | [Lewis-L-C/Horizon-AI-Glasses](https://github.com/Lewis-L-C/Horizon-AI-Glasses) | MIT | Rokid, Kotlin: offline ASR (Vosk), on-device vision (TFLite), LLM chat/translation |
| G29 | [hyperchat99999/glasstap](https://github.com/hyperchat99999/glasstap) | MIT | Android: tap Meta glasses, talk to Gemini |
| G30 | [Thominho/even-g1-translator](https://github.com/Thominho/even-g1-translator) | MIT | Live translator with ready-to-say replies and pronunciation |
| G31 | [harikapadia999/even-g2-calendar-companion](https://github.com/harikapadia999/even-g2-calendar-companion) | MIT | Next-calendar-event companion |
| G32 | ste-giordano95/HomeAssistantAOS (none), paulgailey/air-quality-app (GPL-3.0) | as listed | Talk to Home Assistant; air quality app |
| G33 | [Bhumi711/smart-safety-glasses](https://github.com/Bhumi711/smart-safety-glasses), [khaled-sadlah/Smart-Glasses-Application](https://github.com/khaled-sadlah/Smart-Glasses-Application) | none | SOS + GPS + camera/audio evidence; caregiver access and emergency |
| G34 | [GitGudScrubss/ECHOos](https://github.com/GitGudScrubss/ECHOos), [tejaswini101git/memoraid-ai-smart-glasses](https://github.com/tejaswini101git/memoraid-ai-smart-glasses) | NOASSERTION / MIT | Memory-loss aids: face recognition + spoken context |
| G35 | [beneduzi/xk-one-pro-sdk](https://github.com/beneduzi/xk-one-pro-sdk) | MIT | XK protocol (already credited in THIRD_PARTY_NOTICES) |
| G36 | [macedonga/visor](https://github.com/macedonga/visor) | AGPL-3.0 | De-Meta-ified Meta glasses client (idea only; AGPL, never copy) |

The only GitHub hits for our own family ("xk glasses", "E13C", "LensMoo") were G35 and joaosouz4dev/lensmoo-crash-fix
(MIT, a crash fix for LensMoo). No other open app for XK/Shenju glasses turned up.

Web:

| Code | Source |
|---|---|
| W1 | Ray-Ban Meta: [Android Central tips](https://www.androidcentral.com/wearables/meta-smart-glasses-ai-tips-and-tricks), [Let's Data Science on the memory/translation update](https://letsdatascience.com/news/meta-upgrades-ray-ban-meta-glasses-with-translation-memory-a-09ce061c) |
| W2 | [Vision Australia: Ray-Ban Meta accessibility guide](https://www.visionaustralia.org/technology-products/resources/using-technology/ray-ban-meta-glasses/ray-ban-meta-ai-glasses-accessibility-features-complete-guide) (incl. Be My Eyes) |
| W3 | [Hackster: Brilliant Labs Halo, Noa, Narrative memory, Vibe Mode](https://www.hackster.io/news/brilliant-labs-unveils-the-halo-smart-glasses-with-narrative-ai-and-vibe-mode-9755a165531d) |
| W4 | [Android Authority: Solos AirGo Vision](https://www.androidauthority.com/solos-airgo-vision-3456195/) |
| W5 | [Engadget: Even Realities G1 review](https://www.engadget.com/wearables/even-realities-g1-review-limited-but-effective-smart-glasses-140059586.html) |
| W6 | [Geeky Gadgets: Rokid AI glasses features](https://www.geeky-gadgets.com/rokid-ai-glasses-features/) |
| W7 | [CNX Software: Halliday proactive AI glasses](https://www.cnx-software.com/2025/02/27/halliday-proactive-ai-smart-glasses-feature-invisible-display-real-time-translation-and-hands-free-control/) |
| W8 | [Amazon: Echo Frames features](https://aboutamazon.com/news/devices/echo-frame-smart-glasses-features) |
| W9 | [Envision Glasses](https://www.letsenvision.com/glasses) |
| W10 | [Seeing AI (Wikipedia)](https://en.wikipedia.org/wiki/Seeing_AI) |
| W11 | [Google Lookout help](https://support.google.com/accessibility/android/answer/9031274) |
| W12 | [Road to VR: Xiaomi AI Glasses](https://roadtovr.com/xiaomi-ai-glasses-meta-smart-glasses-features/) |
| W13 | [Attune (Devpost): captioning glasses for hearing differences](https://devpost.com/software/attune-5qwfvg) |
| W14 | [Advanced Technology Services: smart glasses in manufacturing and maintenance](https://www.advancedtech.com/blog/smart-glasses-in-manufacturing-and-maintenance/) |
| W15 | [Glasses sensing research (fall-risk transitions)](https://vaskar-miami.github.io/GlassesResearch.html) |
| W16 | [Engadget: Mentra glasses and app store](https://www.engadget.com/wearables/mentras-first-smart-glasses-are-open-source-and-come-with-their-own-app-store-150021126.html), [Mentra example apps](https://docs.mentraglass.com/example-apps), [Seeed: OpenGlass](https://www.seeedstudio.com/blog/2024/05/23/openglass-turn-any-glasses-into-ai-smart-glasses-for-just-20-with-xiao-esp32s3-sense/) |
| T | Team idea: follows from our hardware and the sources, but no source lists it in this form |

---

## (a) Every distinct feature idea (95)

**Needs:** C = glasses photo, V = live video frames, M = glasses mic, S = glasses speaker, T = taps/buttons,
P = phone sensors or phone data (GPS, accelerometer, calendar, notifications, screen, vibration), N = internet,
G = Gemini (or Claude). **Our HW:** yes / partial / no, with the reason. **Effort:** S (days), M (1-2 weeks), L (more).
**Value:** H / M / L for an owner who has only the phone and the glasses. **App:** "exists" = already in 4.1.2,
"part" = partly there.

### Seeing and reading

| # | Feature | Sources | Needs | Our HW | Effort | Value | App |
|---|---|---|---|---|---|---|---|
| 1 | Describe the scene | W1 W2 W9 W10 W11 G19 | C S N G | yes | — | H | exists |
| 2 | Read text aloud | W2 W9 W10 W11 | C S N G | yes (small print needs burst) | — | H | exists |
| 3 | Translate a sign/menu/document | W1 W6 W12 G1 | C S N G | yes | — | H | exists |
| 4 | Identify plants and animals | W1 | C S N G | yes | — | M | exists |
| 5 | Landmark / building info using phone GPS as context | W1 W6 | C P S N G | yes | S | M | new |
| 6 | Detailed-description mode (more spatial detail: doors, people, objects, distances) | W1 W2 | C S N G | yes | S | H (low vision) | new |
| 7 | Instant text: keep reading text as it comes into view | W9 W10 | V S N G | partial: 320×240 frames read only large text | M | M | new |
| 8 | Multi-page document scan, read top to bottom, then ask about it | W2 W9 W11 | C S N G | yes (burst photo for detail) | M | H | new |
| 9 | Framing guidance before reading ("move right, the page is cut off") | W9 W11 | C/V S G | yes | M | M | new |
| 10 | Handwriting, cards and notes | W9 W10 | C S N G | yes | S | M | part (read-text prompt) |
| 11 | Menu helper: summarise, prices by course, filter by diet | W2 | C S N G | yes | S | M | new |
| 12 | Label reader: ingredients, allergens, expiry date, dosage as printed | W10 W11 | C S N G | yes | S | H | new |
| 13 | Barcode number → product (EAN/UPC) | W10 W11 | C S (N) | partial: 640×480 is enough for a close EAN-13; QR/2-D needs a decoder we'd write | M | M | new |
| 14 | QR code: read the link aloud, never open it by itself | W12 | C S | partial: no QR decoder in the framework; Gemini reads some | L | M | new |
| 15 | Banknote / currency recognition | W9 W10 W11 | C S N G | yes | S | H (low vision) | new |
| 16 | Colour of the thing in the middle (offline) | W2 W9 W10 | C/V S | yes (on-phone colour naming) | S | M | new |
| 17 | Light detector (is the light on, where is the window) | W9 W10 | V S | partial: the camera's auto exposure hides absolute brightness | S | L | new |
| 18 | Find it in view, with direction ("door at 2 o'clock") | W9 W11 G21 | C/V S N G | yes | S | H | new |
| 19 | People ahead: count faces offline | W9 W10 | V S | yes (`android.media.FaceDetector`, frontal faces) | S | M | new |
| 20 | Teach a face / "who is this?" | W2 W9 G21 G34 G1 | C S N G | partial: Gemini face matching is unreliable; consent and privacy rules apply | M | M | new |
| 21 | Describe people (expression, clothing) | W10 | C S N G | yes | S | M | part (describe) |
| 22 | Watcher: "tell me when bus 22 comes / the light turns green / the pot boils over" | W7 G27 | V S N G | yes (battery and data heavy; on-phone change detection first) | M | M | new |
| 23 | Obstacle / hazard warnings while walking | G18 | V S | partial: 1-3 s round trip, no depth; never a safety aid | L | M | new |
| 24 | Crosswalk / traffic-light state | G18 | V S | no: latency and 320×240 make it unsafe to rely on | — | — | — |
| 25 | Board-game helper (chess position from a photo) | W16 | C S N G | yes (only where allowed) | S | L | new |
| 26 | Homework / maths: step-by-step from a photo | T | C S N G | yes | S | M | new |
| 27 | Screen reader: photo of a monitor error → plain explanation | T | C S N G | yes | S | M | part (SupRevolt Gradle scan) |
| 28 | Whiteboard / paper notes → tidy saved note | W16 | C N G | yes | S | M | new |
| 29 | Business card → new contact (opens Contacts to save) | T | C N G P | yes | S | M | new |
| 30 | Receipt → expense log (date, shop, total), CSV export | T W14 | C N G | yes | S | M | new |
| 31 | Price check with live web search | T | C N G | yes | S | M | new |
| 32 | AI restyle of a photo ("make it a sketch") | W1 | C N G | yes (result on the phone) | S | L | new |
| 33 | Language-learning: name what I'm looking at in my target language | T G30 | C S N G | yes | S | M | new |
| 34 | Food and calorie estimate | T | C S N G | yes | — | M | exists |
| 35 | Food log with daily totals (neutral, no targets pushed) | G1 | C N G | yes | S | L | new |

### Talking, listening, hearing

| # | Feature | Sources | Needs | Our HW | Effort | Value | App |
|---|---|---|---|---|---|---|---|
| 36 | Hands-free voice chat on the glasses mic | all | M S N G | yes | — | H | exists |
| 37 | Look-with-me session: every voice turn carries the newest live frame | W1 G3 G4 G11 | V M S N G | yes (live view uses the phone or SCO mic, per RoutePolicy) | M | H | new |
| 38 | Gemini Live streaming (lower latency, native barge-in, video frames) | G3 G4 G8 G11 | M S V N G | yes, but needs a WebSocket client we write | L | M | new |
| 39 | Live web answers (Gemini Google Search grounding): weather, scores, hours, news | W1 W2 W6 | M S N G | yes | S | H | new |
| 40 | Conversation translation with a log | W1 W5 W7 | M S N G | yes | — | H | exists |
| 41 | Ready-to-say replies with pronunciation during translation | G30 | M S N G | yes | S | M | new |
| 42 | Live captions on the phone screen (same language, big text) | G23 W1 W13 | M P N G | yes (on the phone; nothing on the glasses) | M | H (hard of hearing) | part (translate log) |
| 43 | Speaker labels in transcripts | G6 W13 | M N G | partial: one mic; Gemini guesses speakers | S | M | new |
| 44 | Meeting / conversation recorder → transcript, summary, action items | W7 G6 G21 | M N G | yes | M | H | new |
| 45 | Voice memo | W5 | M | yes | — | M | exists |
| 46 | Voice memos transcribed and searchable | W5 G21 | M N G | yes | S | M | new |
| 47 | Sound alerts: smoke/CO alarm, siren, appliance beeps, crying baby, own name | W13 | M P | partial: alarm and siren patterns are reliable on-phone; the rest needs learned samples | M | H (deaf) | new |
| 48 | Hearing boost: phone mic → glasses speakers | T | P S | partial: Bluetooth adds 100-250 ms | M | M | new |
| 49 | Proactive fact-check / chime-in | W7 | M S N G | yes (costly; easy to annoy) | M | L | new |
| 50 | Speech coach: words per minute, filler words | G24 T | M | yes (offline from the transcript) | S | M | new |
| 51 | Audio teleprompter / cue cards (tap = next line) | W5 G24 | S T | yes (spoken, not shown) | S | M | new |
| 52 | Practice partner (interview, language role-play) | T | M S N G | yes | S | M | new |
| 53 | Wake word (hands-free start without a tap) | W1 W8 | M | partial: phone-side always-on listening drains both batteries | L | M | new |
| 54 | "What song is this?" | T | M N G | partial: Gemini audio ID is unreliable | S | L | new |

### Memory, time, work

| # | Feature | Sources | Needs | Our HW | Effort | Value | App |
|---|---|---|---|---|---|---|---|
| 55 | "Remember this" + "ask my memory" (note, photo, place, time) | W1 W3 G14 G21 G22 | C M P N G | yes | M | H | new |
| 56 | Where did I park / place bookmarks, with distance and direction | W1 G21 | P S (C) | yes | S | H | new |
| 57 | Spoken reminders ("in 20 minutes…", "at 5 pm…") and "what's coming up" | W1 W2 W6 | P S | yes | S | H | new |
| 58 | Visual reminder (reminder with a photo attached) | W1 T | C P S | yes | S | M | new |
| 59 | Lifelog: interval photos + evening recap | G1 W3 G14 | C N G | yes (battery, privacy) | M | M | new |
| 60 | Visual memory search ("when did I last see my keys?") | G22 G21 | C N G | yes (after #59) | M | M | new |
| 61 | Calendar: next event, today's agenda | W5 G10 G31 | P S | yes | S | M | new |
| 62 | Daily briefing on one tap (time, weather, next event, batteries, unread) | W5 W7 G10 | P S N | yes | M | H | new |
| 63 | Notification reader with a VIP filter | W8 W5 W7 | P S | yes | M | H | new |
| 64 | Caller announce ("Call from Alex") | W8 | P S | yes | S | M | new |
| 65 | Reply to messages by voice | W1 W8 | M P | partial: needs a full read-back and spoken yes (VOICE-COMMANDS §6 keeps sends out of scope) | M | M | new |
| 66 | Control other apps' media (play, pause, skip) | W1 W8 | T M P | yes | S | M | new |
| 67 | Step-by-step task guide (recipe, repair, assembly; tap = next; "does this look right?") | G25 W14 W2 | C M S T N G | yes | M | H | new |
| 68 | Inspection / job-site log: photo + spoken note + GPS + time → shareable report | W14 | C M P | yes | M | H | new |
| 69 | Count items in view (stock, boxes) | T W14 | C N G | yes (AI counts are estimates) | S | M | new |
| 70 | Remote helper view: a friend opens a private link and sees the live view | W2 W14 | V N + own server | yes at 320×240, through the SupRevolt server | L | H | new |
| 71 | Livestream to YouTube/Twitch | W16 G26 | V N | partial: 320×240 only; RTMP client we'd write | L | L | new |
| 72 | Share the glasses camera in a WhatsApp/Meet video call | W1 | V | no: Android has no public virtual-camera API | — | — | — |
| 73 | "Save that": keep the last 30 s of live video | W1 | V | yes (H.264 ring buffer → MP4) | M | H | new |
| 74 | Time-lapse / interval photos | W1 | C or V | yes (photo every ≥10 s, or frames from live view) | S | M | new |
| 75 | Slow motion | W1 | V | no: 30 fps at 320×240 is the ceiling | — | — | — |
| 76 | Low-light mode: stack more frames to cut noise | T | V | yes (extends BurstSR) | S | M | new |
| 77 | Panorama from a slow head turn | T | V | yes (registration code exists) | M | L | new |
| 78 | Smart-home control (Home Assistant) | G32 G16 G17 | M N | yes, if the owner runs Home Assistant | M | M | new |
| 79 | PC / TV control and errands through the owner's own server | G16 G17 G3 | M N + server | yes (SupRevolt gateway) | M | M | new |
| 80 | "Vibe mode": describe a tiny tool by voice, server builds it | W3 | M N G + server | partial: no display to show it; spoken tools only | L | L | new |

### Places, safety, health, device

| # | Feature | Sources | Needs | Our HW | Effort | Value | App |
|---|---|---|---|---|---|---|---|
| 81 | "Where am I?" (street address, plus a look-around on request) | W2 | P S (C N G) | yes | S | H | new |
| 82 | Navigate to a place (Maps walking directions, heard in the glasses) | W2 W5 W6 | P S | yes | S | M | new |
| 83 | Nearby places (cafés, pharmacy, open now) | W2 W6 | P S N G | yes (search grounding) | S | M | new |
| 84 | Find my glasses: last place seen + play a sound | W8 | P S | yes | S | M | new |
| 85 | Left-behind alert (glasses dropped off while the phone walks away) | W8 T | P | yes | S | M | new |
| 86 | SOS: triple tap → location to an emergency contact, 5 s to cancel | G33 | T P N | yes (SMS permission or a one-tap send) | M | H | new |
| 87 | Check-in / walk-home timer | G33 T | P S | yes | S | M | new |
| 88 | Fall detection | W15 | P | partial: phone accelerometer only; the glasses expose no IMU | M | M | new |
| 89 | Walk/run coach: pace and distance spoken each km | W1 | P S | yes | S | M | new |
| 90 | First-aid guide by voice (steps, CPR rhythm), no diagnosis | G7 | M S N G | yes (guidance only; always says call emergency services) | S | M | new |
| 91 | Heart rate / stroke signs read from someone's face | G7 | V | no: 320×240 Bluetooth video and medical risk | — | — | — |
| 92 | Bystander privacy: blur faces before upload or share | W3 T | C | yes (`android.media.FaceDetector`) | S | M | new |
| 93 | Spoken "recording started/stopped" notice (no LED to rely on) | T | S | yes | S | M | new |
| 94 | Head-nod / tilt gestures, dashboard on head tilt | G9 W5 | — | no: no IMU exposed | — | — | — |
| 95 | Auto-pause when the glasses come off | W1 | — | no: no wear sensor exposed (HARDWARE-MAP T11 open) | — | — | — |

Already in the app and not repeated: battery and charging alerts, configurable tap actions, prompt language, flashlight,
timers and alarms, self-timer, burst super-resolution, SupRevolt scans, Wi-Fi tools, diagnostics.

---

## (b) Top 25 our hardware fully supports and the app doesn't do yet

**Status (4.2.0):** built: 1-12, 15-18, 20-25 (17 without the left-behind alert, which needs background location; 11 with the weather through Gemini with Google
Search). Not built yet: 13 "Save that" clip (needs an H.264 ring and MediaMuxer inside the live pipeline), 14 live
captions on the phone, 19 walk/run coach (needs location in the background). See CHANGELOG 4.2.0.

Ranked by value to a phone-only owner, then by effort. "Taps" means a mapping in Settings › Glasses buttons; every
feature also gets a voice phrase and a Gemini function (SIMPLE-COMMANDS §2) so it can be asked in plain words. Each
item lists the new permission it needs, if any.

**1. Remember this / ask my memory** (#55, from W1 W3 G14 G21 G22). Trigger: voice ("remember that my room is 412",
"remember this"), or a tap mapped to "Remember". Flow: save one entry to an app-private JSON-lines store: time, phone
location (coarse is enough), the spoken text, optionally a glasses photo and a one-line Gemini caption of it ("Describe
this photo in one line for a memory index: objects, place, any text."). Recall: "what's my room number", "where did I
put my keys": the app sends the question plus the newest ~200 entries as text (captions, not images) with the prompt
"Answer only from these memory entries. Give the entry's time and place. If none answers, say so." Output: spoken answer;
a Memory list in the app to read, edit and delete entries. Nothing leaves the phone except the Gemini call.

**2. Where did I park / place bookmarks** (#56, W1 G21). Trigger: "I parked here", "mark this spot", or a long press.
Flow: phone GPS fix (wait up to 10 s for ≤20 m accuracy) plus an optional photo; "where did I park" speaks distance and a
clock direction from the phone's compass ("Your car is 240 metres away, at 10 o'clock") and offers Maps walking
directions (`google.navigation:q=lat,lng&mode=w`). On-phone method only, no internet needed. Output: spoken; the pin is
kept in Memory. Permission: location is already declared.

**3. Spoken reminders** (#57, W1 W2 W6). Trigger: "remind me in 20 minutes to check the oven", "remind me at 5 to call
Alex", "what's coming up". Flow: offline parsing of the time (reuse the timer/alarm slot grammar), `AlarmManager`
alarm, then speak through the glasses at the time ("Reminder: check the oven") with a notification as backup; if the
glasses are off, the notification alone. "What's coming up" reads the next three. Output: spoken + notification, a list
on the Assistant tab. Permission: `SCHEDULE_EXACT_ALARM` (user grants) or inexact alarms when refused.

**4. Look-with-me session** (#37, W1 Live AI, G3 G4 G11). Trigger: "look with me" or a double tap during voice chat.
Flow: open live view in the background; each voice turn sends the newest sharp frame from `LiveRing` (sharpest of the
last few, 320×240, or a 2× BurstSR snapshot when the question is about detail) with the question and the history.
System prompt: "You can see what the user sees in the attached frame, taken just now. Answer briefly for the ear. If the
frame is too blurry to answer, say so and ask them to hold still." Mic: phone mic or SCO while live view runs (RoutePolicy
already decides). Ends after 2 minutes idle or "stop looking", to save the glasses' battery. Output: spoken.

**5. Notification reader with a VIP filter** (#63, W8 W5 W7). Trigger: automatic while connected; "read my
notifications", "who messaged me". Flow: a `NotificationListenerService`; for apps and people on the owner's VIP list,
speak "Message from Alex: running late" through the glasses (not during a call or a voice turn; queued). Everything else
is only counted. Quiet hours and "pause notifications" respected. Output: spoken, and a log. Permission: Notification
access (Settings screen). Read-only; replies stay out of scope.

**6. Meeting / conversation recorder with summary** (#44, W7 G6 G21). Trigger: "record this meeting", tap mapping, or
the Assistant tab. Flow: the glasses' Opus stream (or the phone mic) recorded to Ogg Opus in 5-minute chunks; each chunk
transcribed by Gemini ("Transcribe this audio. Label speakers as Speaker 1, Speaker 2… when the voice changes."); at the
end a summary prompt: "Summarise this transcript: key points, decisions, action items with owners and dates if said."
Output: transcript and summary saved on the phone, spoken summary on request, share sheet. A spoken notice that
recording started (#93).

**7. Step-by-step task guide** (#67, G25 W14 W2). Trigger: "walk me through making pizza dough", "guide me through
replacing a faucet cartridge", or sharing a recipe/web page to the app. Flow: Gemini returns numbered short steps as JSON
("Split this task into short spoken steps, one action each; mark steps that need a timer with its length."). Tap = next,
double tap = repeat, "go back", "how many left"; a step with a timer starts one. "Does this look right?" takes a photo and
asks Gemini with the current step as context. Output: spoken steps; progress kept if the app is closed.

**8. Find it in view** (#18, W9 W11 G21). Trigger: "find the door", "where's the exit sign", "find my keys on the
table". Flow: one photo (or live frame), prompt: "Is there a {thing} in this photo? If yes, give its position as a clock
direction from the centre (12 = straight ahead), how far it looks, and one landmark next to it. If no, say not seen."
Repeat on request ("again") as the owner turns. Output: spoken.

**9. Label reader** (#12, W10 W11). Trigger: "read the label", "what's in this", "when does this expire". Flow: burst
photo (small print), prompt: "Read this product label. Give: product name, ingredients, allergens, expiry or best-before
date, and directions or dosage exactly as printed. Do not add medical advice. Say which parts were unreadable." Output:
spoken short version, full text saved and shown.

**10. Multi-page document reader** (#8, W2 W9 W11). Trigger: "read this document", "scan pages". Flow: each tap takes a
burst photo of the next page; before keeping a page, a quick check ("Is a whole page visible, in focus? Answer yes or
which edge is cut off.") gives framing guidance (#9); "done" sends all pages: "Transcribe these pages in order, keeping
headings and lists." Then "read it", "summarise it", or any question about it. Output: spoken, saved as text, share.

**11. Daily briefing on one tap** (#62, W5 W7 G10). Trigger: a tap mapping, "good morning", or "briefing". Flow:
on-phone: time and date, glasses and phone battery, next calendar event (#61), count of unread VIP messages, active
reminders; weather from Open-Meteo (free, no key, HTTPS with `HttpURLConnection`) at the phone's coarse location, or a
grounded Gemini call. Output: about 15 seconds of speech; the parts are chosen in Settings.

**12. Live web answers** (#39, W1 W2 W6). Trigger: any question needing current facts ("is the pharmacy open", "score of
the game", "weather tomorrow"). Flow: add Gemini's Google Search tool to the request when the question looks
time-sensitive or the model asks for it; keep the existing function-calling turn separate (one tool type per request if
the API requires). Output: spoken answer; the cited sites listed in the chat bubble.

**13. "Save that" clip** (#73, W1). Trigger: tap mapping or "save that", "clip that". Flow: while live view runs, keep
the last 30-60 s of H.264 access units in a ring (whole GOPs, starting at a key frame) and write them with `MediaMuxer` to
MP4 in the album, optionally with the phone mic's audio. Output: "Saved the last 30 seconds." A switch for "keep the ring
running" because it costs glasses battery.

**14. Live captions on the phone screen** (#42, G23 W1 W13). Trigger: "captions on", Assistant tab. Flow: the
conversation-translate pipeline with source = target (no translation): each phrase from the glasses mic transcribed and
shown in large high-contrast text, newest at the bottom, speaker changes marked; the phone can lie on the table facing the
owner. Saved with the same log store. Output: phone screen only (the glasses have no display); nothing spoken.

**15. Sound alerts** (#47, W13). Trigger: a switch "Listen for alarms" while connected. Flow: on-phone detectors on the
16 kHz glasses mic (or phone mic): smoke/CO alarms by their standard temporal patterns (T3: three 0.5 s beeps; T4 for
CO) near 3 kHz using Goertzel filters; sirens by a dominant peak sweeping 500-1800 Hz; appliance beeps by repeated pure
tones; optional "learn this sound" (store a spectral template and match it). Output: phone vibrates hard + full-screen
notification; a spoken alert in the glasses too. Not a certified safety device, said in the UI.

**16. Inspection / job-site log** (#68, W14). Trigger: "log this", tap mapping. Flow: photo + spoken note
(transcribed) + GPS + time into a named log ("Kitchen", "Site visit"); optional Gemini tag ("Name the trade item and any
visible defect in five words."). Export as an HTML or CSV report with the photos via the share sheet. Output: spoken
"Logged, 7 items", report file.

**17. Find my glasses + left-behind alert** (#84, #85, W8). Trigger: automatic on Bluetooth disconnect; "find my
glasses". Flow: on disconnect save the phone's location and time ("last seen"); if the phone then moves 100 m without a
reconnect, notify "Glasses left behind?". When connected, "find my glasses" plays a loud repeating tone on media audio
until tapped. Output: notification, map pin, tone. Permission: the disconnect fix needs the location foreground-service
type or background location; without it, store the last fix taken while the app was open.

**18. SOS and check-in timer** (#86, #87, G33). Trigger: triple tap, or "SOS"; "check on me in 30 minutes". Flow: SOS
speaks "Sending SOS to {contact} in 5 seconds, tap to cancel", then sends a preset text with a map link to the location
(contacts chosen in advance, shown in Settings); optional start of audio recording. The check-in timer asks "Are you OK?"
at the time; no answer within 2 minutes triggers the same SOS flow. Output: spoken status. Permission: `SEND_SMS` (fine for
a sideloaded app) or open the SMS app with the text filled in for one tap.

**19. Walk/run coach** (#89, W1). Trigger: "start a walk", "start a run". Flow: phone GPS track; every km (or every N
minutes) speak distance, time and pace; "how far have I gone"; save the track as GPX. Output: spoken, a summary card.
On-phone only.

**20. Calendar: what's next** (#61, W5 G10 G31). Trigger: "what's next", "what's on today", or as part of the briefing;
optional automatic heads-up 10 minutes before an event. Flow: `CalendarContract` query of the next events. Output: spoken
("Next: dentist at 3:30, in 40 minutes."). Permission: `READ_CALENDAR`.

**21. Where am I + navigate to** (#81, #82, W2 W5 W6). Trigger: "where am I", "take me to the library". Flow: GPS fix,
`android.location.Geocoder` reverse lookup to a street address and nearest cross street; on request add a look-around
description (one photo). "Take me to…" opens Maps walking navigation, whose voice already plays through the glasses as
media audio. Output: spoken.

**22. Money and colour identifier** (#15, #16, W9 W10 W11). Trigger: "what bill is this", "what colour is this". Flow:
money: photo, prompt "Identify the banknote(s) and coins: currency and value of each, and the total. Say if unsure.";
colour: offline from the centre 20% of a live frame (median in a perceptual colour space, mapped to ~30 plain colour names
with light/dark), Gemini only when asked "describe the pattern". Output: spoken.

**23. Detailed-description mode + people ahead** (#6, #19, W1 W2 W9 W10). Trigger: Settings switch "Detailed
descriptions", and "anyone in front of me?". Flow: the detailed switch swaps the describe preset for: "Describe this for
someone who can't see it: layout from left to right, doors and steps, people and what they're doing, text, hazards near
the floor. Use clock directions." People ahead: offline face count with `android.media.FaceDetector` on a live frame
("Two people ahead, one on the left."). Output: spoken.

**24. Translation reply helper** (#41, G30). Trigger: "what should I say?" or a tap during conversation translate.
Flow: Gemini gets the last few lines of the log: "Suggest two short replies the user could say in {target}, each with a
simple pronunciation guide in English letters and its meaning." The owner can say "say the first one" and the app speaks
it aloud in the target voice (phone speaker or glasses). Output: spoken and shown.

**25. Bystander privacy tools** (#92, #93, W3). Trigger: Settings switches "Blur faces before sending" and "Announce
recording". Flow: before a photo goes to Gemini, SupRevolt or the share sheet, detect faces with
`android.media.FaceDetector` and blur them unless the question is about a person; speak "Recording started" / "Recording
stopped" for video, clips and meeting recording, since the glasses show no light we can control. Output: blurred copy
(original kept on the phone), spoken notices.

Runners-up (also fully supported): time-lapse (#74), audio teleprompter (#51), read-aloud of shared articles and PDFs
(`PdfRenderer`), media control (#66), caller announce (#64), voice memo search (#46), receipt log (#30), first-aid guide
(#90), landmark info with GPS (#5), lifelog with evening recap (#59, held back for battery and privacy).

---

## (c) Reusable open-source work and techniques

Framework-only rule: nothing below is added as a dependency. The column says what we would re-implement ourselves.

| Item | License | Use for us | Re-implement |
|---|---|---|---|
| XK One Pro SDK (G35) | MIT | Protocol; already credited | — |
| Gemini Live pattern (G11 BSD-3; G3/G6 NOASSERTION; G4 MIT) | as listed | Streaming PCM up/down plus periodic JPEG frames over one socket | A small RFC 6455 WebSocket client on `SSLSocket` (handshake, masking, ping/pong, fragmentation), ~300 lines; ideas only from NOASSERTION repos |
| Gemini Google Search grounding | API feature | #39, #62, #83 | Request field only |
| MentraOS app model (G2) | Apache-2.0 | How captions/translation/notes apps are split, permissions per app | UX ideas only |
| xg-glass-sdk capability model (G13) | Apache-2.0 | A capability profile (camera, mic, speaker, display = none) so features hide display-only parts | A `Capabilities` data class |
| OpenGlass interval capture + memory (G1) | MIT | Lifelog timing, memory indexing | Our own scheduler + JSON-lines store |
| LightMem-Ego (G14) | MIT | Compress raw moments into short text memories before recall | Gemini caption per entry, recall over text |
| SPECTOR pacing by punctuation (G24) | MIT | Audio teleprompter timing | Pause lengths by punctuation |
| ZXing barcode/QR | Apache-2.0 | #13, #14 | 1-D EAN-13/UPC-A: binarise a scanline, run lengths, decode, checksum (S-M). QR: finder patterns, perspective, Reed-Solomon (L) |
| YAMNet sound events | Apache-2.0 (needs TFLite) | #47 | Not usable; instead Goertzel filters + temporal-pattern matching (T3/T4 alarm patterns), peak tracking for sirens |
| Vosk / whisper.cpp offline ASR (G28 uses Vosk) | Apache-2.0 / MIT | Offline speech | Not usable (native libraries); keep Android's on-device `SpeechRecognizer` |
| YOLO / TFLite detectors (G18, G28) | AGPL-3.0 (Ultralytics) / Apache-2.0 | Object detection | Not usable; Gemini instead; `android.media.FaceDetector` for faces |
| Perceptual hash (dHash) | public technique | Watcher (#22) and lifelog: skip frames that didn't change, dedupe photos | 9×8 grey downscale, 64-bit hash, Hamming distance |
| Open-Meteo weather API | free, no key; data CC BY 4.0 | Briefing | HTTPS GET + our `Json` parser |
| Android framework pieces | AOSP | `NotificationListenerService`, `AlarmManager`, `CalendarContract`, `Geocoder`, `MediaMuxer`, `PdfRenderer`, `SensorManager`, `FaceDetector`, `AudioManager.dispatchMediaKeyEvent`, `ContactsContract` insert intent | Direct use |
| Even G1/G2 libraries (emingenc/even_glasses GPL-3.0, LabbeSimon/G1_Extended EUPL-1.2), visor (AGPL-3.0) | copyleft | Display-glasses protocols, not ours | Do not copy; ideas only |

---

## (d) Can't do on this hardware (honest list)

- **Anything shown on the glasses:** captions, notifications, teleprompter text, maps, a viewfinder, a dashboard, AI
  answers on a lens, games with graphics. There is no display. The phone screen is the only screen.
- **Head gestures, head-tilt dashboard, wear detection, auto-pause when taken off:** no IMU or wear sensor is exposed
  (`A000`/`A001` not implemented; T11 still open).
- **Full-resolution photos or HD video:** Bluetooth gives 640×480 photos and 320×240 live video; there is no Wi-Fi for a
  faster path. Burst super-resolution reaches 1280×960 at best.
- **Slow motion, hyperlapse at high frame rates, HD livestreaming:** 30 fps at 320×240 is the ceiling.
- **Recording video on the glasses:** this unit reports no storage; the phone records instead.
- **Being a webcam for WhatsApp, Meet or Zoom calls:** Android has no public virtual-camera API. Our own remote-view
  page (#70) is the substitute.
- **Real-time obstacle avoidance or crosswalk safety:** photos take ~6 s, the live stream adds Bluetooth and network
  delay, and there is no depth sensor. Descriptions can help orientation, never safety.
- **Health sensing of the wearer or others** (heart rate, stroke signs): no sensors on the wearer; 320×240 compressed
  video is not enough, and it would be a medical claim.
- **Wake word on the glasses:** the glasses do no processing we can program; a phone-side wake word is possible but costs
  both batteries (partial, #53).
- **A recording light or LED control:** no LED node is known; spoken notices replace it (#93).
- **Directional hearing / focusing on one speaker:** one mic stream, no array data.
- **Payments by looking at a QR code (scan-to-pay):** out of scope for safety; QR links are read aloud, never opened
  automatically.
- **On-device AI models (Gemini Nano, TFLite, Vosk):** each needs a library; the framework-only rule rules them out.
