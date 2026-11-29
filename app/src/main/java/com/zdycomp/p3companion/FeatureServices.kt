package com.zdycomp.p3companion

import android.Manifest
import android.app.AlarmManager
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
 * 4.2: the Android side of the new features (docs/FEATURE-RESEARCH.md §b): stores, location and compass,
 * faces, the find tone, reminders (AlarmManager), the notification reader (NotificationListenerService,
 * read only), the meeting recorder and the sound-alert listener (microphone foreground services).
 * Everything stays on the phone; only a request the owner makes goes to Gemini.
 */

object FeatureStores {
    @Volatile private var memory: MemoryStore? = null
    @Volatile private var reminders: ReminderStore? = null

    fun memory(ctx: Context): MemoryStore = memory ?: synchronized(this) {
        memory ?: MemoryStore(File(ctx.applicationContext.filesDir, "memory/memory.jsonl")).also { memory = it }
    }

    fun reminders(ctx: Context): ReminderStore = reminders ?: synchronized(this) {
        reminders ?: ReminderStore(File(ctx.applicationContext.filesDir, "reminders/reminders.jsonl")).also { reminders = it }
    }

    val io = Executors.newSingleThreadExecutor { r -> Thread(r, "p3-features").apply { isDaemon = true } }
}

object FeatureNotify {
    const val CHANNEL = "p3_features"
    const val ALERTS = "p3_alerts"

