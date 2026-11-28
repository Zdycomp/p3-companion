# P3 Companion

A clean, English Android app that replaces LensMoo for NovaSight P3 camera glasses and other glasses
that use it (Shenju "XK" family). No account, no ads. Everything works offline except the Assistant,
which talks only to the AI service you choose, with your own key.

## What it does

| Tab | What you get |
|---|---|
| **Import** | Plug the glasses into the phone with their magnetic USB cable. The app copies new photos, videos and voice recordings into your gallery (album "P3 Glasses"), skips ones it already has, and can start by itself when the glasses are plugged in. Optional: delete from the glasses after each verified copy. 3.8: every file's pixel size and file size, a byte-for-byte check of each photo, and one line comparing cable photos with Bluetooth photos. |
| **Gallery** | Everything imported, newest first, filter by photos, videos or audio. Tap to open, press and hold to share or delete. **Details** (3.8) shows a photo's real pixel size and file size, and (4.0) when a copy was enhanced on the phone. |
| **Glasses** | **Pair new glasses** in the app (Classic Bluetooth search, low-energy duplicates hidden), then connect (even before the key is added: the app shows what the glasses answer and walks you through finishing setup) and sign in with your own key. Battery and charging, **Take photo** (saved straight to the gallery), photos from the glasses' own button saved automatically, even with the app closed (a notification keeps the link up and it reconnects by itself when the glasses come back). **Live view and record to phone**: the glasses' camera streamed live, recorded as MP4 to Movies › album (optionally with the phone's mic), with native-size snapshots; fit/fill, rotate, pinch zoom, full screen, a live latency readout, automatic reopen after a Bluetooth drop, and an opt-in "Try higher quality" test. **Voice recorder** using the glasses' microphone when they're your phone's headset. Record on the glasses for models that store video. **Diagnostics** checks every step and makes a shareable report (key and address hidden); **Find full-size photos** (3.8) measures a Bluetooth photo and asks the glasses, safely, whether they hold a larger copy. **Wi-Fi** (3.8, network controller in 3.9): the phone's Wi-Fi state and connection details (link speed, IP, gateway, DNS, a 60 s signal trace), every network and Wi-Fi Direct device nearby, **Join on this phone** for ordinary networks (Android's own Add networks dialog), **For this app only** for the glasses, **Wake the glasses' Wi-Fi**, and a look at what answers on the glasses' network. |
| **Assistant** | AI with Google Gemini (free key from Google AI Studio) or Anthropic Claude. **Voice chat**: tap, ask, hear the answer through the glasses (or tap the glasses' touch pad). **Live translation** between two languages with a swap button. **Conversation translate** (3.6) keeps listening, translates every phrase (one-way, auto-detect or two-way), shows and saves a timed log you can read, hear again, share or delete, and can keep going in the background. **Ask about a photo**: pick one, use the glasses' last photo, or take a new one with the glasses; presets for describing a scene, identifying plants and animals, food and calories, and reading and translating text. Answers always come in your chosen reply language. |
| **SupRevolt** (3.2) | Send a glasses photo, any document or typed text to **your own SupRevolt server**, which runs every scan you've built (fine-print traps, Jargonary, photo text, Gradle fixes, code fixes, Ever, Accord, DNA) in a fixed order and answers with a verdict and a 0 to 256 confidence per scan. Say **"scan this"** and the glasses take the photo and the verdict is read back. Open it from Settings, the Glasses or Assistant tab, or the Gallery (Send to SupRevolt). |
| **Settings** | Grouped into Appearance, Glasses, Capture, Import, Assistant, Privacy, Storage, Backup and About. Every change saves instantly. |

## New in 4.2

- **Taps as media keys:** once to talk, twice for a photo, hold for "what am I looking at"; Settings chooses whether the
  glasses' taps go to P3 Companion or your music app.
- **Features screen** (Assistant tab › Features): remember this and ask my memory, where did I park, spoken reminders,
  look with me, "clip that" (the last 30 s of live view), a VIP notification reader (read only), a meeting recorder with summary, step-by-step guides, find it in
  view, label, money and colour, a multi-page document reader, a daily briefing with your calendar, live web answers,
  sound alerts, an inspection log, find my glasses, SOS and check-in, where am I, and a translation reply helper. Each
  works by voice, in your own words through Gemini, and with a button. Everything stays on the phone unless it goes to
  Gemini for that request. See docs/VOICE-COMMANDS.md §2.11.
- **Diagnostics › Full glasses test:** every open device test in one guided pass, with one report to share.

## New in 4.0

- **Microphone:** with a Gemini key, the app records the mic itself (noise suppression, auto gain, echo cancelling)
  and Gemini writes down what you said, with a live level meter and an optional hold to talk. The phone's
  recognizer is the offline fallback.
- **Gemini's voice** speaks every reply (30 voices, Kore by default, preview in Settings); the phone's Google voice
  in your reply language is the fallback.
- **Simple commands:** 12 easy offline commands, and anything else in your own words through Gemini function
  calling ([docs/SIMPLE-COMMANDS.md](docs/SIMPLE-COMMANDS.md)). Every old phrase still works.
- **Flashlight** that stays on until you turn it off: Glasses tab toggle, Quick Settings tile, Turn off in the
  notification, optional auto-off.
- **Sharper pictures:** an enhanced 1280×960 copy of each 640×480 Bluetooth photo (the original is kept) and
  optional live sharpening. The glasses send no bigger size over Bluetooth, and they have no Wi-Fi.

## New in 3.2: SupRevolt

- **One server, every scan.** The server lives in [`server/`](server/README.md) (Python standard library, nothing to
  install). Same input, same answer; AI scans use your own Gemini or Claude key on the server and say "unknown" without one.
- **In the app:** Settings › SupRevolt takes the server's https:// address and the token it prints once (kept private,
  shown masked, never in a settings backup). Pick scans or All, see the verdict and a confidence bar per scan, share a
  report without the address or token.
