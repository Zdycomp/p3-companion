package com.zdycomp.p3companion

/*
 * 4.2.2, a stability release: the small decisions behind "the media keys never get in the way", "it works
 * without a Gemini key" and the forget rules. Pure Kotlin (no android.*), JVM-tested. 4.3.0 removed the guide,
 * SOS, page-scan and internal-action rules with their features.
 */

/** When the app may hold the glasses' media keys with the app off screen. */
object KeyOwnership {
    /** What a tap can do with the app in the background: no screen, no microphone, no Gemini. */
    val BACKGROUND_ACTIONS: Set<HwAction> = setOf(HwAction.TAKE_PHOTO, HwAction.BURST_PHOTO, HwAction.FLASHLIGHT, HwAction.VOLUME_UP, HwAction.VOLUME_DOWN)

    fun worksInBackground(a: HwAction): Boolean = a in BACKGROUND_ACTIONS

    /**
     * True when the glasses' tap (play/pause, what music uses) still does something with the app in the background,
     * after the no-key fallback. Otherwise the keys go back to the music app as soon as the app leaves the screen.
     */
    fun tapWorksInBackground(map: Map<Gesture, HwAction>, hasKey: Boolean): Boolean =
        worksInBackground(NoKey.action(GestureMap.actionFor(map, Gesture.MEDIA_PLAY_PAUSE), hasKey))

    /**
     * 4.2.3: a glasses feature is running, so the app owns the media keys whether it's on screen or not: voice chat
     * or look with me (4.3.0 cut conversation translate, meetings, page scans and guides).
     */
    fun featureRunning(voiceChat: Boolean, look: Boolean): Boolean = voiceChat || look
}

/** What the glasses' inputs do while no AI key is set, so the defaults still do something useful. */
object NoKey {
    /** Said once a run when a tap can't start a voice question at all. */
    const val TALK = "Add a Gemini key to talk to me."

    /**
     * "What am I looking at" needs the AI: without a key the same input takes a photo instead. 4.2.4: hands-free voice
     * chat needs Gemini to write down what's said, so without a key its input listens for one offline voice command
     * (like a tap) instead of only showing the key message.
     */
    fun action(a: HwAction, hasKey: Boolean): HwAction = when {
        hasKey -> a
        a == HwAction.LOOK -> HwAction.TAKE_PHOTO
        a == HwAction.VOICE_CHAT_TOGGLE -> HwAction.VOICE_TURN
        else -> a
    }

    /** 4.2.4: without a key, offline voice commands are always on (nothing else can use what's said). */
    fun commandsOn(setting: Boolean, hasKey: Boolean): Boolean = setting || !hasKey

    /**
     * 4.2.4: what's spoken when an offline listen (no key) gave no command: says which mic listened, so you know
     * whether the glasses' mic or the phone's was used, and one command to try.
     */
    fun missLine(heard: String?, mic: String?): String {
        val on = mic?.let { " on the $it" } ?: ""
        return if (heard.isNullOrBlank()) "I didn't hear a command$on. Try: take a picture."
        else "That's not a command I know$on. Try: take a picture."
    }

    /**
     * 4.2.4: without a key, the glasses' call-audio mic is tried for an offline command when the glasses are the phone's
     * headset and Test voice never tried it ([scoScore] 0), before the phone's mic; the probe for sound and the usual
     * scoring then decide (two misses and it's left out, as after Test voice). With a key, or once scored, [routes] stays.
     */
    fun offlineRoutes(routes: List<MicRoute>, hasKey: Boolean, useGlasses: Boolean, headset: Boolean, scoScore: Int): List<MicRoute> =
        if (hasKey || !useGlasses || !headset || scoScore != 0 || MicRoute.GLASSES_SCO in routes) routes
        else listOf(MicRoute.GLASSES_SCO) + routes

    /** 4.2.4: the line shown when a tap starts an offline listen: which mic listens for the command. */
    fun listeningLine(mic: String): String = "Listening for a voice command on the $mic"

    enum class Tap {
        /** The usual voice question (an AI key is set). */
        ASK,
        /** No key: the phone's speech recognizer listens for an offline voice command ("take a picture"). */
        LISTEN_OFFLINE,
        /** No key and no recognizer: [TALK] is said, once a run. */
        SAY_ONCE,
        /** No key, no recognizer, and [TALK] was already said: nothing is spoken again. */
        QUIET,
    }

    fun tap(hasKey: Boolean, recognizer: Boolean, saidThisRun: Boolean): Tap = when {
        hasKey -> Tap.ASK
        recognizer -> Tap.LISTEN_OFFLINE
        !saidThisRun -> Tap.SAY_ONCE
        else -> Tap.QUIET
    }
}

/** Which memories "forget that", "forget all" and recall may touch. */
object MemoryRules {
    /** Entries the app makes by itself (where the glasses were last connected): never forgotten by voice, never recalled. */
    fun automatic(e: MemoryEntry): Boolean = e.kind == MemoryKind.GLASSES_SEEN

    fun recallable(all: List<MemoryEntry>): List<MemoryEntry> = all.filterNot(::automatic)

    /** What "forget that" deletes after the spoken yes: the newest entry the owner made. */
    fun lastForgettable(all: List<MemoryEntry>): MemoryEntry? = all.lastOrNull { !automatic(it) }

    /** The question asked before "forget that". */
    fun forgetQuestion(e: MemoryEntry?): String =
        if (e == null) "There's nothing to forget. Say no." else "Forget " + MemoryRules.what(e) + "? Say yes or no."

    fun what(e: MemoryEntry): String = "\"" + e.text.ifBlank { e.caption ?: e.kind.label }.trim().take(60) + "\""
}