    fun channels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Features", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Meeting recording, sound alerts listening and other features at work"
        })
        nm.createNotificationChannel(NotificationChannel(ALERTS, "Reminders and alerts", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Spoken reminders, check-ins and sound alerts (also spoken through the glasses)"
            enableVibration(true)
        })
    }

    /** Opens the app; 4.2.2: with this install's own token, so internal-only actions (SOS, stop the meeting) run. */
    fun openApp(ctx: Context, action: String? = null, req: Int = 0): PendingIntent = PendingIntent.getActivity(
        ctx, req, internal(ctx, action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** An intent for MainActivity carrying the app's own token ([IntentGuard]). */
    fun internal(ctx: Context, action: String?): Intent = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .also { i -> action?.let { i.action = it } }.putExtra(IntentGuard.EXTRA_TOKEN, Prefs(ctx).internalToken)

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

    /** The phone's compass heading in degrees (0 = north), or null without a sensor or a reading in 1.5 s. */
    fun heading(ctx: Context, done: (Double?) -> Unit) {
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
                    (Math.toDegrees(Math.atan2(sx, cx)) + 360) % 360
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

    fun spokenPeople(bmp: Bitmap): String = FacePolicy.spokenPeople(find(bmp).map { (it.first / bmp.width).toDouble() })

    /** A copy of [jpeg] with faces pixelated; the same bytes when none is found. */
    fun blur(jpeg: ByteArray): ByteArray = runCatching {
        val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return jpeg
        val faces = find(bmp)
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

    fun start(seconds: Int = 60, context: Context? = null) {
        stop()
        context?.let { restoreSaved(it) }
        tone = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, ToneGenerator.MAX_VOLUME) }.getOrNull() ?: return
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

// ---------------- reminders ----------------

object ReminderScheduler {
    const val ACTION_FIRE = "com.zdycomp.p3companion.action.REMINDER"
    const val ACTION_OK = "com.zdycomp.p3companion.action.CHECKIN_OK"
    const val EXTRA_ID = "id"

    private fun pi(ctx: Context, id: Int): PendingIntent = PendingIntent.getBroadcast(
        ctx, id, Intent(ctx, ReminderReceiver::class.java).setAction(ACTION_FIRE).putExtra(EXTRA_ID, id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun exactAllowed(ctx: Context): Boolean = ctx.getSystemService(AlarmManager::class.java)?.let { Build.VERSION.SDK_INT < 31 || it.canScheduleExactAlarms() } ?: false

    /** Exact when the phone allows it (Settings › Alarms and reminders), otherwise as close as Android lets it. */
    fun schedule(ctx: Context, r: Reminder) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val p = pi(ctx, r.id)
        runCatching {
            if (exactAllowed(ctx)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.at, p)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.at, p)
        }.onFailure { runCatching { am.set(AlarmManager.RTC_WAKEUP, r.at, p) } }
    }

    fun cancel(ctx: Context, id: Int) { runCatching { ctx.getSystemService(AlarmManager::class.java)?.cancel(pi(ctx, id)) } }

    fun rescheduleAll(ctx: Context) {
        val now = System.currentTimeMillis()
        FeatureStores.reminders(ctx).all().filter { !it.done && it.at > now - 60_000 }.forEach { schedule(ctx, it) }
    }

    fun okAction(ctx: Context, id: Int): Notification.Action = Notification.Action.Builder(
        Icon.createWithResource(ctx, android.R.drawable.ic_menu_send), "I'm OK",
        PendingIntent.getBroadcast(ctx, 50_000 + id, Intent(ctx, ReminderReceiver::class.java).setAction(ACTION_OK).putExtra(EXTRA_ID, id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
    ).build()
}

/** Speaks a reminder through the glasses (media audio) with a notification as backup; check-ins follow up. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_LOCKED_BOOT_COMPLETED -> { ReminderScheduler.rescheduleAll(app); return }
            // 4.2.2: alarms and reminders allowed (Android 12+): every reminder and check-in is set again, exact this time.
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> {
                ReminderScheduler.rescheduleAll(app)
                Prefs(app).exactAlarmsSeen = ReminderScheduler.exactAllowed(app)
                return
            }
            ReminderScheduler.ACTION_OK -> {
                val open = FeatureStores.reminders(app).answerCheckIns()
                open.forEach { ReminderScheduler.cancel(app, it.id); FeatureNotify.cancel(app, NOTIFY_BASE + it.id) }
                return
            }
        }
        if (intent.action != ReminderScheduler.ACTION_FIRE) return
        val id = intent.getIntExtra(ReminderScheduler.EXTRA_ID, -1)
        val store = FeatureStores.reminders(app)
        val r = store.get(id) ?: return
        if (r.done) return
        store.markDone(id)
        val line = Reminders.fireLine(r)
        when (r.kind) {
            ReminderKind.REMINDER -> FeatureNotify.show(app, NOTIFY_BASE + id, "Reminder", r.text.ifBlank { "Reminder" }, alert = true)
            ReminderKind.CHECKIN -> {
                FeatureNotify.show(app, NOTIFY_BASE + id, "Are you OK?", "Tap I'm OK within two minutes, or your SOS text is offered.", alert = true,
                    null, ReminderScheduler.okAction(app, id))
                val follow = store.add(r.at + Reminders.CHECKIN_GRACE_MS, "check-in follow-up", ReminderKind.CHECKIN_FOLLOWUP)
                ReminderScheduler.schedule(app, follow)
            }
            ReminderKind.CHECKIN_FOLLOWUP -> FeatureNotify.show(app, NOTIFY_BASE + id, "Check-in missed", "Tap to open your SOS text (you press Send).", alert = true,
                FeatureNotify.openApp(app, MainActivity.ACTION_SOS, 7))
        }
        // Spoken through the glasses when they're the phone's audio device; the notification stays either way.
        val pending = goAsync()
        Handler(Looper.getMainLooper()).post {
            runCatching {
                val prefs = Prefs(app)
                Assistant.get(app, prefs).say(line)
                vibrate(app)
            }
            Handler(Looper.getMainLooper()).postDelayed({ runCatching { pending.finish() } }, 8_000)
        }
    }

    companion object {
        const val NOTIFY_BASE = 7_000

        fun vibrate(ctx: Context) {
            runCatching {
                @Suppress("DEPRECATION")
                val v = ctx.getSystemService(Vibrator::class.java)
                v?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 400, 200, 400, 200, 600), -1))
            }
        }
    }
}

// ---------------- notification reader (read only) ----------------

object NotifQueue {
    private val lock = Any()
    private val queued = ArrayList<NotifIn>()
    private val recentKeys = LinkedHashMap<String, Long>()
    @Volatile var others = 0; private set
    @Volatile var connected = false

    fun add(n: NotifIn) = synchronized(lock) { queued += n; while (queued.size > 30) queued.removeAt(0) }
    fun count() = synchronized(lock) { others++ }
    fun peek(): List<NotifIn> = synchronized(lock) { queued.toList() }
    fun take(max: Int = 5): List<NotifIn> = synchronized(lock) { val out = queued.take(max); repeat(out.size) { queued.removeAt(0) }; out }
    fun clearCounts() { others = 0 }
    val size: Int get() = synchronized(lock) { queued.size }

    /** True the first time this notification (same app, sender and text) is seen in 10 minutes. */
    fun fresh(key: String, now: Long): Boolean = synchronized(lock) {
        recentKeys.entries.removeIf { now - it.value > 10 * 60_000 }
        if (recentKeys.containsKey(key)) false else { recentKeys[key] = now; while (recentKeys.size > 200) recentKeys.remove(recentKeys.keys.first()); true }
    }
}

/**
 * Reads notifications only from the apps the owner chose in Features › Notifications, and speaks them through
 * the glasses while they're connected. It never replies, opens or dismisses anything. Android asks the owner to
 * allow it (Settings › Notification access); without that it never runs.
 */
class NotificationReader : NotificationListenerService() {
    private val main = Handler(Looper.getMainLooper())

    override fun onListenerConnected() { NotifQueue.connected = true }
    override fun onListenerDisconnected() { NotifQueue.connected = false }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val prefs = Prefs(this)
        val n = sbn.notification ?: return
        val ex = n.extras
        val pkg = sbn.packageName ?: return
        val label = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
        val title = ex?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (ex?.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex?.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
        val item = NotifIn(pkg, label, title, text, sbn.postTime, sbn.isOngoing, (n.flags and Notification.FLAG_GROUP_SUMMARY) != 0)
        if (pkg != packageName && !item.ongoing) {
            val seen = prefs.notifSeenApps
            if (pkg !in seen) prefs.notifSeenApps = linkedMapOf(pkg to label) + seen
        }
        // 4.2.2: switched off, nothing else happens (no glasses link, no voice): the app list above is all that's kept.
        if (!prefs.notifReader) return
        if (!NotifQueue.fresh(NotifPolicy.key(item), System.currentTimeMillis())) return
        main.post {
            val glasses = XkGlasses.get(this, prefs)
            val assistant = Assistant.get(this, prefs)
            val now = Calendar.getInstance()
            val quiet = NotifPolicy.inQuiet(now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE), prefs.notifQuietStart, prefs.notifQuietEnd)
            val inCall = getSystemService(AudioManager::class.java)?.mode == AudioManager.MODE_IN_CALL
            val connected = glasses.state == XkGlasses.State.READY || glasses.state == XkGlasses.State.BUSY
            val busy = inCall || assistant.phase != Assistant.Phase.IDLE || !connected
            when (NotifPolicy.decide(item, packageName, prefs.notifReader, prefs.notifVipApps, NotifPolicy.people(prefs.notifVipPeople), prefs.notifPaused, quiet, busy)) {
                NotifPolicy.Decision.SPEAK -> assistant.say(NotifPolicy.spoken(item))
                NotifPolicy.Decision.QUEUE -> NotifQueue.add(item)
                NotifPolicy.Decision.COUNT -> NotifQueue.count()
                NotifPolicy.Decision.IGNORE -> {}
            }
        }
    }

    companion object {
        fun enabled(ctx: Context): Boolean = runCatching {
            android.provider.Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners")
                ?.split(':')?.any { it.startsWith(ctx.packageName + "/") } == true
        }.getOrDefault(false)
    }
}

// ---------------- meeting recorder ----------------

/**
 * Records a meeting with the phone's mic (lying on the table) in 5-minute AAC chunks in app storage, with a
 * notification while it runs. Stopping transcribes each chunk with Gemini, then writes a summary. Asked only
 * after the owner confirms everyone agreed; a spoken notice says recording started and stopped.
 */
object MeetingRecorder {
    const val CHUNK_MS = 5 * 60_000
    private val main = Handler(Looper.getMainLooper())
    private var rec: MediaRecorder? = null
    private var dir: File? = null
    private var chunk = 0
    var startedAt = 0L; private set
    val recording: Boolean get() = rec != null
    @Volatile var status: String? = null; private set
    @Volatile var processing = false; private set

    fun root(ctx: Context) = File(ctx.applicationContext.filesDir, "meetings")

    /** The newest meeting folders, newest first. */
    fun meetings(ctx: Context): List<File> = root(ctx).listFiles()?.filter { it.isDirectory }?.sortedByDescending { it.name }.orEmpty()

    fun start(ctx: Context): String? {
        if (rec != null) return null
        val app = ctx.applicationContext
        val d = File(root(app), "meet-" + java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date()))
        d.mkdirs()
        dir = d; chunk = 0
        return runCatching { next(app); startedAt = System.currentTimeMillis(); MeetingService.start(app); null }
            .getOrElse { e -> stopRecorder(); "Couldn't start recording: ${e.message ?: "the microphone is busy"}." }
    }

    private fun next(app: Context) {
        val d = dir ?: return
        chunk++
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(app) else @Suppress("DEPRECATION") MediaRecorder()
        r.setAudioSource(MediaRecorder.AudioSource.MIC)
        r.setOutputFormat(MediaRecorder.OutputFormat.AAC_ADTS)
        r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        r.setAudioChannels(1)
        r.setAudioSamplingRate(16_000)
        r.setAudioEncodingBitRate(32_000)
        r.setMaxDuration(CHUNK_MS)
        r.setOutputFile(File(d, "chunk-%03d.aac".format(chunk)).path)
        r.setOnInfoListener { mr, what, _ ->
            if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED && mr === rec) main.post {
                runCatching { mr.stop() }; runCatching { mr.release() }
                rec = null
                runCatching { next(app) }.onFailure { status = "Recording stopped: ${it.message}" }
            }
        }
        r.prepare(); r.start()
        rec = r
    }

    private fun stopRecorder() {
        rec?.let { runCatching { it.stop() }; runCatching { it.release() } }
        rec = null
    }

    /** 4.2.2: Android refused the recording notification (the foreground service): the recording stops, what was kept stays. */
    fun foregroundRefused(e: Throwable) {
        main.post {
            if (rec == null) return@post
            stopRecorder()
            status = "Recording stopped: Android didn't allow it to keep running (${e.javaClass.simpleName}). Keep the app open while recording."
        }
    }

    /** Stops; [done] gets the meeting folder (null when nothing was recorded). Transcribing is [process]. */
    fun stop(ctx: Context): File? {
        if (rec == null) return null
        stopRecorder()
        MeetingService.stop(ctx.applicationContext)
        return dir
    }

    /** Transcribes every chunk, then summarises. [done] on the main thread with the summary or an error. */
    fun process(ctx: Context, d: File, prefs: Prefs, done: (String?, String?) -> Unit) {
        val key = prefs.aiKey(AiProvider.GEMINI)
        if (key == null) { done(null, "Saved the recording. Add a Gemini key to get a transcript and summary."); return }
        processing = true
        FeatureStores.io.execute {
            val model = prefs.geminiTextAuto ?: AiWire.TRANSCRIBE_MODEL
            val out = StringBuilder()
            var err: String? = null
            d.listFiles { f -> f.name.endsWith(".aac") && f.length() > 2_000 }?.sortedBy { it.name }?.forEachIndexed { i, f ->
                status = "Transcribing part ${i + 1}…"
                runCatching { AiClient.askAudio(key, model, FeatureWire.MEETING_TRANSCRIBE, f.readBytes(), "audio/aac") }
                    .onSuccess { out.append("[Part ${i + 1}]\n").append(it.trim()).append("\n\n") }
                    .onFailure { err = it.message }
            }
            val transcript = out.toString().trim()
            File(d, "transcript.txt").writeText(transcript)
            var summary: String? = null
            if (transcript.isNotEmpty()) {
                status = "Summarising…"
                summary = runCatching { AiClient.ask(AiProvider.GEMINI, key, prefs.aiModel(AiProvider.GEMINI), FeatureWire.MEETING_SUMMARY, listOf(AiTurn(true, transcript.take(200_000)))) }
                    .onFailure { err = it.message }.getOrNull()
                summary?.let { File(d, "summary.txt").writeText(it) }
            }
            processing = false; status = null
            main.post { done(summary, if (summary == null) (err ?: "Nothing could be transcribed.") else null) }
        }
    }

    /** 4.2.2: the recording's parts, in order. */
    fun parts(d: File): List<File> = d.listFiles { f -> f.name.endsWith(".aac") && f.length() > 0 }?.sortedBy { it.name }.orEmpty()

    /** 4.2.2: about how long the recording is (32 kbit/s AAC). */
    fun minutes(d: File): Int = (parts(d).sumOf { it.length() } * 8 / 32_000 / 60).toInt()

    /** 4.2.2: a share sheet with the recording (its audio parts) and the transcript and summary when there are any. */
    fun share(ctx: Context, d: File): Boolean {
        val uris = ArrayList(parts(d).map { ClipProvider.meetingUri(ctx, d.name, it.name) })
        if (uris.isEmpty()) return false
        val text = listOfNotNull(summary(d), transcript(d)?.takeIf { it.isNotBlank() }).joinToString("\n\n")
        val send = Intent(Intent.ACTION_SEND_MULTIPLE).setType("audio/aac").putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            .putExtra(Intent.EXTRA_SUBJECT, "Meeting ${d.name.removePrefix("meet-")}").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (text.isNotEmpty()) send.putExtra(Intent.EXTRA_TEXT, text)
        return runCatching { ctx.startActivity(Intent.createChooser(send, "Share the meeting").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }.isSuccess
    }

    /** 4.2.2: deletes a recorded meeting (not the one recording now). */
    fun delete(d: File): Boolean {
        if (rec != null && d == dir) return false
        if (d.parentFile?.name != "meetings") return false
        return d.deleteRecursively()
    }

    fun summary(d: File): String? = File(d, "summary.txt").takeIf { it.isFile }?.readText()
    fun transcript(d: File): String? = File(d, "transcript.txt").takeIf { it.isFile }?.readText()
}

class MeetingService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        FeatureNotify.channels(this)
        val stop = PendingIntent.getActivity(this, 3, FeatureNotify.internal(this, MainActivity.ACTION_MEETING_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(this, FeatureNotify.CHANNEL)
            .setSmallIcon(android.R.drawable.presence_audio_online)
            .setContentTitle("Recording a meeting")
            .setContentText("Everyone here should know. Tap Stop to save and summarise.")
            .setOngoing(true).setUsesChronometer(true).setWhen(MeetingRecorder.startedAt.takeIf { it > 0 } ?: System.currentTimeMillis())
            .setContentIntent(FeatureNotify.openApp(this))
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_media_pause), "Stop", stop).build())
            .build()
        // 4.2.2: a refused start (Android 14+ while in the background, or no microphone permission) stops the
        // recorder and this service at once, instead of leaving a service that never went foreground (a crash).
        val started = runCatching {
            if (Build.VERSION.SDK_INT >= 30) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) else startForeground(ID, n)
        }
        started.exceptionOrNull()?.let { MeetingRecorder.foregroundRefused(it); stopSelf(); return START_NOT_STICKY }
        if (!MeetingRecorder.recording) stopSelf()
        return START_NOT_STICKY
    }

    companion object {
        const val ID = 4_201
        fun start(ctx: Context) { runCatching { ctx.startForegroundService(Intent(ctx, MeetingService::class.java)) } }
        fun stop(ctx: Context) { runCatching { ctx.stopService(Intent(ctx, MeetingService::class.java)) } }
    }
}

