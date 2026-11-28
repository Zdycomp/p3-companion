package com.zdycomp.p3companion

/** What's new in this version, shown once after an update and on the About screen. */
object WhatsNew {
    const val VERSION = "4.2.0"

    val headlines = listOf(
        "Taps on the glasses work as media keys: once to talk, twice for a photo, hold for \"what am I looking at\" (Settings: taps go to P3 Companion or your music app)",
        "Remember this and ask my memory, where did I park, spoken reminders and check-ins, all kept on your phone",
        "Look with me, find it in view, read the label, money and colour, people ahead, detailed descriptions and \"clip that\" (the last 30 seconds of live view)",
        "A VIP notification reader (read only), a meeting recorder with summary and action items, and a multi-page document reader",
        "Step-by-step guides, a daily briefing with your calendar, live web answers, sound alerts, an inspection log, find my glasses and SOS",
        "Diagnostics › Full glasses test: every open device test in one guided pass, with one report to share",
    )

    val details = listOf(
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
