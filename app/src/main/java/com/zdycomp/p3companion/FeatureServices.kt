package com.zdycomp.p3companion

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.PointF
import android.graphics.drawable.Icon
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Calendar
import java.util.concurrent.Executors

/*
 * 4.2: the Android side of the features kept in 4.3.0 (Settings › Advanced › Experiments): the memory store,
 * location and compass, faces and the find tone. 4.3.0 cut reminders, the notification reader, the meeting
 * recorder and the sound-alert listener.
 * Everything stays on the phone; only a request the owner makes goes to Gemini.
 */

object FeatureStores {
    @Volatile private var memory: MemoryStore? = null

    fun memory(ctx: Context): MemoryStore = memory ?: synchronized(this) {
        memory ?: MemoryStore(File(ctx.applicationContext.filesDir, "memory/memory.jsonl")).also { memory = it }
    }

    val io = Executors.newSingleThreadExecutor { r -> Thread(r, "p3-features").apply { isDaemon = true } }
}

object FeatureNotify {
    const val CHANNEL = "p3_features"
    const val ALERTS = "p3_alerts"

    fun channels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Features", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Features at work"
        })
        nm.createNotificationChannel(NotificationChannel(ALERTS, "Alerts", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Low glasses battery and other alerts"
            enableVibration(true)
        })
    }

    /** Opens the app. */
    fun openApp(ctx: Context, action: String? = null, req: Int = 0): PendingIntent = PendingIntent.getActivity(
        ctx, req, internal(ctx, action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** An intent for MainActivity. */
    fun internal(ctx: Context, action: String?): Intent = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .also { i -> action?.let { i.action = it } }

    /** 4.2.2: whether the app may post notifications (Android 13+ asks; they can also be switched off). */
    fun allowed(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        return runCatching { ctx.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() ?: false }.getOrDefault(false)
    }

    /** Posts a notification; 4.2.2: false when notifications are off (nothing was shown). */
    fun show(ctx: Context, id: Int, title: String, text: String, alert: Boolean, content: PendingIntent? = null, vararg actions: Notification.Action): Boolean {
        channels(ctx)
        if (!allowed(ctx)) return false
        val n = Notification.Builder(ctx, if (alert) ALERTS else CHANNEL)
            .setSmallIcon(if (alert) android.R.drawable.ic_lock_idle_alarm else android.R.drawable.ic_dialog_info)
            .setContentTitle(title).setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true).setContentIntent(content ?: openApp(ctx))
            .setCategory(if (alert) Notification.CATEGORY_REMINDER else Notification.CATEGORY_STATUS)
        actions.forEach { n.addAction(it) }
        return runCatching { ctx.getSystemService(NotificationManager::class.java)?.notify(id, n.build()) }.isSuccess
    }

    fun cancel(ctx: Context, id: Int) { runCatching { ctx.getSystemService(NotificationManager::class.java)?.cancel(id) } }
}

/** Phone location (when-in-use only: asked from the app on screen), compass heading and street address. */
object PhonePlace {
    private val main = Handler(Looper.getMainLooper())

    fun allowed(ctx: Context): Boolean = ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /**
     * The best fix within [maxWaitMs], stopping early at [wantM] metres (FEATURE-RESEARCH #2: up to 10 s for
     * ≤20 m). A recent last-known fix counts too. [done] runs on the main thread, null without a fix.
     */
    @Suppress("MissingPermission")
    fun current(ctx: Context, maxWaitMs: Long = 10_000, wantM: Float = 20f, done: (Location?) -> Unit) {
        val lm = ctx.getSystemService(LocationManager::class.java)
        if (lm == null || !allowed(ctx)) { main.post { done(null) }; return }
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
        var best: Location? = providers.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .filter { System.currentTimeMillis() - it.time < 60_000 }.minByOrNull { it.accuracy }
        if (best != null && best.accuracy <= wantM) { val b = best; main.post { done(b) }; return }
        if (providers.isEmpty()) { val b = best; main.post { done(b) }; return }
        var finished = false
        lateinit var listener: LocationListener
        val finish = {
            if (!finished) {
                finished = true
                runCatching { lm.removeUpdates(listener) }
                done(best)
            }
        }
        listener = LocationListener { loc ->
            if (best == null || loc.accuracy < best!!.accuracy) best = loc
            if (loc.accuracy <= wantM) finish()
        }
        providers.forEach { p -> runCatching { lm.requestLocationUpdates(p, 500L, 0f, listener, Looper.getMainLooper()) } }
        main.postDelayed({ finish() }, maxWaitMs)
    }