- **Free hosting:** step-by-step Oracle Cloud Always Free setup from a phone, or Render as a fallback, in
  [server/README.md](server/README.md). Design: [docs/SUPREVOLT-ARCHITECTURE.md](docs/SUPREVOLT-ARCHITECTURE.md).

## New in 3.0

- **Look**: Material You colors from your wallpaper (Android 12+) or an accent preset (Violet, Ocean, Emerald, Sunset, Rose, Graphite, any hue), pure black for OLED, high contrast, four text sizes, reduce motion, vibration on taps. New icons, bottom bar with an animated indicator, tonal cards, snackbars and sheets.
- **Glasses tab**: hero card with a battery ring and connection chip, a big shutter, a record-on-glasses button, a 3/5/10 s self-timer, last-photo thumbnail.
- **Glasses options**: connect when the app opens and reconnect after a drop as separate switches, keep connected in the background (on by default), low-battery alert, photo-saved notification with the picture, phone shutter sound and vibration, open the photo after taking it, minimal connection notification.
- **Shortcuts**: a Quick Settings tile (one tap takes a photo while connected) and long-press app shortcuts for Take photo, Live view and Voice chat.
- **Gallery**: select several to share or delete, sort (newest, oldest, largest, name), 2 to 5 columns, ask the Assistant about a photo.
- **Assistant**: voice speed and pitch with a sample, how many messages are remembered, editable quick photo questions, chat bubbles, option to show voice answers without reading them aloud.
- **Privacy and more**: lock the app with fingerprint, face or screen lock; hide the app in Recents; save and restore settings to a file (keys are never written); storage used and clear temporary files; About screen with What's new.

See [CHANGELOG.md](CHANGELOG.md).

## One-time setup for Bluetooth control

The glasses only accept commands from an app that signs in with **your own LensMoo account ID**. The
app finds it on your phone from Android's Bluetooth log: turn on the Bluetooth HCI snoop log (Enabled,
not Filtered), connect LensMoo once, take a bug report and share it straight to P3 Companion from the
bug report notification. The key is stored only in the app's private storage and never uploaded or
shown in full. Steps are on the Glasses tab. If anything doesn't work, open **Diagnostics** (Glasses tab
or Settings) and share the report.

## Setting up the Assistant

1. Get a key: a free Gemini key at https://aistudio.google.com/apikey, or a Claude key from your Anthropic account.
2. Open the **Assistant** tab and paste it. The key is kept only in the app's private storage and shown masked.
3. To talk and listen through the glasses, keep them connected as your phone's Bluetooth headset
   (they usually are after pairing). Without that, the phone's mic and speaker are used.

Defaults: Gemini model `gemini-2.5-flash`, Claude model `claude-sonnet-5-5`, replies in English. You can change all
three in Settings. Speech recognition and voices come from your phone (Google's speech services and text-to-speech).

## Install on a phone

Every push to `main` builds the APK on GitHub Actions and posts it to the **Latest build** release.
Open the release on your phone, tap `P3-Companion.apk`, and allow installs from your browser when asked.

## Build it yourself

```
./gradlew assembleDebug
```

Requires JDK 17 and the Android SDK (compileSdk 35). The app uses no libraries, only Android's framework,
and supports Android 11 and newer.

## Credits

Bluetooth protocol from the MIT-licensed [XK One Pro SDK](https://github.com/beneduzi/xk-one-pro-sdk).
See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