// ---------------- sound alerts ----------------

/**
 * Listens with the phone's mic for alarm patterns, sirens and repeated beeps (SoundAlertDetector), pausing
 * while the assistant uses the mic. An alert vibrates the phone hard, shows a notification and is spoken
 * through the glasses. Not a certified safety device.
 */
object SoundWatch {
    @Volatile var running = false; private set
    @Volatile var lastAlert: String? = null; private set
    @Volatile var levelDb = -120.0; private set
    private var thread: Thread? = null
    /** 4.2.2: each start has its own number; a capture thread from an earlier start ends instead of running beside the new one. */
    @Volatile private var generation = 0
    private val main = Handler(Looper.getMainLooper())

    @Suppress("MissingPermission")
    fun start(ctx: Context, micBusy: () -> Boolean): String? {
        if (running) return null
        val app = ctx.applicationContext
        if (app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return "Allow the microphone first."
        running = true
        val mine = ++generation
        SoundWatchService.start(app)
        thread = Thread({
            val det = SoundAlertDetector()
            val buf = ShortArray(1_600)
            var rec: AudioRecord? = null
            while (running && generation == mine) {
                if (micBusy()) { rec?.let { runCatching { it.stop(); it.release() } }; rec = null; Thread.sleep(500); continue }
                if (rec == null) {
                    rec = runCatching {
                        AudioRecord(MediaRecorder.AudioSource.MIC, 16_000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                            maxOf(AudioRecord.getMinBufferSize(16_000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), 6_400)).also { it.startRecording() }
                    }.getOrNull()
                    if (rec == null) { Thread.sleep(1_000); continue }
                }
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) { Thread.sleep(50); continue }
                val alert = det.feed(buf, n)
                levelDb = det.levelDb
                if (alert != null) main.post { alert(app, alert) }
            }
            rec?.let { runCatching { it.stop(); it.release() } }
        }, "p3-sound-alerts").apply { isDaemon = true; start() }
        return null
    }