    /**
     * The phone's compass heading in degrees (0 = north), or null without a sensor or a reading in 1.5 s. 4.4.1: from
     * true north, like [Geo.bearing]: the sensor gives magnetic north, so [at]'s declination is added (about 14° west in
     * Rhode Island; 4.4.0 left it out, so "o'clock" answers were often an hour off).
     */
    fun heading(ctx: Context, at: Location?, done: (Double?) -> Unit) {
        val decl = at?.let { runCatching {
            android.hardware.GeomagneticField(it.latitude.toFloat(), it.longitude.toFloat(), it.altitude.toFloat(), System.currentTimeMillis()).declination.toDouble()
        }.getOrNull() } ?: 0.0
        val sm = ctx.getSystemService(SensorManager::class.java)
        val sensor = sm?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) ?: run { main.post { done(null) }; return }
        val readings = ArrayList<Double>()
        var finished = false
        lateinit var l: SensorEventListener
        val finish = {
            if (!finished) {
                finished = true
                runCatching { sm.unregisterListener(l) }
                // Circular mean of the readings.
                done(if (readings.isEmpty()) null else {
                    val sx = readings.sumOf { Math.sin(Math.toRadians(it)) }; val cx = readings.sumOf { Math.cos(Math.toRadians(it)) }
                    Compass.trueHeading((Math.toDegrees(Math.atan2(sx, cx)) + 360) % 360, decl)
                })
            }
        }
        l = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                val r = FloatArray(9); val o = FloatArray(3)
                SensorManager.getRotationMatrixFromVector(r, e.values)
                SensorManager.getOrientation(r, o)
                readings += (Math.toDegrees(o[0].toDouble()) + 360) % 360
                if (readings.size >= 8) finish()
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        runCatching { sm.registerListener(l, sensor, SensorManager.SENSOR_DELAY_UI) }.onFailure { main.post { done(null) }; return }
        main.postDelayed({ finish() }, 1_500)
    }

    /** "12 Main Street, Cranston" from the phone's geocoder (may use the network), or null. [done] on the main thread. */
    fun address(ctx: Context, lat: Double, lon: Double, done: (String?) -> Unit) {
        FeatureStores.io.execute {
            val text = runCatching {
                if (!android.location.Geocoder.isPresent()) return@runCatching null
                @Suppress("DEPRECATION")
                val a = android.location.Geocoder(ctx, java.util.Locale.getDefault()).getFromLocation(lat, lon, 1)?.firstOrNull() ?: return@runCatching null
                Geo.address(a.subThoroughfare, a.thoroughfare, a.locality, a.getAddressLine(0))
            }.getOrNull()
            main.post { done(text) }
        }
    }

    /** The town or city alone, for the weather question. */
    fun locality(ctx: Context, lat: Double, lon: Double, done: (String?) -> Unit) {
        FeatureStores.io.execute {
            val text = runCatching {
                @Suppress("DEPRECATION")
                android.location.Geocoder(ctx, java.util.Locale.getDefault()).getFromLocation(lat, lon, 1)?.firstOrNull()?.let { it.locality ?: it.subAdminArea ?: it.adminArea }
            }.getOrNull()
            main.post { done(text) }
        }
    }
}

/** Faces: counted and blurred on the phone with android.media.FaceDetector. Nobody is ever identified. */
object FaceTools {
    /** Face centres (x, y) and eye distances in [bmp]'s pixels. */
    fun find(bmp: Bitmap, max: Int = 8): List<Triple<Float, Float, Float>> = runCatching {
        val w = bmp.width and 1.inv()
        val src = if (bmp.config == Bitmap.Config.RGB_565 && w == bmp.width) bmp else Bitmap.createBitmap(w, bmp.height, Bitmap.Config.RGB_565).also { out ->
            android.graphics.Canvas(out).drawBitmap(bmp, 0f, 0f, null)
        }
        val faces = arrayOfNulls<android.media.FaceDetector.Face>(max)
        val n = android.media.FaceDetector(src.width, src.height, max).findFaces(src, faces)
        val pt = PointF()
        (0 until n).mapNotNull { i -> faces[i]?.takeIf { it.confidence() >= 0.3f }?.let { it.getMidPoint(pt); Triple(pt.x, pt.y, it.eyesDistance()) } }
    }.getOrDefault(emptyList())

