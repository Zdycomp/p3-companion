package com.zdycomp.p3companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.1 settings: live view test result, speech service, speak-through and voice commands. */
class LiveVoicePrefsTest {

    @Test fun defaults() {
        val p = Prefs(FakeSharedPreferences())
        assertFalse(p.keepSnapshots)
        assertNull(p.recognizerService)
        assertEquals(Prefs.SpeakThrough.FAST, p.speakThrough)
        assertTrue(p.voiceCommands)
    }

    @Test fun deviceFactsSurviveResetButNeverLeaveInABackup() {
        val p = Prefs(FakeSharedPreferences())
        p.recognizerService = "com.google.android.tts/x.Service"
        p.speakThrough = Prefs.SpeakThrough.CALL
        p.voiceCommands = false
        val json = SettingsBackup.export(p.snapshot(), "3.1.0")
        assertFalse(json.contains("recognizer_service"))
        assertTrue(json.contains("speak_through"))
        assertTrue(json.contains("voice_commands"))
        p.resetToDefaults()
        assertEquals("com.google.android.tts/x.Service", p.recognizerService)
        assertEquals(Prefs.SpeakThrough.FAST, p.speakThrough)
        assertTrue(p.voiceCommands)
    }

}
