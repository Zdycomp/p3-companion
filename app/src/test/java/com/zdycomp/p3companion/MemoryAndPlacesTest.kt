package com.zdycomp.p3companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.TimeZone

/** 4.2: the memory store (#1), the inspection log report (#16) and the place maths (#2, #17, #21). */
class MemoryAndPlacesTest {
    private val utc = TimeZone.getTimeZone("UTC")

    private fun store(): MemoryStore = MemoryStore(File(Files.createTempDirectory("mem").toFile(), "m/memory.jsonl"))

    @Test fun storeRoundTripsUpdatesDeletesAndForgetsAll() {
        val s = store()
        val a = s.add(MemoryEntry(s.newId(1_000), 1_000, MemoryKind.NOTE, "my room is 412"))
        val b = s.add(MemoryEntry(s.newId(2_000), 2_000, MemoryKind.PARKING, "parked here", lat = 41.7798, lon = -71.4373, accuracy = 8f))
        val c = s.add(MemoryEntry(s.newId(3_000), 3_000, MemoryKind.PHOTO, "", photo = "content://media/1", caption = "a red bike, \"Main St\" sign"))
        assertEquals(listOf(a, b, c), s.all())
        assertTrue(a.id != b.id)
        s.update(b.copy(place = "12 Main Street, Cranston"))
        assertEquals("12 Main Street, Cranston", s.latest(MemoryKind.PARKING)?.place)
        s.delete(a.id)
        assertEquals(2, s.all().size)
        s.add(MemoryEntry(s.newId(4_000), 4_000, MemoryKind.LOG, "crack", log = "Kitchen"))
        assertEquals(listOf("Kitchen"), s.logs())
        s.deleteKind(MemoryKind.LOG)
        assertTrue(s.logs().isEmpty())
        s.clear()
        assertTrue(s.all().isEmpty())
    }

    @Test fun badLinesAreSkipped() {
        val f = File(Files.createTempDirectory("mem").toFile(), "memory.jsonl")
        f.writeText("not json\n" + MemoryEntry("x", 5, MemoryKind.NOTE, "ok").toJson() + "\n{\"id\":\"y\"}\n")
        assertEquals(listOf("ok"), MemoryStore(f).all().map { it.text })
    }

    @Test fun recallSendsTextOnlyNewestEntriesAndTheRules() {
        val entries = (1..250).map { MemoryEntry("m$it", it * 60_000L, MemoryKind.NOTE, "note $it") } +
            MemoryEntry("p", 300 * 60_000L, MemoryKind.PHOTO, "", photo = "content://media/9", caption = "keys on the hall table", place = "home")
        val (system, user) = MemoryWire.recall(entries, "where are my keys", "English", 400 * 60_000L, utc)
        assertTrue(system.startsWith("Answer only from these memory entries. Give the entry's time and place. If none answers, say so."))
        assertTrue(system.contains("in English only"))
        assertFalse(user.contains("said: note 51\n")) // only the newest 200 go
        assertTrue(user.contains("note 52"))
        assertTrue(user.contains("photo: keys on the hall table"))
        assertTrue(user.contains("at home"))
        assertFalse(user.contains("content://"))
        assertTrue(user.trimEnd().endsWith("Question: where are my keys"))
    }

    @Test fun offlineSearchFindsTheBestEntry() {
        val e = listOf(
            MemoryEntry("1", 1, MemoryKind.NOTE, "my room is 412"),
            MemoryEntry("2", 2, MemoryKind.NOTE, "the car is on level 3"),
            MemoryEntry("3", 3, MemoryKind.PHOTO, "", caption = "keys next to the coffee machine"),
        )
        assertEquals("1", MemoryWire.best(e, "what's my room number")?.id)
        assertEquals("3", MemoryWire.best(e, "where did I put my keys")?.id)
        assertNull(MemoryWire.best(e, "the weather"))
        assertTrue(MemoryWire.spokenHit(e[0], 10, utc).endsWith("you said: my room is 412."))
        assertEquals("Remembered: my room is 412.", MemoryWire.savedLine(e[0]))
    }

