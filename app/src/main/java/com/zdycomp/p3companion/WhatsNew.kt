package com.zdycomp.p3companion

/** What's new in this version, shown once after an update and on the About screen. */
object WhatsNew {
    const val VERSION = "4.8.1"

    val headlines = listOf(
        "Fixes only: squeezed buttons, the gap on the Assistant tab and cut-off setup steps",
        "Settings: repeated rows are gone, and Tap shows what a tap really does",
        "Your saved keys can't be read over a USB cable any more",
    )

    val details = listOf(
        "4.8.1" to listOf(
            "Buttons have their side space back, so the words no longer touch the edge.",
            "Assistant: with both keys saved, a big empty gap pushed the talk button down. Fixed.",
            "Setup: the last line of each step is no longer cut off.",
            "Settings › Advanced: five settings that were listed twice are listed once. Speaking speed is in Settings, in 0.1 steps.",
            "The separate \"Tap the glasses to talk\" switch is gone. Settings › Glasses buttons shows \"Nothing\" when tap to talk is off, and choosing Talk turns it on. The voice command still works.",
            "The first tab is called Home everywhere. Pure black is hidden in the light theme, where it did nothing.",
            "The app is no longer a debuggable build, so the saved keys can't be read over USB.",
            "Builds are now signed with the same saved key each time. Before, each had a new one, so this version needs the old app uninstalled first; later ones install over it.",
        ),
        "4.8.0" to listOf(
            "Wake word: when the glasses' own wake word fires, the app starts a voice question just like a tap (glasses' mic first, the phone's if it can't). Not during a question or voice chat, and only one question per wake.",
            "Settings › Glasses › Wake word on the glasses shows the switch as the glasses report it on connect. Flipping it tells the glasses and reads it back. The app never changes it by itself.",
            "The wake phrase isn't known yet. \"Hey NovaSight\" is a guess; LensMoo's Voice Wake-up screen or the manual has the real one.",
            "Device check W1: say the phrase and it passes if a question starts by itself. If not, the report lists every signal the glasses sent, so the next version can use the right one.",
        ),
        "4.7.0" to listOf(
            "Gemini answers use gemini-4-hydrogen. If your key's model list doesn't have it, the newest current Flash is used. A model you typed in AI setup stays as you typed it.",
            "Hydrogen thinks at \"low\" for voice turns and when writing down your words, so answers start fast.",
            "Writing down your words: Gemini's transcription model first, then a current Flash-Lite, then hydrogen. The retired Gemini 2.5 Flash-Lite is no longer used.",
            "Gemini's voice is unchanged (3.8 Flash speech). Hydrogen gives text only.",
            "On first start the app reads Google's model list again. Run Test both keys once to confirm.",
        ),
        "4.6.0" to listOf(
            "Live view: each picture is cleaned (less blockiness and grain) and its edges are sharpened, without the white halos of before, then enlarged with a bicubic GPU filter (Android 13 and up). If the phone can't keep up, it turns this off by itself, says so once and writes why in the log.",
            "Sharp shot: a button in live view, or say \"sharp shot\" or \"dynamic shot\". It combines the last 12 live pictures (8, 12 or 16 in Fine-tuning) into one 640x480 picture and saves it to the gallery. Hold still for a second first. The log shows how long it took.",
            "Photos and snapshots: the enhanced copy now removes grain matched to the picture's own noise, enlarges it 2x and undoes the camera's own blur. It is on by default, and the original is always kept. Snapshots are always enhanced; the \"Sharpen\", \"2x size\" and \"Enhance\" snapshot switches are gone.",
            "\"What am I looking at\" takes a new photo by default. When it uses live view, the AI gets a clean 2x picture with no extra sharpening.",
            "Fine-tuning has 9 settings: pause that ends a question, keep the mic ready, mic beep, what \"What am I looking at\" uses, sharpen live view, Sharp shot pictures, the answer time limit, background taps and log detail. The other 65 are fixed at their old defaults. Presets and the share code are gone. Old settings files still load; removed values are skipped.",
            "Device check: the live view step waits for a Sharp shot and fails it if it takes over 3 seconds.",
        ),
        "4.5.0" to listOf(
            "Fine-tuning (Settings › Advanced): voice and mic, AI, speech, live view, buttons, connection and logging. Pick a preset (Default, Fast, Reliable, Battery saver), reset a group or everything, and share or paste a code. Shared logs and the Device check report start with the values you changed.",
            "Device check: the reconnect needs a real drop, the glasses' mic shows what Gemini wrote down, the rear button and talking over an answer are tested with a long reading, and photos, translations, commands, memory, the inspection log, face blur, the alert and the app lock are checked from the log. A new step tests hold to talk.",
            "The glasses' mic starts the moment you press, can stay ready between voice-chat turns, and can beep when it starts (Fine-tuning › Voice).",
            "Gemini writes down your words with its own speech model first, then Flash-Lite. Thinking is set per model, and a refused setting is tried lower instead of failing.",
            "Claude reuses its instructions between questions (faster and cheaper) and answers with low effort.",
            "Taps reach the app in the background. While the glasses' mic streams, the link is kept awake.",
            "\"What am I looking at\" uses the live picture when live view is open.",
            "Assistant options (like hold to talk) are back in Advanced. The sharpened copy of each photo has its own switch, off.",
            "Removed: the photo button's double press (the glasses never send it) and \"Keep audio link open for taps\".",
        ),
        "4.4.1" to listOf(
            "After live view closed, the app thought it was still open, so every question used the phone's mic. Fixed.",
            "Voice chat on the phone's mic ended itself after a minute. It now keeps going while you talk.",
            "A \"too many requests\" answer from Google (429) is now just \"busy\" for that one answer. It no longer turns Gemini's voice off or tells you to set up billing. Only a real billing refusal does.",
            "If the glasses' mic fails twice in a row, it rests for 10 minutes (or until the glasses reconnect) and is then tried again. Before, it stayed off for good.",
            "Gemini's slower answers are no longer cut off. If no answer comes on an old connection, a second request goes out on a fresh one and the first answer wins.",
            "If Gemini refuses the glasses' audio or hears nothing in it, the same words are sent once as a plain recording, then the phone listens.",
            "Device check: the voice chat step asks two questions only the AI can answer, and ends its voice chat before the next step. Every measured step now gives a pass or fail with the reason (or times out and says what it looked for). Skipping a step while it's being read out no longer runs it during the next step. \"Answers from: Gemini\" is no longer a failure. The reconnect step measures only the lock you do for it. \"Hide in Recents\" no longer resets the check. The live view step counts pictures shown on screen.",
            "Voice chat: a photo answer no longer ends it, a tap sends your words on the glasses' mic, it moves to the phone's mic if the glasses' sound stops, and \"clear the chat\" says \"Cleared.\" and keeps going.",
            "Hold to talk on the phone's mic keeps listening through pauses until you let go.",
            "Live view: comes back after the screen is rebuilt, never freezes more than 2 seconds waiting for a key picture, says when the glasses stay busy, and recording starts right away.",
            "Photos: a lost piece no longer spoils the retry, and a photo taken with the glasses' button during an app photo is saved after it.",
            "In the background, the rear and voice buttons no longer run the tap's action. Leaving the full glasses test no longer leaves its button handlers running.",
            "\"Where did I park\" and \"find my glasses\" point using true north. \"Find my glasses\" remembers where they dropped even with the app closed.",
            "Smaller fixes: the reconnect loop stops after 3 minutes, the mic closes when voice chat ends, \"set a timer right now\" isn't sent to web search, the Recording dot stops pulsing when it's gone, and a closed app no longer keeps live view or its screens running.",
        ),
        "4.4.0" to listOf(
            "Your Claude key is used now. With both keys saved, Claude answers every question and does things in the app when you ask (take a photo, open the gallery, set a timer…), and Gemini only writes down what you said. With one key, that key does everything it can. Settings › Advanced › AI › \"Answers from\" can pick Claude or Gemini instead of Automatic.",
            "Claude's model is the one you saved; if none, the fast Claude Haiku 5.5. Questions about today (weather, news) still go to Gemini with Google Search when its key is saved.",
            "The voice assistant and voice chat use the same mic: the glasses' own mic over Bluetooth, sent to Gemini as the glasses recorded it (Ogg Opus, no conversion). The glasses take 3 to 5 seconds to start sending sound, so the screen says \"Starting the glasses' mic\" until they do, then \"Listening\". Voice chat keeps that mic running between questions.",
            "Gemini writes down your words with its fastest model (Flash-Lite), no thinking, and a short answer limit. If it hasn't given the words in 6 seconds, or gives none, the phone's recognizer listens on the phone's mic for that turn and the log says why.",
            "Why 4.3.0 waited 15 s: the 15 s and \"408\" were the app's own time limit, not Google's. The likely cause was a connection kept open from an earlier request that the network had dropped: the request went out and no answer ever came. Connections idle over 10 s are no longer reused, and a request with no answer in 3.5 s is sent once more on a fresh connection. Every request now logs when the upload ended, when Google answered, and Google's finish reason.",
            "Call audio (the glasses' mic as a phone call) is out of the voice path: it was silent every time. Answers play on media audio. A question asked while live view is open uses the phone's mic and live view stays open.",
            "Gemini's voice: a \"busy\" (rate limit) answer now uses the phone's voice for that answer only; only a real billing refusal turns Gemini's voice off until the key changes. The log shows Google's status and reason.",
            "AI setup shows both keys and their models, and \"Test both keys\": a tiny question to each key, Claude doing an app action, and a 2-second clip to Gemini, each with its time in milliseconds and the exact error. It's also the first step of the Device check, followed by Voice chat, Voice assistant and Claude link, each with its own pass or fail and the reason.",
            "Removed because they didn't work: call audio as a mic (in questions, voice chat and Test voice), \"Speak through: call audio\", recording the phone's mic as WAV for Gemini after the phone's recognizer missed, sending your voice inside the question (\"audio in the request\"), \"Gemini writes down what you say\" (it's automatic with a Gemini key), and \"Pause live view to listen\".",
        ),
        "4.3.0" to listOf(
            "Quicker voice: a tap that starts a question runs at once (it used to wait a third of a second to rule out the rear button; a rear-button press right after takes it back silently). With the phone or call-audio mic the phone's recognizer listens first and a short command like \"take a picture\" ends the listen as soon as it's heard; Gemini listens only if the recognizer heard nothing.",
            "With the glasses' own mic, your words go to Gemini inside the question (one round trip instead of two); the chat shows what you said a moment later. Voice turns ask Gemini not to think first, connections to Gemini stay open between questions, and each earlier answer sent along is kept short.",
            "Gemini's voice is off by default and needs billing on your Google account (Settings › Advanced › Voice); when Google refuses it for billing, the phone's voice is used until the key changes, said once.",
            "The connection log has one line per voice turn with each stage's time (key, mic, speech, end, words, request, first word, first sound); the Device check gives the median.",
            "Settings: Glasses, Glasses buttons, Voice and assistant, Photos and live view, Privacy, Appearance, Advanced and About. New: Stay connected (one switch), Microphone (Automatic, Phone or Glasses), Lock the app (Off, at once, after 1 or 5 minutes) and Colors from your wallpaper (on by default). The theme follows the phone by default.",
            "Advanced: the Device check, Test voice, the full glasses test, the connection log, Bluetooth quick fixes, Experiments (memory, parking, the inspection log, saving the last 30 s, recording live view, live sharpening, the last 16 live pictures, burst photos, face blur, the find tone, voice memos and the flashlight by voice: each off until you turn it on), Gemini's voice, the AI provider and model, the media key switches and the settings file.",
            "Gemini gets 12 app functions by default (33 before); an experiment adds its own when it's on. With Claude, doing things by talking isn't available (Settings says so).",
            "Live view opens once with the Smooth setting and, if no picture comes, once more by itself; snapshot view, the live view test and \"Try higher quality\" are gone.",
            "Removed because they didn't work on these glasses or weren't used: import over the cable, Wi-Fi, SupRevolt, recording video on the glasses, conversation translate, reminders and check-ins, SOS, the notification reader, meetings, guides, the document reader, the briefing, sound alerts, the reply helper, find and identify by voice, the glasses' storage and counts, text size, contrast and app-level motion and vibration settings, the start tab, and the flashlight tile. Your memories, logs and photos stay.",
            "About shows that firmware updates come only through the LensMoo app.",
        ),
        "4.2.5" to listOf(
            "Your 4.2.4 test: the tap step said nothing and its pause key arrived 0.2 s into the double-tap step. Now each tap, hold, swipe and button step shows \"Now: Tap once. Waiting…\" with a countdown, waits until something arrives (up to 10 s), listens a moment more, and counts each key for the step that was on screen when the key went down. A key up to a second after a step closed still counts for it.",
            "Each step's report line lists its keys with how long they were held, whether a 5760 push came, and the other pushes.",
            "The Media keys step says what to do and ends as soon as the taps arrive. When the guided steps already got your taps as media keys it asks for one more tap and passes either way (4.2.4 failed it although the keys reached the app).",
            "The glasses' voice button: a voice-memo signal (5760) that the app's own mic command didn't cause in the last 5 s is \"Glasses voice button\" (Settings › Glasses buttons › More inputs; default: start or stop a voice question). A play/pause from the same press within 1 s doesn't run as well. Every 5760 is logged with what it was.",
            "Gemini writing down what you said: a busy answer (503 or 429) is asked again once after a second, then sent as WAV once, all within 15 s; then it says \"Gemini is busy, try again\". 4.2.4's WAV took 51 s because each request could wait up to a minute; now every request has a hard limit. The log shows each try and its time.",
            "Gemini's voice refused because the Google account has no billing: replies use the phone's Google voice for the rest of the run and 12 hours, said once (\"Gemini's voice needs billing on your Google account; using the phone voice\"); AI setup shows it with \"Try Gemini voice again\". Gemini's answers and speech-to-text keep working.",
        ),
        "4.2.4" to listOf(
            "4.2.3 kept a silent clip looping the whole time the app was open, so the glasses' tap would reach the app. That kept the phone's Bluetooth media audio streaming non-stop, next to live video, the glasses' mic, photos, call audio and speech. Now the app plays one short silent clip when it takes the buttons (and when you open it, or after another app played), keeps telling the glasses it's playing, and loops nothing.",
            "The app's own silent audio never plays during live view, a voice question, voice chat, call audio, the glasses' mic, speech, a photo coming over or a recording; a clip that's due waits until they finish (in live view it still plays once if another app's music took the buttons, or no tap would arrive).",
            "Settings › Glasses buttons › \"Keep audio link open for taps\" (off): turn it on only if taps stop arriving; it brings back the 4.2.3 loop (still paused during live view, voice and photos).",
            "Taps: one press that arrives as two keys (play and pause together) counts once, so a voice question isn't started and ended at once. A tap in live view keeps live view open (the answer is spoken). The playback state is no longer sent to the glasses again after every key.",
            "Without a Gemini key: the voice button listens for a voice command like a tap (it used to show the key message only); voice commands always work then, even with the voice-commands switch off; the glasses' mic (call audio) is tried first, the phone's if it carries no sound; the app shows which mic is listening, and says out loud when it heard no command, with the mic it used.",
            "Diagnostics › Quick check (about a minute): live view for 15 s without app audio and 15 s with the audio link open, then \"say: take a picture\" (heard and matched, not run), then three taps when asked. One screen of results and a log you can share.",
        ),
        "4.2.3" to listOf(
            "Your 4.2.2 test: a tap and a long press did nothing, the swipes came as pause and a double tap as \"previous\". The glasses send play or pause (and next or previous) depending on whether the phone says something is playing, and 4.2.2 let that go, so a play went to another app. Now, while the app is open, the Full glasses test runs or a glasses feature runs (voice chat, a guide, a page scan, a meeting, look with me), the app stays the phone's media player: its media session says \"playing\" after every key and a silent clip keeps looping, so the glasses keep sending the same key.",
            "Every key counts: play, pause, play/pause and the headset button are the tap; next and previous are both the double tap. Every key is logged with its time.",
            "With the app closed and nothing running, the buttons go back to your music app as in 4.2.2 (or stay with the app when a tap does something there).",
            "Full glasses test: the buttons are held from start to end; the media-key step counts the keys the app really got, says how it held them, and lists which key each step sent.",
            "The glasses' storage read at sign-in waits a little longer (it answered just too late).",
        ),
        "4.2.2" to listOf(
            "Glasses buttons and music: the app holds the buttons only while it's open, or in the background when a tap does something there (a photo, a burst, the flashlight, volume). When another app plays music its buttons stay with it, also after you pause it, so a tap can resume it. Music already playing is noticed. \"My music app\" gives the buttons to your music app all the time.",
            "Without a Gemini key: a double tap takes a photo instead of asking for the key; a tap listens for voice commands like \"take a picture\". The full key prompt is spoken at most once each time you open the app; after that a spoken question without a key gets one short line.",
            "\"Forget that\" says what it would forget and waits for your yes. It never deletes where the glasses were last connected, which is now kept once instead of at every disconnect. \"Cancel the last reminder\" cancels the one you set last, never a check-in.",
            "SOS starts only on \"SOS\" or \"send SOS\". Leaving the app no longer cancels the SOS countdown or the find tone. An SOS with the app in the background shows a notification to open the text.",
            "Find my glasses always puts the volume back, also if the app closed during the tone.",
            "Guides close after 30 minutes unused and aren't reopened by themselves; say \"resume the guide\". A double tap repeats the step; \"what's next\" during a guide is the next step; \"is that right\" is a guide check only while a guide is open.",
            "Document reader: says at the start if there's no Gemini key; the rear button ends the scan; good pages are no longer called blurry.",
            "Meetings: each recording can be played, shared or deleted; without a key this is said when recording starts.",
            "Check-ins and reminders are set again when you allow alarms and reminders, and the Safety card warns when notifications are off. The notification reader explains Android's \"Allow restricted settings\" step for apps installed from a file.",
            "Full glasses test: ends when you leave its screen, always puts the glasses' prompt language back, and its back arrow returns to where you opened it.",
            "Settings › Glasses buttons: a \"More inputs\" section for every other input. The rear button always works, even after a hardware test learned its code.",
            "Stability: crash fixes for recording in the background, faster reconnects, smoother photos for colour and people checks, no second sound-alert listener, \"Save that\" keeps working in long live views, and other apps can no longer start SOS or stop a meeting.",
        ),
        "4.2.1" to listOf(
            "From your 4.2.0 full glasses test: a tap, a long press and both swipes all send the same play/pause key (held 120 to 200 ms), so they can't do different things; a double tap sends \"next\". Defaults now: play/pause = talk (start, send or stop a voice turn), next = what am I looking at, rear button = say the last answer again, or stop it while it's being spoken. The photo button takes its photo on the glasses by itself, as before.",
            "Settings › Glasses buttons shows only Tap, hold or swipe; Double tap; Rear button; and the photo button's double press, with a note on why. Choices you made yourself are kept; untouched ones move to the new defaults.",
            "The rear button sends play/pause and its own push (C101) together; only the rear button's action runs now. A tap waits about a third of a second to make sure it wasn't the rear button.",
            "Full glasses test: the media keys are held for the whole pass (in 4.2.0 the media-key step lost them and reported nothing although the guided steps had caught keys). The step's report now also says what the guided steps caught.",
            "The Glasses tab shows \"Glasses storage: X MB free of Y MB\", read once at sign-in (5712, read only). The sign-in also logs the raw 1017 and 2600 values, and every 5760 voice-memo state is logged with its time.",
            "Find my glasses: the E13C-5 answers the find command (5110 / 5120) with \"not supported\", so the app never sends it (only the opt-in diagnostics test does). It plays a loud repeating tone through the glasses at full media volume (put back after), and says when and where they were last connected; the time is kept even without location.",
            "No Gemini key: on app start and when a Gemini feature is used, \"Add a free Gemini key in AI setup to use voice chat, the Gemini voice and the smart features\", with a button to AI setup (spoken once). AI setup lists the steps in plain words and has a Test key button. No key is built into the app.",
        ),
        "4.2.0" to listOf(
            "Taps as media keys: while the glasses are connected the app holds their play/pause, next and previous keys (a short silent clip makes Android send them here), except while another app plays music. One press talks, two take a photo, a hold asks what you're looking at; every press is logged with its timing. Settings › Glasses buttons › Glasses taps control: P3 Companion or My music app.",
            "The Features screen (Assistant tab › Features) has every new feature with what to say, its settings and a button for each. Each one also works by voice and in your own words through Gemini.",
            "Memory: \"remember that my room is 412\", \"remember this\" (a photo and its place), \"where did I put my keys\". Parking: \"I parked here\", \"where did I park\" (distance and o'clock direction), \"take me to my car\". Reminders: \"remind me in 20 minutes to check the oven\", spoken through the glasses. \"Check on me in 30 minutes\" and \"SOS\" open your messages app with a text and a map link; you press Send.",
            "Seeing: look with me (each question carries the live picture), find the door (clock direction), read the label, what bill is this, what colour is this (offline), is anyone in front of me (counted on the phone, nobody identified), describe in detail. In live view, \"clip that\" saves the last 30 seconds as a video in the album.",
            "Notification reader: only the apps (and people) you choose, read aloud while the glasses are connected, with quiet hours and pause; it never replies or sends. Meeting recorder: asks that everyone agreed, says recording started, shows a notification, keeps the audio on the phone, and writes a transcript and summary.",
            "Step-by-step guides (tap for the next step), a multi-page document reader, a daily briefing (\"good morning\") with your next calendar event, live web answers with their sources, sound alerts for smoke and CO alarm patterns and sirens (not a certified safety device), an inspection log with a CSV report, find my glasses, and a reply helper for conversation translate.",
            "Privacy: everything stays on the phone unless it goes to Gemini for that one request; \"Forget all memories\"; faces can be blurred before a photo is sent; recording is announced.",
            "Diagnostics › Full glasses test: taps and buttons (media keys and link pushes), the media-key test, the safe reads (1017, 5712, 5770, 1007, 2600, 4110), the 2B frames (counted, never answered), Gemini and the glasses' Opus, echo, photo timing, and, if you choose, the prompt-language round trip and Find device. One report at the end.",
        ),
        "4.1.2" to listOf(
            "Your quality test showed [01] at 30 pictures a second and the [01 0x] settings at about 16, with only about 15% more data a picture. So live view opens with [01] (Smooth) again, and steps down to [01 03], [01 02], [01 01] only if no picture comes.",
            "Settings › Capture › Live view: Smooth (30 fps, the default) or Detail (about 16 fps, a little more detail per frame). A [01 0x] setting remembered by 4.1.1 is reset to Smooth unless you chose Detail. Sharp snapshot works best with Smooth (its 16 pictures come in about half a second).",
            "Try higher quality now weighs Smooth against Detail by pictures a second × data a picture and says which it recommends.",
            "The connection log shows the bytes of the glasses' 2B frame at every sign-in, and Hardware test T15 also lists photo and media pushes that came without a photo command from the app.",
        ),
        "4.1.1" to listOf(
            "Live view now asks the glasses for their most detailed picture ([01 03]: more data a picture at the same 320×240, so less blur). If they refuse it, or no picture comes in 3 seconds, it tries the next setting down, and remembers the one that worked. Try higher quality also updates it.",
            "The glasses' own mic is loud (peaks at full scale). The voice chain already turns it down to a steady level with no clipping; a test now checks that.",
            "Wi-Fi: the glasses have no Wi-Fi of their own (8 scans and probes found none). Marking a network as a device's is now under an Advanced note; a marked network warns you in case it's your router. Wake says \"Connect the glasses first\" when they aren't on Bluetooth.",
            "Hardware tests: when the glasses aren't connected over Bluetooth, the screen says so at the top and the tests that need them don't run.",
        ),
        "Voice chat" to listOf(
            "Start it with the Hands-free voice chat button on the Assistant tab, by saying \"start voice chat\", or with a double tap on the glasses. Say \"stop voice chat\" (or double tap) to end it; it also ends after a minute with no question.",
            "On the glasses' data-link mic the stream is started once and kept open, so there's no call mode: answers play in Gemini's voice on media audio. Each turn goes to Gemini as the glasses' own Opus sound (about 2 KB a second); if Gemini won't take that, the app sends a WAV instead and remembers which works.",
            "While an answer plays, the mic doesn't pick it up (the echo gate). Speaking clearly louder interrupts it; a tap on the glasses always does. The previous turns are kept, so you can follow up.",
            "Mic audio the glasses start by themselves (their own button or wake word) now goes to voice chat instead of being dropped.",
        ),
        "The mic adapts" to listOf(
            "Voice chat prefers the glasses' own mic stream, then their call audio, then the phone's mic. Live view, a photo coming over, a link under 3 s old or a glasses battery under 20% move it off the glasses by itself; a noisy place makes a single question use call audio, which has the phone's noise suppression. The Assistant tab shows which mic is in use and why.",
            "Every mic now goes through the voice chain: an 80 Hz high-pass, a noise suppressor that tracks the noise floor, automatic level to a steady loudness, and a limiter. Its speech detector looks at loudness, zero crossings and the spectrum, so fans, hum, hiss and clicks don't start a turn.",
            "In voice chat the reply's volume goes up a step in a noisy place and down in a silent room (within a cap you set), and back afterwards. In voice chat on call audio, the call volume follows the media volume.",
        ),
        "Buttons and keys" to listOf(
            "Settings › Glasses buttons: what a tap, double tap, long press, swipes, the photo button's double press, the rear button, the media keys and the voice-dial key do: talk, voice chat, photo, burst photo, sharp snapshot, live view, repeat, volume, flashlight, memo or nothing.",
            "Taps and double taps are told apart by timing. Long press, swipes and the rear button work once Hardware test T1 has learned their codes on your glasses. Every touch push is logged with its bytes and timing.",
            "Battery and charging changes the glasses push are logged and shown (\"Glasses charging (77%)\"). The glasses' own spoken prompts can be set to English in Settings, only if they offer English and aren't English already.",
        ),
        "Sharper pictures" to listOf(
            "Burst photo takes 4 photos (3-6 in Settings › Pictures) while you hold still, about 6 s each, then lines them up to a hundredth of a pixel, leaves out anything that moved, and combines them on a 2× (or 3×) grid with back-projection and a light deconvolution. The small shifts between shots sample the scene between the pixels, which a single photo can't. It's saved as a separate \"-burst\" copy; Gallery › Details says \"Burst ×4, 1280×960 from 640×480\".",
            "Sharp snapshot in live view does the same at once with the last 16 live pictures (no shutter lag).",
            "Honest limits: the glasses send 640×480 photos and a 320×240 live picture. Combining frames recovers detail the pictures aliased and noise hid, about 1.2-1.5× in real resolution when you and the scene hold still; it can't add what the camera never captured. The 4.0 enhanced copy is unchanged.",
        ),
        "Hardware tests" to listOf(
            "Diagnostics › Hardware tests runs the device tests from the hardware map: learn touch codes (T1), the glasses' mic sizes (T2), Ogg Opus against WAV with Gemini (T4), wideband or narrowband call audio (T5), the photo button's double press (T7), raw setup bytes (T13), and the steps for the rest. Results go to the connection log for sharing.",
        ),
    )

    /** Plain text for sharing or the changelog. */
    fun text(): String = buildString {
        appendLine("P3 Companion $VERSION")
        details.forEach { (section, lines) ->
            appendLine()
            appendLine(section)
            lines.forEach { appendLine("• $it") }
        }
    }
}
