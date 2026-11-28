package com.zdycomp.p3companion

import java.net.URLEncoder
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * 4.2: on-phone place maths for "Where did I park" (#2), "Where am I / take me to" (#21), the glasses'
 * last-seen place (#17) and SOS (#18). No internet: GPS from the phone, the compass for "o'clock".
 * Pure Kotlin, JVM-tested.
 */
object Geo {
    private const val R = 6_371_000.0

    /** Great-circle distance in metres. */
    fun distance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dp = Math.toRadians(lat2 - lat1); val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * R * atan2(sqrt(a), sqrt(1 - a))
    }

    /** Initial bearing from 1 to 2 in degrees, 0 = north, clockwise, 0..360. */
    fun bearing(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dl = Math.toRadians(lon2 - lon1)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    /** 1..12 o'clock for a target at [bearing] when facing [heading] (12 = straight ahead). */
    fun clock(bearing: Double, heading: Double): Int {
        val rel = ((bearing - heading) % 360.0 + 360.0) % 360.0
        val h = (rel / 30.0).roundToInt() % 12
        return if (h == 0) 12 else h
    }

    private val COMPASS = listOf("north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west")

    fun compassWord(bearing: Double): String = COMPASS[(((bearing % 360 + 360) % 360) / 45.0).roundToInt() % 8]

    /** "240 metres", "1.3 kilometres", "35 metres"; [imperial] gives feet and miles. */
    fun spokenDistance(m: Double, imperial: Boolean = false): String {
        if (imperial) {
            val ft = m * 3.28084
            return if (ft < 1000) "${((ft / 10).roundToInt() * 10).coerceAtLeast(10)} feet"
            else String.format(Locale.US, "%.1f miles", m / 1609.344).replace(".0 miles", " miles").let { if (it == "1 miles") "1 mile" else it }
        }
        return when {
            m < 20 -> "${m.roundToInt().coerceAtLeast(1)} metres"
            m < 1000 -> "${(m / 10).roundToInt() * 10} metres"
            else -> String.format(Locale.US, "%.1f kilometres", m / 1000).replace(".0 kilometres", " kilometres")
        }
    }

    /**
     * "Your car is 240 metres away, at 10 o'clock." With no compass heading the direction is a compass
     * word ("to the north-east"); within 15 m it says you're there.
     */
    fun spokenTo(what: String, fromLat: Double, fromLon: Double, toLat: Double, toLon: Double, heading: Double?, imperial: Boolean = false): String {
        val d = distance(fromLat, fromLon, toLat, toLon)
        if (d < 15) return "${what.replaceFirstChar { it.uppercase() }} is right here, within 15 metres."
        val b = bearing(fromLat, fromLon, toLat, toLon)
        val dir = if (heading != null) "at ${clock(b, heading)} o'clock" else "to the ${compassWord(b)}"
        return "${what.replaceFirstChar { it.uppercase() }} is ${spokenDistance(d, imperial)} away, $dir."
    }

    /** Google Maps walking navigation to a point (works with any app that takes geo navigation intents). */
    fun walkTo(lat: Double, lon: Double): String = String.format(Locale.US, "google.navigation:q=%.6f,%.6f&mode=w", lat, lon)

    /** Walking navigation to a place name ("the library"). */
    fun walkTo(place: String): String = "google.navigation:q=" + URLEncoder.encode(place.trim(), "UTF-8") + "&mode=w"

    /** A map link anyone can open, for SOS texts. */
    fun mapLink(lat: Double, lon: Double): String = String.format(Locale.US, "https://maps.google.com/?q=%.6f,%.6f", lat, lon)

    /** A fix good enough for parking: ≤ 20 m (the spec), or the best within the wait when none is. */
    fun goodEnough(accuracyM: Float?): Boolean = accuracyM != null && accuracyM <= 20f

    /** A spoken street address from its parts ("12 Main Street, Cranston"), skipping blanks and repeats. */
    fun address(number: String?, street: String?, locality: String?, fallback: String? = null): String? {
        val first = listOfNotNull(number?.trim()?.takeIf { it.isNotEmpty() }, street?.trim()?.takeIf { it.isNotEmpty() }).joinToString(" ")
        val parts = listOfNotNull(first.takeIf { it.isNotEmpty() }, locality?.trim()?.takeIf { it.isNotEmpty() && it != first })
        return parts.joinToString(", ").ifEmpty { fallback?.trim()?.takeIf { it.isNotEmpty() } }
    }
}
