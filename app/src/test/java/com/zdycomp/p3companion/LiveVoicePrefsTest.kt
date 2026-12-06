package com.zdycomp.p3companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.1 settings: live view test result, speech service, the glasses' mic and voice commands (4.4.0: speak-through cut). */
class LiveVoicePrefsTest {

    @Test fun defaults() {
        val p = Prefs(FakeSharedPreferences())
        assertFalse(p.keepSnapshots)
        assertNull(p.recognizerService)
        assertTrue(p.useGlassesAudio)
        assertTrue(p.voiceCommands)
    }

    @Test fun deviceFactsSurviveResetButNeverLeaveInABackup() {
        val p = Prefs(FakeSharedPreferences())
        p.recognizerService = "com.google.android.tts/x.Service"
        p.useGlassesAudio = false
        p.voiceCommands = false
        val json = SettingsBackup.export(p.snapshot(), "3.1.0")
        assertFalse(json.contains("recognizer_service"))
        assertTrue(json.contains("glasses_audio"))
        // 4.4.0: "Speak through: Call audio" was cut with call audio in the voice path.
        assertFalse(json.contains("speak_through"))
        assertTrue(json.contains("voice_commands"))
        p.resetToDefaults()
        assertEquals("com.google.android.tts/x.Service", p.recognizerService)
        assertTrue(p.useGlassesAudio)
        assertTrue(p.voiceCommands)
    }

}