    @Test fun inspectionCsvEscapesAndNamesAreCleaned() {
        val csv = InspectionReport.csv(listOf(
            MemoryEntry("1", 0, MemoryKind.LOG, "leak, under \"sink\"", photo = "content://media/external/images/media/77", caption = "pipe joint leaking",
                lat = 41.5, lon = -71.25, log = "Kitchen"),
        ), utc)
        val lines = csv.trimEnd().split("\r\n")
        assertEquals("time,log,note,tag,latitude,longitude,address,photo", lines[0])
        assertEquals("1970-01-01 00:00:00,Kitchen,\"leak, under \"\"sink\"\"\",pipe joint leaking,41.500000,-71.250000,,77", lines[1])
        assertEquals("Kitchen", InspectionReport.cleanName("kitchen"))
        assertEquals("General", InspectionReport.cleanName("  "))
        assertEquals("Site2", InspectionReport.cleanName("site/2"))
    }

    @Test fun distancesBearingsAndClockDirections() {
        // New York to Los Angeles is about 3,936 km.
        assertEquals(3_936.0, Geo.distance(40.7128, -74.0060, 34.0522, -118.2437) / 1000, 10.0)
        assertEquals(90.0, Geo.bearing(0.0, 0.0, 0.0, 1.0), 0.01)
        assertEquals(0.0, Geo.bearing(0.0, 0.0, 1.0, 0.0), 0.01)
        assertEquals(12, Geo.clock(10.0, 0.0))
        assertEquals(3, Geo.clock(90.0, 0.0))
        assertEquals(10, Geo.clock(300.0, 0.0))
        assertEquals(6, Geo.clock(0.0, 180.0))
        assertEquals(9, Geo.clock(0.0, 90.0))
        assertEquals("north-east", Geo.compassWord(40.0))
        assertEquals("north", Geo.compassWord(350.0))
    }

    @Test fun spokenDirections() {
        // About 222 m north.
        val s = Geo.spokenTo("your car", 41.0, -71.0, 41.002, -71.0, heading = 60.0)
        assertEquals("Your car is 220 metres away, at 10 o'clock.", s)
        assertEquals("Your car is 220 metres away, to the north.", Geo.spokenTo("your car", 41.0, -71.0, 41.002, -71.0, heading = null))
        assertEquals("Your car is right here, within 15 metres.", Geo.spokenTo("your car", 41.0, -71.0, 41.00005, -71.0, heading = 0.0))
        assertTrue(Geo.spokenTo("your car", 41.0, -71.0, 41.002, -71.0, null, imperial = true).startsWith("Your car is 730 feet away"))
        assertEquals("1.3 kilometres", Geo.spokenDistance(1_300.0))
        assertEquals("2 kilometres", Geo.spokenDistance(2_000.0))
        assertEquals("1 mile", Geo.spokenDistance(1_609.344, imperial = true))
    }

    @Test fun mapsLinksAndAddresses() {
        assertEquals("google.navigation:q=41.779800,-71.437300&mode=w", Geo.walkTo(41.7798, -71.4373))
        assertEquals("google.navigation:q=the+public+library&mode=w", Geo.walkTo("the public library"))
        assertEquals("https://maps.google.com/?q=41.779800,-71.437300", Geo.mapLink(41.7798, -71.4373))
        assertEquals("12 Main Street, Cranston", Geo.address("12", "Main Street", "Cranston"))
        assertEquals("Cranston", Geo.address(null, " ", "Cranston"))
        assertEquals("Somewhere 1", Geo.address(null, null, null, "Somewhere 1"))
        assertTrue(Geo.goodEnough(12f))
        assertFalse(Geo.goodEnough(45f))
        assertFalse(Geo.goodEnough(null))
    }
}