    /** 4.5.0: how many faces the last [blur] pixelated (the Device check's P14 reads the log line). */
    @Volatile var lastBlurred = 0

    /** A copy of [jpeg] with faces pixelated; the same bytes when none is found. */
    fun blur(jpeg: ByteArray): ByteArray = runCatching {
        lastBlurred = 0
        val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return jpeg
        val faces = find(bmp)
        lastBlurred = faces.size
        if (faces.isEmpty()) return jpeg
        val w = bmp.width; val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        faces.forEach { (x, y, eyes) -> FacePolicy.pixelate(px, w, h, x.toInt(), (y + eyes * 0.3f).toInt(), (eyes * 1.6f).toInt().coerceAtLeast(8), (w / 40).coerceAtLeast(6)) }
        val out = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.JPEG, 88, it) }.toByteArray()
    }.getOrDefault(jpeg)
}

/**
 * "Find my glasses": a loud repeating tone on media audio (A2DP: the glasses' speakers when they're the phone's
 * audio), until stopped. 4.2.1: with a [Context] the media volume goes to full for the tone and back after. The
 * glasses' own find command (5110 / 5120) isn't used: the E13C-5 answers it with "not supported".
 */
object FindTone {
    private val main = Handler(Looper.getMainLooper())
    private var tone: ToneGenerator? = null
    private var until = 0L
    private var am: AudioManager? = null
    private var volumeBefore = -1
    val playing: Boolean get() = tone != null

    private val beat = object : Runnable {
        override fun run() {
            val t = tone ?: return
            if (SystemClock.elapsedRealtime() > until) { stop(); return }
            runCatching { t.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 900) }
            main.postDelayed(this, 1_500)
        }
    }

    private var prefs: Prefs? = null

    /**
     * 4.2.2: the volume from before a find tone that never got to put it back (the app was closed during the
     * tone) is restored: at the next start of the app or of the tone.
     */
    fun restoreSaved(context: Context) {
        val p = Prefs(context)
        val v = p.findToneVolume
        if (v < 0 || tone != null) return
        context.applicationContext.getSystemService(AudioManager::class.java)?.let { m -> runCatching { m.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0) } }
        p.findToneVolume = -1
    }

    /** 4.5.0: starts the tone; returns what happened, for the log ("playing at media volume 15 of 15"), or why it didn't. */
    fun start(seconds: Int = 60, context: Context? = null): String {
        stop()
        context?.let { restoreSaved(it) }
        tone = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, ToneGenerator.MAX_VOLUME) }.getOrNull() ?: return "the tone couldn't start (no tone generator)"
        context?.applicationContext?.getSystemService(AudioManager::class.java)?.let { m ->
            runCatching {
                volumeBefore = m.getStreamVolume(AudioManager.STREAM_MUSIC)
                // Saved first, so a tone cut short by the app closing still gets the volume back later.
                prefs = Prefs(context).also { it.findToneVolume = volumeBefore }
                m.setStreamVolume(AudioManager.STREAM_MUSIC, m.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 0)
                am = m
            }
        }
        until = SystemClock.elapsedRealtime() + seconds * 1000L
        main.post(beat)
        return am?.let { "playing at media volume ${it.getStreamVolume(AudioManager.STREAM_MUSIC)} of ${it.getStreamMaxVolume(AudioManager.STREAM_MUSIC)}" } ?: "playing"
    }

    fun stop() {
        main.removeCallbacks(beat)
        runCatching { tone?.stopTone(); tone?.release() }
        tone = null
        val m = am
        if (m != null && volumeBefore >= 0) runCatching { m.setStreamVolume(AudioManager.STREAM_MUSIC, volumeBefore, 0) }
        prefs?.findToneVolume = -1
        prefs = null
        am = null
        volumeBefore = -1
    }
}
