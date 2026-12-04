package com.zdycomp.p3companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.GregorianCalendar
import java.util.TimeZone

/** 4.2: reminders (#3, #18), guides (#7), documents (#10), web answers (#12), colours (#22), briefing (#11, #20), SOS, faces (#23, #25), replies (#24). */
class FeatureLogicTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val now = GregorianCalendar(utc).apply { set(2026, 10, 28, 14, 0, 0); set(java.util.Calendar.MILLISECOND, 0) }.timeInMillis

    // ---- reminders ----

    @Test fun requestBodies() {
        val search = Json.parse(FeatureWire.searchBody("S", listOf(AiTurn(true, "is the pharmacy open")))) as Map<*, *>
        assertEquals(listOf(mapOf("google_search" to emptyMap<String, Any?>())), search["tools"])
        assertFalse(Json.write(search).contains("functionDeclarations"))
        // The voice-chat stream: search replaces the functions; a look-with-me frame rides on the question.
        val s = AiWire.buildStream(AiProvider.GEMINI, "AIzaKEY12345", "gemini-3.5-flash", "S", listOf(AiTurn(true, "q")), tools = true, search = true)
        assertTrue(s.body.contains("google_search") && !s.body.contains("functionDeclarations"))
        val f = AiWire.buildStream(AiProvider.GEMINI, "AIzaKEY12345", "gemini-3.5-flash", "S", listOf(AiTurn(true, "q")), tools = true, image = byteArrayOf(1, 2, 3))
        assertTrue(f.body.contains("inline_data") && f.body.contains("functionDeclarations"))
    }

    // ---- web answers ----

    @Test fun currentFactQuestionsGetSearch() {
        listOf("is the pharmacy open now", "what's the weather tomorrow", "score of the game tonight", "who won the election", "latest news",
            "is Target open on Sunday").forEach { assertTrue(it, WebAnswers.looksCurrent(it)) }
        listOf("what is the capital of France", "tell me a joke about pizza", "how do I boil an egg", "what is this plant").forEach { assertFalse(it, WebAnswers.looksCurrent(it)) }
        val chunk = Json.parse("""{"candidates":[{"content":{"parts":[{"text":"Yes"}]},"groundingMetadata":{"groundingChunks":[
            {"web":{"uri":"https://cvs.com/store/1","title":"CVS Pharmacy"}},{"web":{"uri":"https://www.yelp.com/x"}},{"web":{"uri":"https://cvs.com/2","title":"CVS Pharmacy"}}]}}]}""") as Map<*, *>
        assertEquals(listOf("CVS Pharmacy", "www.yelp.com"), WebAnswers.sources(chunk))
        assertEquals("Sources: CVS Pharmacy, www.yelp.com", WebAnswers.sourcesLine(WebAnswers.sources(chunk)))
        assertNull(WebAnswers.sourcesLine(emptyList()))
    }

    // ---- colours ----

    @Test fun facesAreCountedAndBlurredNeverNamed() {
        assertTrue(FacePolicy.aboutPerson("who is this"))
        assertTrue(FacePolicy.aboutPerson("what is she wearing"))
        assertFalse(FacePolicy.aboutPerson("what does this sign say"))
        val w = 40; val h = 40
        val px = IntArray(w * h) { i -> if ((i % w + i / w) % 2 == 0) Tonal.argb(255, 255, 255) else Tonal.argb(0, 0, 0) }
        FacePolicy.pixelate(px, w, h, 20, 20, 8, block = 4)
        // Inside the circle the checkerboard is gone (one average per block); outside it stays.
        assertEquals(px[20 * w + 20], px[20 * w + 21])
        assertTrue(px[0] != px[1])
    }

    // ---- replies ----

    @Test fun promptsFollowTheSpecs() {
        assertTrue(FeatureWire.LOOK_RULE.startsWith("You can see what the user sees in the attached frame, taken just now."))
        assertEquals(120_000L, FeatureWire.LOOK_IDLE_MS)
    }

    @Test fun newSettingsDefaultsAndBackup() {
        val p = Prefs(FakeSharedPreferences())
        assertTrue(p.webAnswers); assertTrue(p.parkingPhoto)
        assertFalse(p.blurFaces)
        assertEquals("General", p.currentLog)
        p.currentLog = "site/2"
        assertEquals("Site2", p.currentLog)
        p.blurFaces = true
        val text = SettingsBackup.export(p.snapshot(), "4.2.0")
        assertTrue(text.contains("\"blur_faces\":true"))
    }
}