    fun stop(ctx: Context) {
        running = false
        generation++
        thread = null
        SoundWatchService.stop(ctx.applicationContext)
    }

    private fun alert(app: Context, a: SoundAlert) {
        lastAlert = a.label + " at " + java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date())
        ReminderReceiver.vibrate(app)
        FeatureNotify.show(app, 7_900, a.label, a.spoken + " (Not a certified safety device.)", alert = true)
        val prefs = Prefs(app)
        Assistant.get(app, prefs).say(a.spoken)
    }
}

class SoundWatchService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        FeatureNotify.channels(this)
        val n = Notification.Builder(this, FeatureNotify.CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Listening for alarms")
            .setContentText("Smoke and CO patterns, sirens, repeated beeps. Not a certified safety device.")
            .setOngoing(true).setContentIntent(FeatureNotify.openApp(this))
            .build()
        // 4.2.2: a refused start stops the listening and this service, so no service is left that never went foreground.
        val started = runCatching {
            if (Build.VERSION.SDK_INT >= 30) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) else startForeground(ID, n)
        }
        if (started.isFailure) { SoundWatch.stop(this); stopSelf(); return START_NOT_STICKY }
        if (!SoundWatch.running) stopSelf()
        return START_NOT_STICKY
    }

    companion object {
        const val ID = 4_202
        fun start(ctx: Context) { runCatching { ctx.startForegroundService(Intent(ctx, SoundWatchService::class.java)) } }
        fun stop(ctx: Context) { runCatching { ctx.stopService(Intent(ctx, SoundWatchService::class.java)) } }
    }
}
