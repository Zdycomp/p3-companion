package com.zdycomp.p3companion

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Live control of the glasses over Bluetooth Classic (RFCOMM SPP, channel 8): pair, connect and sign
 * in, battery, photos, recording on the glasses, live view, and reconnecting after a drop. One
 * instance for the whole app; a foreground service keeps it alive in the background.
 *
 * Callers must hold BLUETOOTH_CONNECT (Android 12+) before calling connect.
 * See docs/PROTOCOL-NOTES.md and docs/rf/ for the reasoning behind every timing and rule here.
 */
@SuppressLint("MissingPermission")
class XkGlasses private constructor(context: Context, private val prefs: Prefs) {

    enum class State { IDLE, CONNECTING, READY, BUSY }
    enum class Preview { OFF, OPENING, ON, BUSY, UNSUPPORTED }

    fun interface Listener { fun onGlassesChanged() }

    data class Paired(val address: String, val name: String)

    /** A failure with a message for people; [retry] says whether trying again later can help. */
    class LinkException(message: String, val retry: Boolean = true) : IOException(message)

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val adapter: BluetoothAdapter? = app.getSystemService(BluetoothManager::class.java)?.adapter
    private val listeners = CopyOnWriteArraySet<Listener>()
    private val io = Executors.newSingleThreadExecutor()
    private val watchdog = Executors.newSingleThreadScheduledExecutor()
    private val power = app.getSystemService(PowerManager::class.java)
    private val retryLock = power?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "p3c:reconnect")?.apply { setReferenceCounted(false) }
    private val xferLock = power?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "p3c:transfer")?.apply { setReferenceCounted(false) }

    @Volatile var state = State.IDLE; private set
    @Volatile var busyText: String? = null; private set
    @Volatile var lastError: String? = null; private set
    @Volatile var lastMessage: String? = null; private set
    @Volatile var battery: Int? = null; private set
    @Volatile var charging: Boolean? = null; private set
    @Volatile var deviceName: String? = null; private set
    @Volatile var firmware: String? = null; private set
    @Volatile var model: String? = null; private set
    @Volatile var photoCount: Int? = null; private set
    /** 4.2.1: the glasses' storage from 5712, read once at sign-in (read only). */
    @Volatile var storage: GlassesStorage.Info? = null; private set
    @Volatile var videoCount: Int? = null; private set
    @Volatile var audioCount: Int? = null; private set
    @Volatile var recording = false; private set
    @Volatile var lastPhoto: Uri? = null; private set

    // Live view
    @Volatile var preview = Preview.OFF; private set
    /** Receives every H.264 access unit on the reader thread. Must never block. */
    @Volatile var videoSink: ((VideoAu) -> Unit)? = null
    /** Told (on the main thread) when the glasses or the link close the live view. */
    @Volatile var previewStateSink: ((Boolean) -> Unit)? = null
    @Volatile var videoFrames = 0L; private set

    // Live view probe (3.1): what the glasses said about preview, and every media frame seen.
    /** The preview_* fields of the 1001 device info, as the glasses sent them. */
    @Volatile var previewInfo: Map<String, String> = emptyMap(); private set
    /** 3.8: the 7110 reply's first 16 bytes from sign-in (it only answers there), for the full-size probe. */
    @Volatile var flags7110: String? = null; private set
    /** Last video-preview state the glasses reported on node 57A0 (0 off, 1 on), if any. */
    @Volatile var previewState57A0: Int? = null; private set
    @Volatile var mediaFramesSeen = 0L; private set
    @Volatile var mediaFrag5 = 0L; private set
    /** True while [runLiveProbe] is trying the live view commands. */
    @Volatile var probing = false; private set
    /** The probe path the open live view used ("5710/3"…), or null for the standard 5720 open. */
    @Volatile private var openedWith: String? = null
    // Receive sniffer (3.3): every byte read, and what the parser skipped or couldn't route.
    /** Every byte read from the socket since the app started. */
    @Volatile var rxBytes = 0L; private set
    @Volatile var skippedRuns = 0L; private set
    @Volatile var skippedBytes = 0L; private set
    /** Frames with a head other than 30/4A/2B/1E (only accepted while the sniffer runs). */
    @Volatile var otherFrames = 0L; private set
    /** Whole JPEG pictures that arrived as live view frames (a small preview, 160×120 on some firmware). */
    @Volatile var jpegFrames = 0L; private set
    /** Gets each JPEG live view frame (reader thread; must not block). */
    @Volatile var jpegSink: ((ByteArray) -> Unit)? = null
    @Volatile private var sniffing = false
    // Live video on head 0x1E (3.4): reassembly is per link ([Link.live]), acks picked at run time.
    /** Head-0x1E fragments and their payload bytes since the app started. */
    @Volatile var liveFragments = 0L; private set
    @Volatile var liveBytes = 0L; private set
    /** Whole H.264 pictures rebuilt from 0x1E fragments. */
    @Volatile var livePictures = 0L; private set
    @Volatile var liveDropped = 0L; private set
    /** Pictures a second and kilobits a second over the last 5 s of live video (0 when none). */
    @Volatile var liveFps = 0.0; private set
    @Volatile var liveKbps = 0.0; private set
    private val ackPicker = LiveAckPicker(LiveAck.parse(prefs.liveAck))
    /** Which ack the app sends for live fragments, and whether it is still being tried out. */
    val liveAckLabel: String get() = ackPicker.current.label + if (ackPicker.locked) "" else " (testing)"
    @Volatile private var lastLiveAt = 0L
    private var liveStatAt = 0L
    private var liveStatPics = 0L
    private var liveStatBytes = 0L
    private var liveNotes = 0
    @Volatile private var livePicturesAtOpen = 0L
    /** The Live view screen wants video: a 5710 = 00 from the glasses is answered by opening once more. */
    @Volatile private var keepPreview = false
    /** 3.5: closes wait 1.5 s (an open meanwhile keeps the stream), opens wait 1.5 s after a real close. */
    private val liveDebounce = LiveDebounce(LIVE_DEBOUNCE_MS)
    @Volatile private var closeToken = 0
    /** 3.5: "dropped an unfinished picture" is logged 3 times, then once per 10 s with a count. */
    private val dropLog = RateLimit(3, 10_000)
    /** 3.5: told (reader thread) when a live picture was dropped, so the decoder waits for a key picture. */
    @Volatile var liveGapSink: (() -> Unit)? = null
    /** 3.5: the last picture carrying an SPS and the last one the decoder can start on, for a screen that reattaches. */
    @Volatile private var lastSpsAu: VideoAu? = null
    @Volatile private var lastEntryAu: VideoAu? = null
    @Volatile private var replayToSink = false
    @Volatile private var reopenedAt = 0L
    private var sniffLines = 0
    private var sniffLastAt = 0L
    /** What the last Wi-Fi check during the live view test found (names only). */
    @Volatile var wifiFound: List<String> = emptyList(); private set
    /** When the link last became ready after a connect (elapsedRealtime), for the audio gate. */
    @Volatile var readySince = 0L; private set
    /** Snapshot view takes photos without the shutter sound, notification or "last photo" update. */
    @Volatile private var quietCapture = false
    /** 3.5: the glasses' own shutter fired while live view was wanted; it is reopened after that photo. */
    @Volatile private var shutterWhileLive = false

    // Diagnostics
    @Volatile var lastConnectReport: List<String> = emptyList(); private set
    @Volatile var lastBind: String? = null; private set
    @Volatile var bindVerified = false; private set
    /** True once the glasses accepted the owner's key in this session. */
    @Volatile var signedIn = false; private set
    /** Plain-English lines saying what answered when connected without a key. */
    @Volatile var keylessReport: List<String> = emptyList(); private set
    val linkLosses = Collections.synchronizedList(mutableListOf<String>())
    @Volatile var parserDropped = 0L; private set
    @Volatile var parserBadCrc = 0L; private set
    @Volatile var maxMediaFrame = 0; private set

    private val log = ArrayDeque<String>()
    private val logTime = SimpleDateFormat("HH:mm:ss", Locale.US)

    // ---------------- link (one per connection) ----------------

    private inner class Link(val socket: BluetoothSocket, val session: Int) {
        val parser = Xk.Parser().apply { onSkip = ::onSkipped; lenient = sniffing }
        val demux = Xk.MediaDemux(::onMediaElement, ::onMediaBroken)
        /** Live view pictures from head-0x1E fragments (3.4). */
        val live = LiveStream()
        private val outQ = LinkedBlockingQueue<ByteArray>(512)
        @Volatile var lastRxAt = SystemClock.elapsedRealtime()
        /** 3.9 diagnostics: when anything was last written, the last request and when the link came up. */
        @Volatile var lastWriteAt = 0L
        @Volatile var lastRequestAt = 0L
        @Volatile var lastRequestNode: String? = null
        val openedAt = SystemClock.elapsedRealtime()
        @Volatile var rxSeen = false
        @Volatile var writeStartedAt = 0L
        @Volatile var closed = false
        @Volatile var closeReason = "the link closed"

        fun send(bytes: ByteArray) {
            if (closed) throw LinkException("Not connected.")
            if (!outQ.offer(bytes, 2, TimeUnit.SECONDS)) {
                close("send queue full")
                throw LinkException("The link to the glasses is stuck.")
            }
        }

        /** For ACKs from the reader thread: never blocks, never throws. */
        fun trySend(bytes: ByteArray) { if (!closed && !outQ.offer(bytes)) close("send queue full") }

        fun close(reason: String) {
            if (closed) return
            closed = true
            closeReason = reason
            runCatching { socket.close() }
            writer.interrupt()
        }

        private val writer = Thread({
            try {
                val os = socket.outputStream
                while (!closed) {
                    val b = outQ.take()
                    writeStartedAt = SystemClock.elapsedRealtime()
                    os.write(b)
                    writeStartedAt = 0
                    lastWriteAt = SystemClock.elapsedRealtime()
                }
            } catch (_: InterruptedException) {
            } catch (e: Exception) {
                close("write failed (${e.message})")
            }
        }, "glasses-writer").apply { isDaemon = true }

        private val reader = Thread({
            val buf = ByteArray(32 * 1024)
            try {
                val ins = socket.inputStream
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) { close("the glasses closed the link"); break }
                    if (n == 0) continue
                    rxBytes += n
                    lastRxAt = SystemClock.elapsedRealtime()
                    rxSeen = true
                    parser.feed(buf, n).forEach { f -> synchronized(this) { handle(this, f) } }
                }
            } catch (e: Exception) {
                close(if (closed) closeReason else "read failed (${e.message})")
            }
            onLinkLost(this)
        }, "glasses-reader").apply { isDaemon = true }

        fun start() { writer.start(); reader.start() }
    }

    @Volatile private var link: Link? = null
    @Volatile private var pendingSocket: BluetoothSocket? = null
    private val session = AtomicInteger(0)
    @Volatile private var userDisconnect = false
    /** The last connect failed in a way only the person can fix (key, pairing). */
    @Volatile private var gaveUp = false
    @Volatile private var infoRead = false

    // 3.9.1: reconnecting after the glasses drop Bluetooth (declared before the init blocks that use it).
    private val recovery = DropRecovery()
    private val settleCheck = Runnable { pumpSettle() }
    /** The connect that opened the current link was automatic (a retry), not one the person tapped. */
    @Volatile private var lastConnectAuto = false
    /** The settle phase last logged, so each phase is logged once. */
    private var settlePhase: DropRecovery.Phase? = null

    init {
        watchdog.scheduleWithFixedDelay({ runCatching { tick() } }, 500, 500, TimeUnit.MILLISECONDS)
    }

    // ---------------- 3.9: Bluetooth event log (diagnostics only) ----------------

    private val eventClock = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    init {
        runCatching { watchBluetoothEvents() }
    }

    /**
     * Logs the glasses' ACL connect/disconnect and their hands-free and A2DP connection and audio
     * changes, each with a millisecond clock and whether the SPP link is up, so a log shows whether a
     * profile change coincides with an SPP drop. Only events for the saved glasses' address are logged.
     * It reacts to nothing: the connect order, timings and retries are untouched.
     */
    private fun watchBluetoothEvents() {
        val rx = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val dev = deviceExtra(i) ?: return
                val ours = prefs.glassesAddress ?: return
                if (!dev.address.equals(ours, ignoreCase = true)) return
                val clock = synchronized(eventClock) { eventClock.format(Date()) }
                val up = link != null
                fun st(key: String) = i.getIntExtra(key, Int.MIN_VALUE)
                val line = when (i.action) {
                    BluetoothDevice.ACTION_ACL_CONNECTED -> BtDiag.event(clock, "ACL", "connected", null, up)
                    BluetoothDevice.ACTION_ACL_DISCONNECTED -> BtDiag.event(clock, "ACL", "disconnected", null, up)
                    BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED -> BtDiag.event(clock, "hands-free",
                        BtDiag.profileState(st(BluetoothProfile.EXTRA_STATE)),
                        st(BluetoothProfile.EXTRA_PREVIOUS_STATE).takeIf { it != Int.MIN_VALUE }?.let(BtDiag::profileState), up)
                    BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED -> BtDiag.event(clock, "hands-free",
                        BtDiag.headsetAudio(st(BluetoothProfile.EXTRA_STATE)),
                        st(BluetoothProfile.EXTRA_PREVIOUS_STATE).takeIf { it != Int.MIN_VALUE }?.let(BtDiag::headsetAudio), up)
                    BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> BtDiag.event(clock, "A2DP",
                        BtDiag.profileState(st(BluetoothProfile.EXTRA_STATE)),
                        st(BluetoothProfile.EXTRA_PREVIOUS_STATE).takeIf { it != Int.MIN_VALUE }?.let(BtDiag::profileState), up)
                    BluetoothA2dp.ACTION_PLAYING_STATE_CHANGED -> BtDiag.event(clock, "A2DP",
                        BtDiag.a2dpPlaying(st(BluetoothProfile.EXTRA_STATE)),
                        st(BluetoothProfile.EXTRA_PREVIOUS_STATE).takeIf { it != Int.MIN_VALUE }?.let(BtDiag::a2dpPlaying), up)
                    else -> return
                }
                addLog(line)
                onBluetoothEvent(i)
            }
        }
        AudioRoute.registerSystemReceiver(app, rx, IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothA2dp.ACTION_PLAYING_STATE_CHANGED)
        })
    }

    /** Releases a parser stuck on a partial frame, and drops a link whose writes hang. */
    private fun tick() {
        val l = link ?: return
        val now = SystemClock.elapsedRealtime()
        if (l.parser.pending > 0 && now - l.lastRxAt > 1_500) {
            val freed = l.parser.skipStalled()
            if (freed.isNotEmpty()) addLog("Freed ${freed.size} frame(s) behind a broken one")
            freed.forEach { f -> synchronized(l) { handle(l, f) } }
        }
        val w = l.writeStartedAt
        if (w != 0L && now - w > 5_000) {
            addLog("A write to the glasses hung for 5 s; dropping the link")
            l.close("write stuck")
        }
        parserDropped = l.parser.dropped
        parserBadCrc = l.parser.badCrc
        maxMediaFrame = l.parser.maxMediaPayload
        if (recovery.dropped && (state == State.READY || state == State.BUSY)) recovery.stableSummary(now, l.openedAt)?.let(::addLog)
        liveTick(now)
    }

    /** Every 500 ms: the ack strategy's verdict, and once per 5 s the live video rate in the log. */
    private fun liveTick(now: Long) {
        if (preview == Preview.OFF && !probing) { liveStatAt = 0L; liveFps = 0.0; liveKbps = 0.0; return }
        if (!probing) ackPicker.tick(now)?.let { d ->
            when (d.kind) {
                LiveAckPicker.Kind.MEASURED -> {}
                LiveAckPicker.Kind.SWITCHED -> addLog("Live view: %s gave %.1f fps (under 2); trying %s".format(Locale.US, d.tried.label, d.fps, d.now.label))
                LiveAckPicker.Kind.CHOSEN -> {
                    prefs.liveAck = d.now.name
                    prefs.liveAckReport = ackPicker.report()
                    addLog("Live view: using %s for live video from now on (%s)".format(Locale.US, d.now.label, ackPicker.report()))
                }
            }
        }
        if (liveStatAt == 0L) { liveStatAt = now; liveStatPics = livePictures; liveStatBytes = liveBytes; return }
        val dt = now - liveStatAt
        if (dt < 5_000) return
        val pics = livePictures - liveStatPics
        val bytes = liveBytes - liveStatBytes
        liveStatAt = now
        liveStatPics = livePictures
        liveStatBytes = liveBytes
        liveFps = pics * 1000.0 / dt
        liveKbps = bytes * 8.0 / dt
        if (pics > 0 || bytes > 0) {
            addLog("Live view: %.1f fps, %.0f kbps, %d dropped so far, acks: %s".format(Locale.US, liveFps, liveKbps, liveDropped, liveAckLabel))
        }
    }

    // ---------------- requests and replies ----------------

    private class Pending(val node: String, val rid: Int) { val q = LinkedBlockingQueue<Xk.Frame>() }

    private val pending = ConcurrentHashMap<String, Pending>()
    private val pushWaiters = ConcurrentHashMap<String, LinkedBlockingQueue<Xk.Frame>>()
    /** Request ids that timed out: id → node and when, so only a late echo for the same node is dropped. */
    private val staleIds = ConcurrentHashMap<Int, Pair<String, Long>>()
    /** How many node-matched replies were logged per node this session (the log keeps the first few). */
    private val byNodeLogged = ConcurrentHashMap<String, Int>()
    private val linkDown = Xk.Frame(0, 0, 0, 0, ByteArray(0))
    private val mediaDone = LinkedBlockingQueue<Boolean>()

    private var txOrder = 0x10
    private var requestId = 0x40
    private var lastRxKey = -1
    private var lastRxKeyAt = 0L

    private fun nextOrder(): Int = synchronized(this) { val o = txOrder; txOrder = (txOrder + 1) and 0xFF; o }
    private fun nextRequestId(): Int = synchronized(this) {
        requestId = (requestId + 1) and 0xFFFF
        if (requestId < 0x10) requestId = 0x10 // keep clear of the fixed ids used by the sign-in
        requestId
    }

    private fun send(f: Xk.Frame) = (link ?: throw LinkException("Not connected.")).send(f.encode())

    /**
     * Sends a request and waits for its reply. 3.3: any reply for the node completes it (see
     * [Xk.matchReply]): the glasses answer a successful execute with a device-numbered frame
     * (action 0x8004, their own counter in the id field), and only error and read replies echo our id.
     */
    private fun request(
        node: String, action: Int, data: ByteArray, timeoutMs: Long,
        logData: Boolean = true, rid: Int = nextRequestId(),
    ): Xk.Frame? {
        val l = link ?: throw LinkException("Not connected.")
        val p = Pending(node, rid)
        pending[node] = p
        try {
            l.send(Xk.control(nextOrder(), node, action, rid, data).encode())
            l.lastRequestAt = SystemClock.elapsedRealtime()
            l.lastRequestNode = node
            addLog("→ $node" + if (logData && data.isNotEmpty()) " " + hex(data.take(24).toByteArray()) else "")
            val f = p.q.poll(timeoutMs, TimeUnit.MILLISECONDS)
            if (f === linkDown) throw LinkException("Lost the connection to the glasses.")
            if (f == null) {
                if (staleIds.size > 64) staleIds.clear()
                staleIds[rid] = node to SystemClock.elapsedRealtime()
                addLog("✕ $node: no answer in $timeoutMs ms")
            }
            return f
        } finally {
            pending.remove(node, p)
        }
    }

    /** Registers interest in a push before the command that causes it is sent. */
    private fun expectPush(node: String): LinkedBlockingQueue<Xk.Frame> =
        LinkedBlockingQueue<Xk.Frame>().also { pushWaiters[node] = it }

    private fun awaitPush(node: String, q: LinkedBlockingQueue<Xk.Frame>, timeoutMs: Long): Xk.Frame? {
        val f = q.poll(timeoutMs, TimeUnit.MILLISECONDS)
        if (f === linkDown) throw LinkException("Lost the connection to the glasses.")
        return f
    }

    /** Wakes everything waiting on the link at once instead of letting it time out. */
    private fun wakeWaiters() {
        pending.values.forEach { it.q.offer(linkDown) }
        pushWaiters.values.forEach { it.offer(linkDown) }
        mediaDone.offer(false)
    }

    // ---------------- listeners ----------------

    fun addListener(l: Listener) { listeners += l }
    fun removeListener(l: Listener) { listeners -= l }
    private fun changed() = main.post { listeners.forEach { it.onGlassesChanged() } }

    fun bluetoothOn() = adapter?.isEnabled == true

    /** Paired Classic devices (low-energy-only entries can't carry the control link), likely glasses first. */
    fun pairedDevices(): List<Paired> {
        val list = runCatching { adapter?.bondedDevices?.toList() }.getOrNull() ?: emptyList()
        return list.filter { runCatching { it.type }.getOrDefault(BluetoothDevice.DEVICE_TYPE_UNKNOWN) != BluetoothDevice.DEVICE_TYPE_LE }
            .map { Paired(it.address, it.name ?: it.address) }
            .sortedWith(compareByDescending<Paired> { strongMatch(it.name, it.address) }.thenByDescending { looksLikeGlasses(it.name) })
    }

    fun isBonded(address: String): Boolean =
        runCatching { adapter?.getRemoteDevice(address)?.bondState == BluetoothDevice.BOND_BONDED }.getOrDefault(false)

    // ---------------- connect ----------------

    /**
     * Connects to the glasses at [address]. [manual] is true when the person asked for it: only then
     * does it pair (Android shows its pairing popup) if the phone isn't paired with them yet.
     * Without a saved key (or with [withoutKey]) it still opens the link, starts the session and
     * asks the read-only questions, and reports which ones the glasses answered. [testPhoto] also
     * tries the shutter without a key (diagnostics only).
     */
    fun connect(address: String, name: String?, manual: Boolean = true, withoutKey: Boolean = false, testPhoto: Boolean = false) {
        if (state != State.IDLE) return
        val key = if (withoutKey) null else prefs.userKey
        prefs.glassesAddress = address
        if (name != null) prefs.glassesName = name
        userDisconnect = false
        gaveUp = false
        prefs.userStopped = false
        lastError = null
        lastMessage = null
        busyText = null
        bindVerified = false
        signedIn = false
        keylessReport = emptyList()
        infoRead = false
        byNodeLogged.clear()
        state = State.CONNECTING
        val mine = session.incrementAndGet()
        main.removeCallbacks(retry)
        main.removeCallbacks(settleCheck)
        recovery.attemptStarted()
        lastConnectAuto = !manual
        settlePhase = null
        changed()
        GlassesService.start(app)
        io.execute {
            try {
                val device = remoteDevice(address)
                ensureBonded(device, manual, mine)
                openSocket(device, mine)
                startSession(mine)
                if (key != null) signInWith(key) else probeWithoutKey(testPhoto)
                if (mine != session.get()) { dropLink("cancelled"); return@execute }
                state = State.READY
                readySince = SystemClock.elapsedRealtime()
                recovery.ready(readySince)
                lastMessage = if (signedIn) "Connected." else "Connected without your key. " + keylessSummary()
                attempt = 0
                main.removeCallbacks(retry)
                runCatching { retryLock?.release() }
                changed()
                readInfo()
            } catch (e: Exception) {
                if (mine != session.get()) {
                    if (link?.session == mine) dropLink("cancelled") // never leave a cancelled link open
                    return@execute
                }
                dropLink("connect failed")
                state = State.IDLE
                lastError = e.message ?: "Couldn't connect."
                addLog("Connect failed: $lastError")
                changed()
                val retryable = (e as? LinkException)?.retry ?: true
                gaveUp = !retryable
                if (!userDisconnect && retryable) main.post { scheduleReconnect("connect failed") }
                else changed()
            }
        }
    }

    private fun remoteDevice(address: String): BluetoothDevice {
        val a = adapter ?: throw LinkException("This phone has no Bluetooth.", retry = false)
        if (!a.isEnabled) throw LinkException("Bluetooth is off. Turn it on, then connect.")
        return runCatching { a.getRemoteDevice(address.uppercase(Locale.US)) }.getOrNull()
            ?: throw LinkException("The saved glasses address isn't valid. Pick your glasses again.", retry = false)
    }

    /** Pairs first when needed, so the socket never pops up a surprise pairing request. */
    private fun ensureBonded(d: BluetoothDevice, manual: Boolean, mine: Int) {
        if (d.bondState == BluetoothDevice.BOND_BONDED) return
        if (!manual) {
            throw LinkException(
                "Your glasses aren't paired with this phone any more. Tap Pair new glasses on the Glasses tab.", retry = false
            )
        }
        if (d.type == BluetoothDevice.DEVICE_TYPE_LE) {
            throw LinkException(
                "That entry is the glasses' low-energy side, which can't carry the control link. Pick the other entry with the same name.",
                retry = false,
            )
        }
        val result = LinkedBlockingQueue<Pair<Int, Int>>()
        val rx = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val dev = deviceExtra(i) ?: return
                if (!dev.address.equals(d.address, ignoreCase = true)) return
                when (i.action) {
                    BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                        val s = i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1)
                        val why = i.getIntExtra("android.bluetooth.device.extra.REASON", 0)
                        addLog("Bond state $s" + if (why != 0) " (reason $why)" else "")
                        if (s == BluetoothDevice.BOND_BONDED || s == BluetoothDevice.BOND_NONE) result.offer(s to why)
                    }
                    BluetoothDevice.ACTION_PAIRING_REQUEST ->
                        addLog("Pairing popup, variant " + i.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, -1))
                }
            }
        }
        AudioRoute.registerSystemReceiver(app, rx, IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_PAIRING_REQUEST)
        })
        try {
            cancelDiscovery()
            if (d.bondState != BluetoothDevice.BOND_BONDING && !d.createBond()) {
                throw LinkException("Couldn't start pairing. Turn the glasses off and on, then try again.")
            }
            busyText = null
            lastMessage = "Pairing… tap Pair on the phone's popup if one appears."
            changed()
            val end = SystemClock.elapsedRealtime() + 45_000
            var outcome: Pair<Int, Int>? = null
            while (outcome == null) {
                if (mine != session.get()) throw LinkException("Cancelled.", retry = false)
                if (SystemClock.elapsedRealtime() > end) {
                    throw LinkException("Pairing timed out. Look for a Bluetooth pairing notification and try again.", retry = false)
                }
                outcome = result.poll(500, TimeUnit.MILLISECONDS)
            }
            if (outcome.first != BluetoothDevice.BOND_BONDED) {
                throw LinkException(
                    when (outcome.second) {
                        3, 8 -> "Pairing was cancelled."
                        4, 6 -> "The glasses didn't answer the pairing. Make sure they're on and not connected to another phone."
                        1, 2 -> "The glasses refused the pairing. Turn them off and on, then try again."
                        else -> "Pairing failed (code ${outcome.second}). Turn the glasses off and on, then try again."
                    },
                    retry = false,
                )
            }
            lastMessage = null
            Thread.sleep(1_500) // let Android finish its own headset and audio connection first
        } finally {
            runCatching { app.unregisterReceiver(rx) }
        }
    }

    private fun cancelDiscovery() {
        val canScan = Build.VERSION.SDK_INT < 31 ||
            app.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
        if (canScan) runCatching { if (adapter?.isDiscovering == true) adapter.cancelDiscovery() }
    }

    private class Attempt(val id: String, val timeoutMs: Long, val make: (BluetoothDevice) -> BluetoothSocket)

    private fun reflect(d: BluetoothDevice, method: String, ch: Int): BluetoothSocket = try {
        d.javaClass.getMethod(method, Int::class.javaPrimitiveType).invoke(d, ch) as BluetoothSocket
    } catch (e: java.lang.reflect.InvocationTargetException) {
        throw (e.cause ?: e)
    }

    private val attempts = listOf(
        Attempt("sdp-secure", 12_000) { it.createRfcommSocketToServiceRecord(SPP) },
        Attempt("ch8-secure", 8_000) { reflect(it, "createRfcommSocket", 8) },
        Attempt("ch8-insecure", 8_000) { reflect(it, "createInsecureRfcommSocket", 8) },
        Attempt("sdp-insecure", 12_000) { it.createInsecureRfcommSocketToServiceRecord(SPP) },
    )

    /** Opens RFCOMM with a time limit per attempt, closing every failed socket, last winner first. */
    private fun openSocket(device: BluetoothDevice, mine: Int) {
        cancelDiscovery()
        dropLink("new connection") // never hold two links to channel 8
        val cls = device.bluetoothClass
        addLog(
            "Opening link to ${device.name ?: "glasses"} (${maskAddress(device.address)}) type=${device.type} " +
                "bond=${device.bondState} class=" + (cls?.let { "%04X".format(it.deviceClass) } ?: "-") +
                " spp=" + (device.uuids?.any { it.uuid == SPP }?.toString() ?: "unknown")
        )
        val report = mutableListOf<String>()
        val order = attempts.sortedByDescending { it.id == prefs.linkMethod }
        var fast = 0
        var slow = 0
        try {
            for ((i, at) in order.withIndex()) {
                if (mine != session.get()) throw LinkException("Cancelled.", retry = false)
                if (i > 0) Thread.sleep(if (report.lastOrNull()?.contains("timed out") == true) 1_500 else 700)
                val s = try {
                    at.make(device)
                } catch (e: Exception) {
                    report += "${at.id}: unavailable (${e.javaClass.simpleName})"
                    continue
                }
                val t0 = SystemClock.elapsedRealtime()
                try {
                    connectBounded(s, at.timeoutMs)
                } catch (e: IOException) {
                    val ms = SystemClock.elapsedRealtime() - t0
                    if (ms < 2_000) fast++ else slow++
                    report += "${at.id}: failed in $ms ms (${e.message})"
                    addLog("Link ${at.id} failed in $ms ms: ${e.message}")
                    continue
                }
                if (mine != session.get()) { runCatching { s.close() }; throw LinkException("Cancelled.", retry = false) }
                val ms = SystemClock.elapsedRealtime() - t0
                val l = Link(s, mine)
                link = l
                l.start()
                prefs.linkMethod = at.id
                report += "${at.id}: open in $ms ms"
                addLog("Link open (${at.id}) in $ms ms, packet sizes ${s.maxTransmitPacketSize}/${s.maxReceivePacketSize}")
                return
            }
        } finally {
            lastConnectReport = report.toList()
        }
        addLog("All link attempts failed: ${report.joinToString("; ")}")
        throw LinkException(
            if (fast >= 2 && slow == 0)
                "The glasses are on but another app is holding their link, usually LensMoo or another phone. " +
                    "Force-stop LensMoo (or turn Bluetooth off on the other phone), then try again."
            else
                "The glasses didn't answer. Make sure they're switched on and close to the phone."
        )
    }

    /** connect() with a hard time limit; close() from another thread is the only way to abort it. */
    private fun connectBounded(s: BluetoothSocket, timeoutMs: Long) {
        val finished = AtomicBoolean(false)
        val timedOut = AtomicBoolean(false)
        pendingSocket = s
        val task = watchdog.schedule({
            if (finished.compareAndSet(false, true)) { timedOut.set(true); runCatching { s.close() } }
        }, timeoutMs, TimeUnit.MILLISECONDS)
        try {
            s.connect()
            if (!finished.compareAndSet(false, true)) throw IOException("timed out")
        } catch (e: IOException) {
            finished.set(true)
            runCatching { s.close() }
            throw if (timedOut.get()) IOException("timed out after ${timeoutMs / 1000} s", e) else e
        } finally {
            task.cancel(false)
            pendingSocket = null
        }
    }

    /** Starts the session the way the validated clients do: 0001 and 0002, then wait at least 1.5 s. */
    private fun startSession(mine: Int) {
        val token = (1..61).map { TOKEN_CHARS.random() }.joinToString("").toByteArray(Charsets.US_ASCII)
        val blob = ByteArray(64).also { java.util.Random().nextBytes(it) }
        send(Xk.control(nextOrder(), "0001", Xk.ACTION_EXECUTE, 1, token))
        addLog("→ 0001")
        Thread.sleep(200)
        send(Xk.control(nextOrder(), "0002", Xk.ACTION_EXECUTE, 4, blob))
        addLog("→ 0002")
        Thread.sleep(1_500)
        if (mine != session.get()) throw LinkException("Cancelled.", retry = false)
    }

    /**
     * Signs in with the owner's account id (102E). The glasses may not answer 102E at all, so the
     * session is then proved with the normal setup reads; an error-code answer means the key was refused.
     */
    private fun signInWith(userKey: String) {
        val sentAt = SystemClock.elapsedRealtime()
        val r = request("102E", Xk.ACTION_EXECUTE, Xk.userBindData(userKey), 2_500, logData = false)
        // 3.3: the 102E answer (device-numbered, "02 00") now completes the request at once instead of
        // after 2.5 s; keep at least the validated setup spacing before 7110 so the glasses can settle.
        val gap = BIND_SETTLE_MS - (SystemClock.elapsedRealtime() - sentAt)
        if (r != null && gap > 0) Thread.sleep(gap)
        val outcome = Xk.bindOutcome(r)
        lastBind = "102E reply: " + (r?.let { "type ${it.replyType}, code ${it.errCode ?: "-"}" } ?: "none") + " → $outcome"
        addLog(lastBind!!)
        if (outcome == Xk.Bind.REFUSED) {
            throw LinkException("The glasses refused your key (${Xk.errorText(r?.errCode ?: 1)}). Check it in Set up.", retry = false)
        }

        // The vendor's setup order; 7110 only answers here. Its bytes are logged for the record.
        request("7110", Xk.ACTION_READ, ByteArray(0), 1_200)?.let {
            flags7110 = hex(it.data.take(16).toByteArray())
            addLog("7110 flags: $flags7110")
        }
        // 4.1 hardware test T13 (only when asked for, once): the capability mask 7100 (a read) and the
        // whole 1001 JSON. The normal setup order above and below is unchanged. 4.1.2: 7100 is the watch
        // platform's template (HARDWARE-MAP §9.3), so it is only logged: no app feature is ever turned on or off by it.
        val rawOnce = rawSetupLog
        if (rawOnce) request("7100", Xk.ACTION_READ, ByteArray(0), 1_200).let {
            addLog("T13 7100 capabilities: " + (it?.let { f -> f.errCode?.let { c -> "refused (${Xk.errorText(c)})" } ?: hex(f.data.take(48).toByteArray()) } ?: "no answer"))
        }
        val info = request("1001", Xk.ACTION_READ, ByteArray(0), 2_000)
        info?.let { applyInfo(it) }
        if (rawOnce) {
            addLog("T13 1001 info: " + (info?.let { Xk.jsonObject(it)?.let { j -> redactMac(j) } } ?: "no answer"))
            main.postDelayed({ rawSetupLog = false }, 10_000)
        }
        val batt = request("1003", Xk.ACTION_READ, ByteArray(0), 2_500)
        val code = batt?.errCode ?: info?.errCode
        if (code != null && code != 0) {
            throw LinkException("The glasses didn't accept your key (${Xk.errorText(code)}). Check it in Set up.", retry = false)
        }
        batt?.let { f -> Xk.battery(f)?.let { charging = it.first; battery = it.second } }
        if (batt == null && info == null && outcome != Xk.Bind.BOUND) {
            throw LinkException(
                "The glasses opened the link but didn't answer after sign-in. Turn them off and on, make sure LensMoo is closed, then try again."
            )
        }
        bindVerified = true
        signedIn = true
        addLog("Signed in" + (battery?.let { ", battery $it%" } ?: ""))
    }

    private fun answerText(f: Xk.Frame?, what: String): String = when {
        f == null -> "$what: no answer"
        f.errCode != null && f.errCode != 0 -> "$what: refused (${Xk.errorText(f.errCode!!)})"
        else -> "$what: answered"
    }

    /** Without a key: ask only read-only questions and record which ones the glasses answer. */
    private fun probeWithoutKey(testPhoto: Boolean) {
        val lines = mutableListOf<String>()
        val batt = request("1003", Xk.ACTION_READ, ByteArray(0), 2_500)
        batt?.let { f -> Xk.battery(f)?.let { charging = it.first; battery = it.second } }
        lines += answerText(batt, "Battery") + (if (batt?.errCode == null && battery != null) " ($battery%)" else "")
        val info = request("1001", Xk.ACTION_READ, ByteArray(0), 2_000)
        info?.let { applyInfo(it) }
        lines += answerText(info, "Device info") + (if (info?.errCode == null && deviceName != null) " ($deviceName)" else "")
        val counts = request("5713", Xk.ACTION_READ, ByteArray(0), 2_000)
        counts?.let { applyCounts(it) }
        lines += answerText(counts, "Media counts")
        infoRead = true
        if (testPhoto) {
            val q = expectPush("7320")
            try {
                val r = request("57B0", Xk.ACTION_EXECUTE, ByteArray(0), 4_000)
                val announce = if (r != null && (r.errCode ?: 0) == 0) awaitPush("7320", q, 10_000) else null
                lines += answerText(r, "Take photo") + when {
                    announce != null -> ", and a photo was announced"
                    r != null && (r.errCode ?: 0) == 0 -> ", but no photo followed"
                    else -> ""
                }
                if (announce != null) release("test photo without a key")
            } finally {
                pushWaiters.remove("7320")
            }
        }
        keylessReport = lines.toList()
        lines.forEach { addLog("Without key: $it") }
    }

    /** One plain sentence about what answered without a key. */
    fun keylessSummary(): String {
        val yes = keylessReport.filter { it.contains("answered") && !it.contains("no answer") }.map { it.substringBefore(":").lowercase(Locale.US) }
        val no = keylessReport.filterNot { it.contains(": answered") }.map { it.substringBefore(":").lowercase(Locale.US) }
        return when {
            keylessReport.isEmpty() -> ""
            no.isEmpty() -> "The glasses answered everything: ${yes.joinToString(", ")}."
            yes.isEmpty() -> "The glasses didn't answer anything without your key."
            else -> "Answered: ${yes.joinToString(", ")}. Not answered: ${no.joinToString(", ")}."
        }
    }

    /** Signs in on the current link after the key was added while connected without it. */
    fun signIn() {
        val key = prefs.userKey ?: return
        if (link == null || signedIn) return
        io.execute {
            setBusy("Signing in…")
            try {
                signInWith(key)
                lastMessage = "Signed in. Everything is ready."
                if (signedIn) signInFactsLater()
            } catch (e: Exception) {
                lastError = e.message ?: "Couldn't sign in."
            } finally {
                setReady()
            }
        }
    }

    /** Device info is answered once per session, so it's read at connect only. */
    private fun readInfo() {
        if (link == null) return
        if (!infoRead) {
            request("5713", Xk.ACTION_READ, ByteArray(0), 1_500)?.let { applyCounts(it) }
            infoRead = true
            if (signedIn) signInFactsLater()
        }
        changed()
    }

    /** 4.2.2: devices whose sign-in facts were read in this run of the app. */
    private val signInFactsDone = HashSet<String>()

    /**
     * 4.2.2: the sign-in reads (storage, 1017, 2600) once per device per run of the app, queued after the connection
     * is ready (they used to hold up the command thread for up to 4.5 s at every connect and reconnect).
     */
    private fun signInFactsLater() {
        val dev = prefs.glassesAddress ?: deviceName ?: "?"
        if (!SignInReads.due(synchronized(signInFactsDone) { signInFactsDone.toSet() }, dev)) return
        synchronized(signInFactsDone) { signInFactsDone += dev }
        io.execute { if (link != null && signedIn) runCatching { readSignInFacts() } }
    }

    /**
     * 4.2.1, read only, once at sign-in: the storage (5712), and the raw 1017 and 2600 values for the log (their
     * meaning isn't known yet). Nothing is written.
     */
    private fun readSignInFacts() {
        runCatching { request("5712", Xk.ACTION_READ, ByteArray(0), SignInReads.STORAGE_TIMEOUT_MS) }.getOrNull()?.let { f ->
            val info = GlassesStorage.parse(Xk.jsonObject(f)) ?: GlassesStorage.parseText(f.json())
            if (info != null) { storage = info; addLog(info.line + " (5712: ${info.freeBytes} of ${info.totalBytes} bytes)") }
            else addLog("Glasses storage (5712): no usable answer" + (f.errCode?.takeIf { it != 0 }?.let { " (${Xk.errorText(it)})" } ?: ""))
        }
        for (node in SignInReads.NODES) {
            val f = runCatching { request(node, Xk.ACTION_READ, ByteArray(0), 1_000) }.getOrNull()
            addLog(SignInReads.line(node, f?.let { hex(it.data.take(64).toByteArray()) }, f?.errCode?.takeIf { it != 0 }?.let { Xk.errorText(it) }))
        }
    }

    private fun applyInfo(f: Xk.Frame) {
        val j = Xk.jsonObject(f) ?: return
        fun str(k: String) = (j[k] as? String)?.takeIf { it.isNotBlank() } ?: (j[k] as? Number)?.toString()
        deviceName = str("dev_name") ?: deviceName
        firmware = str("soft_ver") ?: firmware
        model = str("prod_mode") ?: model
        if (battery == null) battery = str("battery_main")?.toIntOrNull()?.takeIf { it in 0..100 }
        val pv = j.entries.mapNotNull { (k, v) ->
            val key = k as? String ?: return@mapNotNull null
            if (key.startsWith("preview_") && v != null) key to v.toString() else null
        }.toMap()
        if (pv.isNotEmpty()) previewInfo = pv
        str("mac_addr")?.let { mac ->
            val saved = prefs.glassesAddress
            addLog("Address check: " + if (saved != null && mac.equals(saved, ignoreCase = true)) "matches" else "differs from the saved link")
        }
    }

    private fun applyCounts(f: Xk.Frame) {
        val j = Xk.jsonObject(f) ?: return
        fun num(k: String) = (j[k] as? String)?.trim()?.toIntOrNull() ?: (j[k] as? Number)?.toInt()
        photoCount = num("photo_num")
        videoCount = num("video_num")
        audioCount = num("record_num")
    }

    fun disconnect() {
        session.incrementAndGet()
        userDisconnect = true
        prefs.userStopped = true
        main.removeCallbacks(retry)
        main.removeCallbacks(settleCheck)
        recovery.reset()
        runCatching { retryLock?.release() }
        attempt = 0
        runCatching { pendingSocket?.close() } // aborts a connect() still blocking
        dropLink("you disconnected")
        state = State.IDLE
        busyText = null
        recording = false
        setPreviewOff()
        addLog("Disconnected")
        changed()
        GlassesService.stop(app)
    }

    /** Closes the current link without the lost-link path (which only runs for the current link). */
    private fun dropLink(reason: String) {
        val l = link
        link = null
        l?.close(reason)
        if (l != null) wakeWaiters()
    }

    private fun onLinkLost(l: Link) {
        if (link !== l) return
        link = null
        wakeWaiters()
        val reason = l.closeReason
        synchronized(linkLosses) { linkLosses += "${logTime.format(Date())} $reason"; while (linkLosses.size > 20) linkLosses.removeAt(0) }
        state = State.IDLE
        busyText = null
        recording = false
        micStreaming = false
        micSink = null
        setPreviewOff()
        val now = SystemClock.elapsedRealtime()
        addLog(BtDiag.lostLine(reason, if (l.rxSeen) now - l.lastRxAt else -1, l.lastRequestNode,
            if (l.lastRequestAt > 0) now - l.lastRequestAt else -1, if (l.lastWriteAt > 0) now - l.lastWriteAt else -1, now - l.openedAt))
        if (!userDisconnect) {
            val loss = recovery.linkLost(now, now - l.openedAt, lastConnectAuto)
            DropRecovery.lossLine(loss, now - l.openedAt)?.let(::addLog)
        }
        if (!userDisconnect) lastError = "Lost the connection to the glasses."
        changed()
        if (!userDisconnect) main.post { scheduleReconnect("link lost") }
    }

    // ---------------- reconnecting ----------------

    private var attempt = 0
    private var retryStart = 0L
    private val retry = Runnable { reconnectSaved() }

    /** True while the app should keep the glasses connected. */
    val wantsLink: Boolean
        get() = !userDisconnect && !gaveUp && !prefs.userStopped && prefs.glassesAddress != null && prefs.userKey != null &&
            (state != State.IDLE || prefs.autoReconnect) && !pausedForBackground

    /**
     * 2.1 "Keep connected in the background" off: the app went to the background, so the link was
     * closed without marking a user disconnect. In memory only; [resumeIfPaused] clears it.
     */
    @Volatile var pausedForBackground = false
        private set

    /**
     * Closes the link because the app left the screen (only when the person turned off "Keep connected
     * in the background"). Unlike [disconnect] it doesn't set userStopped, so [resumeIfPaused] brings it
     * back. Never interrupts a photo transfer (BUSY).
     */
    fun pause() {
        if (state == State.BUSY || pausedForBackground || !wantsLink) return
        pausedForBackground = true
        session.incrementAndGet()
        main.removeCallbacks(retry)
        main.removeCallbacks(settleCheck)
        recovery.reset()
        runCatching { retryLock?.release() }
        attempt = 0
        runCatching { pendingSocket?.close() }
        dropLink("app in background")
        state = State.IDLE
        busyText = null
        recording = false
        setPreviewOff()
        addLog("Paused while the app is in the background")
        changed()
        GlassesService.stop(app)
    }

    /** The app is back on screen: reconnect if [pause] closed the link. */
    fun resumeIfPaused() {
        if (!pausedForBackground) return
        pausedForBackground = false
        if (prefs.userStopped || userDisconnect) return
        addLog("App is back: reconnecting")
        reconnectSaved()
    }

    /** Connects to the saved glasses if allowed: auto-reconnect only while they're still paired. */
    fun reconnectSaved() {
        val addr = prefs.glassesAddress ?: return
        if (state != State.IDLE || prefs.userKey == null || !bluetoothOn()) return
        if (!isBonded(addr)) {
            lastError = "Your glasses aren't paired with this phone any more. Tap Pair new glasses on the Glasses tab."
            changed(); return
        }
        connect(addr, prefs.glassesName, manual = false)
    }

    /** Quick retries for about 3 minutes after a drop (kept awake), then wait for a wake event. */
    private fun scheduleReconnect(why: String) {
        if (!wantsLink || !prefs.autoReconnect || state != State.IDLE) return
        val addr = prefs.glassesAddress ?: return
        if (!isBonded(addr)) return
        main.removeCallbacks(retry)
        val now = SystemClock.elapsedRealtime()
        if (attempt == 0) { retryStart = now; runCatching { retryLock?.acquire(ACTIVE_RETRY_MS) } }
        if (recovery.settling) {
            // 3.9.1: after the glasses dropped Bluetooth (or a reconnect died at once), wait for them to settle.
            attempt = maxOf(attempt, 1)
            settlePhase = null
            pumpSettle()
            return
        }
        if (now - retryStart > ACTIVE_RETRY_MS) {
            attempt = 0
            runCatching { retryLock?.release() }
            addLog("Waiting for the glasses to come back ($why)")
            changed(); return
        }
        val d = DropRecovery.backoffMs(attempt++)
        addLog("Trying again in ${d / 1000} s ($why)")
        changed()
        main.postDelayed(retry, d)
    }

    /** The glasses came back in range, Bluetooth turned on, or the phone was unlocked. */
    fun onGlassesSeen(why: String) {
        if (!wantsLink || !prefs.autoReconnect || state != State.IDLE) return
        if (recovery.settling) { pumpSettle(); return } // 3.9.1: the settle wait decides when
        attempt = 0
        main.removeCallbacks(retry)
        addLog("Trying again: $why")
        main.postDelayed(retry, 1_500)
    }

    /** The radio link dropped: close the socket now instead of waiting for the read to time out. */
    fun linkDownHint() { link?.close("Bluetooth link dropped") }

    // ---------------- 3.9.1: after the glasses drop Bluetooth ----------------

    /** For the Glasses tab: set while the app waits for the glasses to come back after a drop. */
    val dropWaitText: String?
        get() = if (recovery.dropped && recovery.settling && state == State.IDLE && wantsLink && prefs.autoReconnect) DropRecovery.WAIT_TEXT else null

    /** ACL and hands-free events for the saved glasses (main thread), after they were logged. */
    private fun onBluetoothEvent(i: Intent) {
        val now = SystemClock.elapsedRealtime()
        when (i.action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> recovery.aclConnected(now)
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> if (recovery.aclDisconnected(now)) {
                // The link loss came first and the ACL followed: it was a drop, so the short retry is off.
                addLog(DropRecovery.lossLine(DropRecovery.Loss.DROPPED_BLUETOOTH, 0) ?: return)
                if (state == State.IDLE) {
                    main.removeCallbacks(retry)
                    settlePhase = null
                }
            }
            BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED ->
                recovery.handsFree(i.getIntExtra(BluetoothProfile.EXTRA_STATE, Int.MIN_VALUE), now)
            else -> return
        }
        if (recovery.settling && state == State.IDLE) pumpSettle()
    }

    /** Main thread: logs the settle phase once, then waits for it or connects when it's done. */
    private fun pumpSettle() {
        main.removeCallbacks(settleCheck)
        if (!recovery.settling || state != State.IDLE || !wantsLink || !prefs.autoReconnect) return
        val now = SystemClock.elapsedRealtime()
        val step = recovery.step(now)
        main.removeCallbacks(retry) // only the settle wait decides when, until its attempt starts
        if (step.phase != settlePhase) {
            settlePhase = step.phase
            addLog(DropRecovery.stepLine(step))
            changed()
        }
        if (step.phase == DropRecovery.Phase.GO) {
            main.postDelayed(retry, maxOf(0L, step.atMs - now))
        } else {
            main.postDelayed(settleCheck, maxOf(0L, step.atMs - now))
        }
    }

    // ---------------- frames from the glasses ----------------

    private fun handle(l: Link, f: Xk.Frame) {
        try {
            when (f.head) {
                Xk.HEAD_MEDIA -> {
                    if (f.isAck) return
                    mediaFramesSeen++
                    fullResMeter?.frame(f.payload.size)
                    if (f.fragment == 5) mediaFrag5++
                    lastMediaAt = SystemClock.elapsedRealtime()
                    burstOpen = f.fragment == 1 || f.fragment == 2
                    // The glasses wait for this on every last fragment, so it goes first, whatever happens next.
                    if (f.fragment == 3) l.trySend(Xk.mediaAck(nextOrder()).encode())
                    if (sniffing && assembler == null) sniffLog("0x4A frame divide %04X, %d B: %s".format(f.divide, f.payload.size, hex(f.payload.take(24).toByteArray())))
                    if (micStreaming && assembler == null) micBytes("4A frames", f.payload)
                    // 4.1.2 (T15): media the app asked for nothing about (no photo, live view, probe or mic): an
                    // offline "take a photo" would look like this. Listed once per burst, never acted on here.
                    if (assembler == null && !capturing && !previewWanted && !micStreaming && !fullResProbing && !qualityProbing) {
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastUnaskedMediaAt > 3_000) {
                            lastUnaskedMediaAt = now
                            unaskedPhotoPushes++
                            addLog("← 4A media the app didn't ask for (${f.payload.size} B, divide %04X)".format(f.divide))
                            recordHw("4A media, not asked for (${f.payload.size} B)")
                        }
                    }
                    l.demux.feed(f)
                }
                Xk.HEAD_CONTROL -> {
                    if (f.isAck || !f.fromDevice) return
                    // Replies and pushes alike (5710, 5711, 57A0, 5750, 7320, C107…): ack with the frame's own order.
                    Xk.ackFor(f, nextOrder())?.let { l.trySend(it.encode()) }
                    val key = (f.order shl 16) or (f.requestId and 0xFFFF)
                    val now = SystemClock.elapsedRealtime()
                    if (key == lastRxKey && now - lastRxKeyAt < 1_500) return // a repeat of the frame just handled
                    lastRxKey = key
                    lastRxKeyAt = now
                    val node = f.node
                    // 3.5: the glasses' mic stream may come as pushes; once found there they aren't logged one by one.
                    if (micStreaming && f.data.size > 40) micBytes("30 frames on node $node", f.data)
                    if (micSource != "30 frames on node $node") addLog("← $node" + (if (f.data.isNotEmpty() && f.data.size <= 24) " " + hex(f.data) else "") +
                        (f.errCode?.let { " (${Xk.errorText(it)})" } ?: ""))
                    onControl(f, node)
                }
                Xk.HEAD_LIVE -> {
                    if (f.isAck || !f.fromDevice) return
                    if (micStreaming) micBytes("1E frames", f.payload)
                    onLiveFrame(l, f)
                }
                Xk.HEAD_CUSTOM -> {
                    if (micStreaming) micBytes("2B frames", f.payload)
                    // 4.2 (full glasses test): every 2B frame's command id (its first payload byte) is counted; never answered.
                    if (!micStreaming && f.payload.isNotEmpty()) customCmdCounts.merge(f.payload[0].toInt() and 0xFF, 1, Int::plus)
                    // 4.1.2: the bytes are logged on every sign-in (not only under T13) and listed for T15.
                    if (micSource != "2B frames") addLog(Xk.customFrameLine(f.payload, rawSetupLog))
                    if (!micStreaming && !previewWanted) recordHw("2B " + hex(f.payload.take(32).toByteArray()))
                    if (sniffing) sniffLog("2B " + Xk.describeRaw(f.payload))
                    if (previewWanted) liveElement(f.payload, "a 2B frame")
                }
                else -> {
                    otherFrames++
                    // 4.1: mic audio the app didn't ask for (the glasses' own button or wake word): offered to voice chat.
                    if (!micStreaming && f.head == MIC_HEAD && MicRecords.looksLike(f.payload)) { unsolicitedMic(f.payload); return }
                    if (micStreaming) micBytes("head-%02X frames".format(f.head), f.payload)
                    sniffLog("frame with head %02X cmd %04X divide %04X, %d B: %s".format(
                        f.head, f.cmd, f.divide, f.payload.size, hex(f.payload.take(24).toByteArray())))
                    if (previewWanted) liveElement(f.payload, "a head-%02X frame".format(f.head))
                }
            }
        } catch (e: Exception) {
            addLog("Bad frame: ${e.message}")
        }
    }

    /** A state node the glasses also push: a non-error frame on it still goes through the push handling. */
    private fun alsoPush(f: Xk.Frame, node: String) = node in PUSH_NODES && f.replyType != Xk.FMT_ERRCODE

    /** The node of a request that timed out in the last 15 s with this id, or null. */
    private fun staleNodeFor(rid: Int): String? {
        val e = staleIds[rid] ?: return null
        if (SystemClock.elapsedRealtime() - e.second > STALE_MS) { staleIds.remove(rid); return null }
        return e.first
    }

    private fun onControl(f: Xk.Frame, node: String) {
        // 4.2 (full glasses test): every push and reply the glasses send, by node, listen only.
        pushTap?.let { t -> val d = f.data.copyOf(); main.post { t(node, d) } }
        if (node in LISTEN_ONLY) recordHw("$node push" + if (f.data.isNotEmpty() && f.data.size <= 24) " " + hex(f.data) else "")
        // A reply to something we're waiting for?
        val p = pending[node]
        when (Xk.matchReply(p?.rid, f, staleNodeFor(f.requestId))) {
            Xk.ReplyMatch.EXACT -> { p!!.q.offer(f); afterReply(f, node); if (!alsoPush(f, node)) return }
            Xk.ReplyMatch.BY_NODE -> {
                val n = byNodeLogged.merge(node, 1, Int::plus) ?: 1
                if (n <= 3) addLog("$node answered in the device-numbered form (id %04X, ours %04X, action %04X)".format(f.requestId, p!!.rid, f.action and 0xFFFF))
                p!!.q.offer(f); afterReply(f, node)
                // 5710/57A0/5790… are pushes too: the live view and recording state must still see them.
                if (!alsoPush(f, node)) return
            }
            Xk.ReplyMatch.LATE -> { addLog("Ignored a late $node reply"); return }
            Xk.ReplyMatch.NONE -> {
                afterReply(f, node)
                if (fullResProbing) fullResUnsolicited += "unsolicited ← $node: " + FullRes.replyText(f.replyType, f.errCode, f.data, f.json())
            }
        }
        when (node) {
            "7320" -> {
                val waiter = pushWaiters["7320"]
                // 4.1.2 (T15): a photo announce with no photo command from the app (button, or a voice command?).
                if (waiter == null && !capturing && !fullResProbing) {
                    unaskedPhotoPushes++
                    recordHw("7320 photo announced, no photo command from the app" + if (f.data.isNotEmpty() && f.data.size <= 24) ": " + hex(f.data) else "")
                }
                when {
                    waiter != null -> waiter.offer(f)
                    assembler != null -> { pendingAnnounce = f; addLog("Button photo waiting for the current download") }
                    else -> buttonPhoto(f)
                }
                return
            }
            // Assistant touch hook: a tap on the glasses starts a voice question. 4.1: every touch push is
            // logged with its whole payload and the time since the last one (hardware test T1), and goes to
            // the gesture classifier when one is set.
            "C101", "C107" -> {
                val now = SystemClock.elapsedRealtime()
                val gap = if (lastTouchAt > 0) now - lastTouchAt else -1
                lastTouchAt = now
                val data = f.data.copyOf()
                addLog("Touch push $node, ${data.size} B" + (if (data.isNotEmpty()) ": " + hex(data.take(64).toByteArray()) else "") +
                    (if (gap >= 0) ", $gap ms after the last" else ""))
                recordHw("$node " + (if (data.isEmpty()) "(no data)" else hex(data.take(64).toByteArray())) + (if (gap >= 0) " +$gap ms" else ""))
                if (probing) addLog("Touch ignored: the live view test is running")
                // 4.2.1: the E13C-5 pushes C107 when its mic stream opens; that isn't a touch.
                else if (node == "C107" && micStreaming && now - micStartAt < MIC_START_TOUCH_MS) addLog("Touch push C107 at the mic stream's start: not a touch, ignored")
                else {
                    val ev = onTouchEvent
                    if (ev != null) main.post { ev(node, data) } else onTouch?.let { cb -> main.post { cb() } }
                }
            }
            "57B1" -> {
                // 3.5: the app sends 57B0 only from takePhoto (logged as → 57B0); anything else is the glasses' own button.
                if (!capturing && (preview != Preview.OFF || keepPreview)) {
                    addLog("Live view: the glasses fired their own shutter (57B1; the app sent no photo command). " +
                        "That photo is saved as a button photo, then live view opens again")
                    shutterWhileLive = true
                }
                // 4.1.2 (T15): the shutter with no photo command from the app: the button, or an offline voice command.
                if (!capturing && !fullResProbing) {
                    unaskedPhotoPushes++
                    addLog("← 57B1 shutter with no photo command from the app (the photo button, or a voice command?)")
                    recordHw("57B1 shutter, no photo command from the app")
                }
                if (!quietCapture) onShutter?.let { cb -> main.post { cb() } } // 2.1 hook: phone-side shutter sound
                if (capturing) { busyText = "Processing the photo…"; changed() }
            }
            "5790" -> if (f.data.isNotEmpty()) { recording = f.data[0].toInt() == 1; changed() }
            "5710" -> if (f.data.isNotEmpty()) onPreviewState(f.data[0].toInt() and 0xFF)
            "5760" -> {
                val v = f.data.firstOrNull()?.toInt()
                // 4.2.5: a state change with no 5750 from the app in the last 5 s is the glasses' voice button ([VoiceButton]).
                val now = SystemClock.elapsedRealtime()
                val verdict = voiceButton.on5760(v, now)
                val since = voiceButton.sinceApp(now)
                // 4.2.1: every 5760 state with its time, and how long after the app's mic stream started (seen at mic start on the E13C-5).
                addLog(MemoState.line(v, System.currentTimeMillis(), if (micStreaming) now - micStartAt else null) + ": " + verdict.note +
                    (since?.let { String.format(java.util.Locale.US, " (the app's last 5750 %.1f s before)", it / 1000.0) } ?: "") +
                    if (verdict == VoiceButton.Verdict.GESTURE) (if (onButtonPush == null) "; nothing set to run it now" else " → Glasses voice button") else "")
                recordHw("5760 ${v ?: "-"} " + verdict.name.lowercase(java.util.Locale.US))
                if (verdict == VoiceButton.Verdict.GESTURE) onButtonPush?.let { cb -> main.post { cb("5760", f.data.copyOf()) } }
            }
            // Video-preview state per the vendor SDK (0 off, 1 on). Recorded only; the live view decides by frames.
            "57A0" -> if (f.replyType == Xk.FMT_BIN && f.data.isNotEmpty()) {
                previewState57A0 = f.data[0].toInt() and 0xFF
                addLog("Video preview state (57A0): $previewState57A0")
            }
        }
        pushWaiters[node]?.offer(f)
    }

    /** Values worth keeping from any reply or push, whoever asked. */
    private fun afterReply(f: Xk.Frame, node: String) {
        when (node) {
            "1003" -> Xk.battery(f)?.let {
                val wasCharging = charging; val wasLevel = battery
                charging = it.first; battery = it.second
                // 4.1: every change the glasses push is logged and surfaced (charging starts or stops, level steps).
                if (wasCharging != it.first || wasLevel != it.second) {
                    addLog("Glasses battery ${it.second}%" + if (it.first) ", charging" else "")
                    recordHw("1003 battery ${it.second}%" + if (it.first) " charging" else "")
                    onBattery?.let { cb -> main.post { cb(it.second, it.first, wasCharging) } }
                }
                changed()
            }
        }
    }

    // ---- Assistant touch hook (begin) ----
    /** Called on the main thread when the glasses report a touch-pad tap (nodes C101 / C107). */
    @Volatile var onTouch: (() -> Unit)? = null
    // ---- Assistant touch hook (end) ----

    // ---- 4.1 hardware hooks (main thread) ----
    /** Every touch push with its node and payload, for the gesture classifier; when set, [onTouch] isn't called. */
    @Volatile var onTouchEvent: ((String, ByteArray) -> Unit)? = null
    /** A button push the app didn't ask for (4.2.5: node 5760, a voice-memo state change the app's 5750 didn't cause). */
    @Volatile var onButtonPush: ((String, ByteArray) -> Unit)? = null
    /** 4.2.5: tells the glasses' voice button (5760) from the app's own mic commands, and from the same press's media key. */
    val voiceButton = VoiceButton()
    /** The glasses pushed a battery change: level, charging, and whether it was charging before (null: unknown). */
    @Volatile var onBattery: ((Int, Boolean, Boolean?) -> Unit)? = null
    /** The glasses started streaming their mic by themselves (head-0x1F audio the app didn't ask for). */
    @Volatile var onGlassesMic: (() -> Unit)? = null
    /** Hardware test T1/T7/T9…: a watcher that sees every hardware event line as it happens. */
    @Volatile var hwWatcher: ((String) -> Unit)? = null
    private var lastTouchAt = 0L
    private val hwEvents = java.util.ArrayDeque<String>()

    private fun recordHw(line: String) {
        val t = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()) + "  " + line
        synchronized(hwEvents) { hwEvents.addLast(t); while (hwEvents.size > 60) hwEvents.removeFirst() }
        hwWatcher?.let { w -> main.post { w(line) } }
    }

    /** The last hardware events (touches, buttons, battery, unsolicited mic), newest last. */
    fun hardwareEvents(): List<String> = synchronized(hwEvents) { hwEvents.toList() }

    // ---- 2.1 hooks (read-only; called after the existing success lines) ----
    /** Main thread: the glasses reported the shutter fired (node 57B1). */
    @Volatile var onShutter: (() -> Unit)? = null
    /** Main thread: a photo was saved; the flag is true for photos taken with the glasses' own button. */
    @Volatile var onPhotoSaved: ((Uri, Boolean) -> Unit)? = null
    private fun photoSaved(uri: Uri, fromButton: Boolean) { onPhotoSaved?.let { cb -> main.post { cb(uri, fromButton) } } }

    // ---------------- media ----------------

    @Volatile private var assembler: Xk.PhotoAssembler? = null
    @Volatile private var capturing = false
    /** 4.1: a photo is being taken or is coming over the link (the route policy keeps the mic off the link then). */
    val photoBusy: Boolean get() = capturing || assembler != null
    @Volatile private var pendingAnnounce: Xk.Frame? = null
    @Volatile private var lastMediaAt = 0L
    @Volatile private var burstOpen = false
    private val busyFlag = AtomicBoolean(false)
    private var mediaNotes = 0

    /** Live view is open, opening or being tested: media that isn't a photo download goes to it. */
    private val previewWanted get() = preview != Preview.OFF || probing

    private fun onMediaElement(type: Int, e: ByteArray) {
        // 3.8: during "Find full-size photos", anything that isn't the photo being downloaded is counted and kept.
        if (assembler == null) fullResMeter?.let { it.element(type, e); return }
        when (type) {
            Xk.MEDIA_PHOTO -> {
                val asm = assembler
                if (asm == null) {
                    if (micStreaming) { micBytes("4A type-0 elements", e); return }
                    if (previewWanted && liveElement(e, "a photo-type element")) return
                    note("Photo data arrived with no download running (${e.size} B)"); return
                }
                when (asm.offer(e)) {
                    Xk.PhotoAssembler.Result.DONE -> mediaDone.offer(true)
                    Xk.PhotoAssembler.Result.FAILED -> mediaDone.offer(false)
                    Xk.PhotoAssembler.Result.MORE -> {}
                }
            }
            Xk.MEDIA_H264 -> {
                val au = VideoAu.fromElement(e, SystemClock.elapsedRealtimeNanos())
                if (au == null) {
                    if (previewWanted && liveElement(e, "a type-2 element")) return
                    note("Unreadable video element (${e.size} B)"); return
                }
                videoFrames++
                if (preview != Preview.ON) { preview = Preview.ON; changed() }
                deliver(au)
            }
            else -> {
                if (micStreaming) { micBytes("4A type-$type elements", e); return }
                if (!(previewWanted && liveElement(e, "a type-$type element"))) note("Unknown media type $type (${e.size} B)")
            }
        }
    }

    /**
     * 3.3: anything that might be a live view picture, whatever carried it: a whole JPEG (small
     * previews may be sent as pictures) or H.264 behind an unknown header. True when it was used.
     */
    private fun liveElement(e: ByteArray, what: String): Boolean {
        val j = Xk.jpegStart(e)
        if (j >= 0) {
            val last = e.size - 1
            val whole = (maxOf(j, last - 16) until last).any { e[it] == 0xFF.toByte() && e[it + 1] == 0xD9.toByte() }
            if (!whole) { sniffLog("part of a JPEG in $what (${e.size} B)"); return false }
            jpegFrames++
            if (jpegFrames <= 3) addLog("Live view: a whole JPEG picture arrived in $what (${e.size - j} B)")
            if (preview != Preview.ON && preview != Preview.OFF) { preview = Preview.ON; changed() }
            jpegSink?.invoke(e.copyOfRange(j, e.size))
            return true
        }
        val au = VideoAu.scan(e, SystemClock.elapsedRealtimeNanos())
        if (au != null) {
            videoFrames++
            if (videoFrames <= 3) addLog("Live view: H.264 found in $what (${e.size} B)")
            if (preview != Preview.ON && preview != Preview.OFF) { preview = Preview.ON; changed() }
            deliver(au)
            return true
        }
        sniffLog("$what not used: " + Xk.describeRaw(e))
        return false
    }

    /**
     * 3.4: one head-0x1E fragment (reader thread, never blocks). The ack goes out first, as for
     * photos, then the fragment joins its picture; a whole H.264 picture goes to [videoSink].
     */
    private fun onLiveFrame(l: Link, f: Xk.Frame) {
        val now = SystemClock.elapsedRealtime()
        val fed = l.live.feed(f)
        LiveAck.framesFor(ackPicker.current, f, fed.lastOfPicture, ::nextOrder).forEach { l.trySend(it.encode()) }
        liveFragments++
        liveBytes += f.payload.size
        lastLiveAt = now
        if (!probing) ackPicker.onFragment(now)
        fed.dropped?.let { why ->
            liveDropped++
            // 3.5: the decoder waits for the next key picture (no command is known that asks the glasses for one).
            liveGapSink?.invoke()
            dropLog.allow(now)?.let { held ->
                addLog("Live view: dropped an unfinished picture ($why)" + (if (held > 0) "; $held more since the last note" else "") +
                    if (liveDropped == 1L) ". Fine to drop; the picture waits for the next key frame (at most 2 s)" else "")
            }
        }
        val e = fed.element ?: return
        if (e.type != Xk.MEDIA_H264) {
            if (micStreaming) { micBytes("1E type-${e.type} elements", e.body); return }
            liveNote("Live view: element type ${e.type} on head 1E (${e.body.size} B), not video; counted")
            if (previewWanted) liveElement(e.body, "a type-${e.type} element on head 1E")
            return
        }
        val ns = SystemClock.elapsedRealtimeNanos()
        val au = (if (H264.nals(e.body) != null) VideoAu(e.body, ns) else null)?.takeIf { it.picture || it.sps != null }
            ?: VideoAu.scan(e.body, ns)
        if (au == null) { liveNote("Live view: a head-1E picture without H.264 (${e.body.size} B): " + Xk.describeRaw(e.body)); return }
        livePictures++
        if (!probing) ackPicker.onPicture(now)
        videoFrames++
        if (livePictures - livePicturesAtOpen == 1L) {
            val size = au.sps?.let { H264.spsSize(it) }?.let { "${it.first}×${it.second}" } ?: "size not in this picture"
            addLog("Live view: first picture on head 1E, ${e.body.size} B, NAL types ${au.nalTypes}, $size, acks: $liveAckLabel")
        }
        if (preview != Preview.ON && preview != Preview.OFF) { preview = Preview.ON; changed() }
        deliver(au)
    }

    /** 3.5: hands a picture to the screen, first replaying the cached start pictures to a screen that just reattached. */
    private fun deliver(au: VideoAu) {
        qualityMeter?.feed(au.sps, au.picture, au.annexB.size)
        if (au.sps != null) lastSpsAu = au
        if (au.entry) lastEntryAu = au
        val sink = videoSink ?: return
        if (replayToSink) {
            replayToSink = false
            if (!au.entry) {
                lastSpsAu?.takeIf { it !== lastEntryAu }?.let(sink)
                lastEntryAu?.let(sink)
            }
        }
        sink(au)
    }

    /** Live view notes: at most 20 per open, so a broken stream can't fill the log. */
    private fun liveNote(line: String) { if (liveNotes++ < 20) addLog(line) }

    // ---------------- receive sniffer (3.3) ----------------

    private fun onSkipped(first: ByteArray, length: Int) {
        skippedRuns++
        skippedBytes += length
        sniffLog("skipped " + Xk.describeRaw(first, length))
    }

    /** Logs while the sniffer runs: at most 60 lines a session, one per 150 ms after the first ten. */
    private fun sniffLog(line: String) {
        if (!sniffing) return
        val now = SystemClock.elapsedRealtime()
        synchronized(this) {
            if (sniffLines >= 60) return
            if (sniffLines >= 10 && now - sniffLastAt < 150) return
            sniffLines++
            sniffLastAt = now
        }
        addLog("Sniffer: $line")
    }

    private fun startSniff(why: String) {
        synchronized(this) { sniffLines = 0 }
        mediaNotes = 0
        livePicturesAtOpen = livePictures
        sniffing = true
        link?.parser?.lenient = true
        addLog("Sniffer on ($why): ${rxBytes} B read so far, ${skippedBytes} B skipped")
    }

    private fun stopSniff() {
        if (!sniffing) return
        sniffing = false
        link?.parser?.lenient = false
    }

    /** Counters for one listening window, so the log shows what the radio carried. */
    private inner class RxWindow {
        val rx0 = rxBytes; val skip0 = skippedBytes; val other0 = otherFrames; val media0 = mediaFramesSeen
        val video0 = videoFrames; val jpeg0 = jpegFrames; val f50 = mediaFrag5; val live0 = liveFragments
        val frameBytes0 = link?.parser?.frameBytes ?: 0L
        val media get() = mediaFramesSeen - media0
        val pictures get() = (videoFrames - video0) + (jpegFrames - jpeg0)
        fun text(): String {
            val fb = (link?.parser?.frameBytes ?: 0L) - frameBytes0
            return "${rxBytes - rx0} B read, $fb B in frames, ${skippedBytes - skip0} B skipped, $media media frame(s), " +
                "${videoFrames - video0} video picture(s), ${jpegFrames - jpeg0} JPEG picture(s), ${mediaFrag5 - f50} divideType-5, " +
                "${liveFragments - live0} live video fragment(s), ${otherFrames - other0} unknown-head frame(s)"
        }
    }

    // ---------------- audio gate (3.3) ----------------

    /**
     * Why the glasses' call audio (SCO) must not start right now, or null. Starting it during a
     * connect, a photo transfer or the live view test, or in the first seconds of a new link, has
     * dropped the Bluetooth link on the owner's phone.
     */
    fun audioBlocker(): String? = audioBlockerFor(
        state, probing, capturing || assembler != null, SystemClock.elapsedRealtime() - readySince,
    )

    /** How long a glasses tap should wait before starting a voice question: 0 now, null to drop it. */
    fun tapDelayMs(): Long? = tapDelayFor(state, probing, SystemClock.elapsedRealtime() - readySince)

    private fun onMediaBroken(type: Int?, why: String) {
        note("Media element dropped: $why")
        if (type == null || type == Xk.MEDIA_PHOTO) {
            if (assembler?.fail(why) == Xk.PhotoAssembler.Result.FAILED) mediaDone.offer(false)
        }
    }

    private fun note(line: String) { if (mediaNotes++ < 40) addLog(line) }

    /**
     * Fire the camera, pull the picture over Bluetooth, and save it to the gallery. [onDone] (main
     * thread) gets the saved photo or null. [announce] false is the Snapshot view: no shutter sound,
     * no photo notification and the "last photo" stays as it was.
     */
    fun takePhoto(onDone: ((Uri?) -> Unit)? = null, announce: Boolean = true, auto: Boolean = false) {
        // 3.5: while live view is opening or on, only a photo the person asked for (shutter, voice, widget) is taken.
        if (auto && !autoPhotoAllowed(preview, keepPreview, liveDebounce.closePending, micStreaming)) {
            addLog("Photo not taken: live view is open or opening, and only the shutter takes photos then")
            onDone?.let { cb -> main.post { cb(null) } }
            return
        }
        if (state != State.READY || probing || !busyFlag.compareAndSet(false, true)) {
            onDone?.let { cb -> main.post { cb(null) } }
            return
        }
        quietCapture = !announce
        val loud = announce
        setBusy(if (loud) "Taking a photo…" else "Snapshot…")
        io.execute {
            var reopen = false
            var saved: Uri? = null
            try {
                if (preview == Preview.ON || preview == Preview.OPENING) { closePreviewNow(); reopen = keepPreview }
                capturing = true
                val q = expectPush("7320")
                val r = request("57B0", Xk.ACTION_EXECUTE, ByteArray(0), 4_000)
                r?.errCode?.takeIf { it != 0 }?.let {
                    throw LinkException(
                        if (!signedIn) "the glasses need your key for photos (${Xk.errorText(it)}). Finish setup on the Glasses tab."
                        else if (it == 1) "the glasses didn't accept your key (${Xk.errorText(it)}). Check it in Set up."
                        else "the camera is busy (${Xk.errorText(it)})."
                    )
                }
                val announce = awaitPush("7320", q, 12_000) ?: throw LinkException("the glasses didn't report a new photo.")
                val count = Xk.elementCount(announce)
                if (count == null) { release("bad part count"); throw LinkException("the glasses announced an unreadable photo.") }
                val uri = download(count)
                saved = uri
                if (loud) {
                    lastPhoto = uri
                    lastMessage = "Photo saved to your gallery."
                    lastPhoto?.let { photoSaved(it, false) }
                }
            } catch (e: Exception) {
                lastError = "Photo failed: ${e.message}"
            } finally {
                pushWaiters.remove("7320")
                capturing = false
                quietCapture = false
                busyFlag.set(false)
                setReady()
                fetchPendingAnnounce()
                if (reopen && link != null) openPreviewNow()
                onDone?.let { cb -> val u = saved; main.post { cb(u) } }
            }
        }
    }

    /** A photo taken with the button on the glasses. It must be downloaded or released with 7500. */
    private fun buttonPhoto(f: Xk.Frame) {
        if (!prefs.saveButtonPhotos) {
            io.execute { release("button photo saving is off"); addLog("Button photo skipped (turned off in Settings)") }
            return
        }
        capturing = true
        io.execute {
            setBusy("Saving the photo from the glasses…")
            try {
                val count = Xk.elementCount(f)
                if (count == null) { release("bad part count"); throw LinkException("unreadable photo announcement") }
                lastPhoto = download(count)
                lastMessage = "Saved the photo you took with the glasses."
                lastPhoto?.let { photoSaved(it, true) }
            } catch (e: Exception) {
                lastError = "Couldn't fetch that photo: ${e.message}"
            } finally {
                capturing = false
                setReady()
                fetchPendingAnnounce()
                // 3.5: the glasses' own shutter interrupted live view: open it again for the screen that wants it.
                if (shutterWhileLive || (keepPreview && preview != Preview.ON)) {
                    shutterWhileLive = false
                    if (keepPreview && link != null && preview != Preview.ON && !probing) {
                        addLog("Live view: opening again after the photo from the glasses' button")
                        runCatching { openPreviewNow() }
                    }
                }
            }
        }
    }

    private fun fetchPendingAnnounce() {
        val f = pendingAnnounce ?: return
        pendingAnnounce = null
        if (link != null) buttonPhoto(f)
    }

    /** Ends (or aborts) the glasses' current transfer so they never stay blocked. */
    private fun release(why: String) {
        if (link == null) return
        addLog("Releasing the transfer: $why")
        runCatching { request("7500", Xk.ACTION_EXECUTE, ByteArray(0), 2_000) }
    }

    /** 3.8: the last photo that came over Bluetooth: its frame header (null when unreadable), bytes and parts. */
    data class BtPhoto(val info: JpegInfo.Info?, val bytes: Int, val pictures: Int, val parts: String, val uri: Uri)
    @Volatile var lastBtPhoto: BtPhoto? = null
        private set

    /**
     * Fetches the [count] parts with 7300 and saves the JPEG unchanged. 3.8: the pixel size is read from
     * its frame header and logged with every photo ("Photo 640x480, 71 KB …"), and kept for the Import
     * tab's comparison. [beforeRelease] (the full-size probe only) runs after the last part, before 7500.
     */
    private fun download(count: Int, namePrefix: String = "P3_IMG_", record: Boolean = true, beforeRelease: (() -> Unit)? = null): Uri {
        val asm = Xk.PhotoAssembler(count)
        assembler = asm
        runCatching { xferLock?.acquire(120_000) }
        val t0 = SystemClock.elapsedRealtime()
        var retries = 0
        var ok = false
        try {
            for (i in 1..count) {
                var tries = 0
                while (!asm.has(i)) {
                    if (tries > ELEMENT_RETRIES) throw LinkException(asm.failReason ?: "part $i never arrived")
                    if (tries > 0) {
                        retries++
                        addLog("Retry part $i: ${asm.failReason ?: "no data"}")
                        waitQuiet()
                    }
                    busyText = "Downloading photo ${(i - 1) * 100 / count}%"
                    changed()
                    mediaDone.clear()
                    asm.start(i)
                    val rid = nextRequestId()
                    val p = Pending("7300", rid)
                    pending["7300"] = p
                    try {
                        send(Xk.control(nextOrder(), "7300", Xk.ACTION_WRITE, rid, byteArrayOf(i.toByte())))
                        val sentAt = SystemClock.elapsedRealtime()
                        while (true) {
                            val r = mediaDone.poll(250, TimeUnit.MILLISECONDS)
                            if (link == null) throw LinkException("Lost the connection to the glasses.")
                            if (r != null) break
                            p.q.poll()?.let { reply ->
                                if (reply === linkDown) throw LinkException("Lost the connection to the glasses.")
                                reply.errCode?.takeIf { it != 0 }?.let { throw LinkException("the glasses refused part $i (${Xk.errorText(it)})") }
                            }
                            val now = SystemClock.elapsedRealtime()
                            if (now - maxOf(sentAt, lastMediaAt) > ELEMENT_IDLE_MS || now - sentAt > ELEMENT_CAP_MS) {
                                asm.fail("no data for ${ELEMENT_IDLE_MS / 1000} s")
                                break
                            }
                        }
                    } finally {
                        pending.remove("7300", p)
                    }
                    tries++
                }
            }
            val img = asm.jpeg()
            ok = true
            val ms = SystemClock.elapsedRealtime() - t0
            val info = runCatching { JpegInfo.parse(img) }.getOrNull()
            val pictures = JpegInfo.soiCount(img)
            addLog(JpegInfo.headline(info, img.size.toLong()) + " (" + JpegInfo.details(info, pictures) + ") in $count parts, $ms ms, " +
                "${if (ms > 0) img.size / ms else 0} KB/s, $retries retries")
            val uri = saveJpeg(img, namePrefix)
            lastBtPhoto = BtPhoto(info, img.size, pictures, asm.partSummary(), uri)
            if (record) runCatching {
                prefs.bluetoothPhotoSizes = PhotoStats.append(prefs.bluetoothPhotoSizes,
                    listOf(PhotoStats.Size(info?.width ?: 0, info?.height ?: 0, img.size.toLong())))
            }
            return uri
        } finally {
            assembler = null
            if (ok && beforeRelease != null && link != null) runCatching { beforeRelease() }
            if (link != null) runCatching { request("7500", Xk.ACTION_EXECUTE, ByteArray(0), 2_000) }
            if (!ok) addLog("Transfer ended early (sent 7500)")
            runCatching { xferLock?.release() }
        }
    }

    /** Lets a half-sent burst drain before asking for the same part again. */
    private fun waitQuiet() {
        val end = SystemClock.elapsedRealtime() + 4_000
        while (burstOpen && SystemClock.elapsedRealtime() < end && SystemClock.elapsedRealtime() - lastMediaAt < 1_500) Thread.sleep(50)
        burstOpen = false
    }

    private fun saveJpeg(bytes: ByteArray, prefix: String = "P3_IMG_"): Uri {
        val name = prefix + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".jpg"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/" + prefs.albumName)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            put(MediaStore.MediaColumns.DATE_TAKEN, System.currentTimeMillis())
        }
        val resolver = app.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: throw IOException("couldn't create the gallery file")
        try {
            resolver.openOutputStream(uri, "w")!!.use { it.write(bytes) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        addLog("Saved photo, ${bytes.size / 1024} KB")
        return uri
    }

    // ---------------- other actions ----------------

    fun refresh() = io.execute {
        if (link == null) return@execute
        runCatching {
            request("1003", Xk.ACTION_READ, ByteArray(0), 1_500)
            request("5713", Xk.ACTION_READ, ByteArray(0), 1_500)?.let { applyCounts(it) }
        }
        changed()
    }

    /** Start or stop recording on the glasses themselves (only some models store video). */
    fun setRecording(on: Boolean) {
        if (state != State.READY || !busyFlag.compareAndSet(false, true)) return
        setBusy(if (on) "Starting video…" else "Stopping video…")
        io.execute {
            try {
                if (on && preview != Preview.OFF) closePreviewNow()
                val before = videoCount
                val reply = request("5780", Xk.ACTION_EXECUTE, byteArrayOf(if (on) 1 else 0), 5_000)
                    ?: throw LinkException("no answer from the glasses.")
                reply.errCode?.takeIf { it != 0 }?.let { code ->
                    throw LinkException(
                        when (code) {
                            2 -> "the glasses are busy (live view or mic in use). Try again in a moment."
                            3, 4 -> "these glasses can't record from the app. Use Live view to record on the phone."
                            else -> Xk.errorText(code) + "."
                        }
                    )
                }
                recording = on
                if (!on) {
                    request("5713", Xk.ACTION_READ, ByteArray(0), 1_500)?.let { applyCounts(it) }
                    val after = videoCount
                    lastMessage = if (before != null && after != null && after > before) "Recording saved on the glasses."
                    else "Recording stopped. If no new video shows up, your glasses don't store videos: use Live view to record on the phone."
                } else lastMessage = "Recording on the glasses."
            } catch (e: Exception) {
                lastError = "Video ${if (on) "start" else "stop"} failed: ${e.message}"
            } finally {
                busyFlag.set(false)
                setReady()
            }
        }
    }

    // ---------------- live view ----------------

    /**
     * Opens the glasses' live video. [done] gets null when it's open, or a message. 3.5: an open within
     * 1.5 s of a close keeps the stream running (nothing is sent; the screen gets the cached start
     * pictures), and an open right after a real close waits until 1.5 s after it.
     */
    fun openPreview(done: (String?) -> Unit) {
        keepPreview = true
        reopenedAt = 0L
        closeToken++
        val my = ++openToken
        val d = liveDebounce.open(SystemClock.elapsedRealtime())
        if (d.keepRunning && link != null && (preview == Preview.ON || preview == Preview.OPENING)) {
            replayToSink = true
            addLog("Live view: kept open (closed and opened again within ${LIVE_DEBOUNCE_MS} ms)")
            main.post { done(null) }
            return
        }
        val go = Runnable {
            if (my != openToken || !keepPreview) return@Runnable
            io.execute {
                if (my != openToken || !keepPreview) return@execute
                val msg = try { openPreviewNow() } catch (e: Exception) { e.message ?: "Couldn't open live view." }
                main.post { done(msg) }
            }
        }
        if (d.delayMs > 0) {
            addLog("Live view: opening in ${d.delayMs} ms (it was closed a moment ago)")
            main.postDelayed(go, d.delayMs)
        } else go.run()
    }

    @Volatile private var openToken = 0

    /**
     * 3.6: the data the 5720 open sends. 4.1.1: the data the last open actually used (the detail
     * ladder, [VideoQuality.OpenLadder]), else High's data, else the remembered detail setting, else the
     * top of the chosen ladder (4.1.2: `[01]` for Smooth, `[01 03]` for Detail). The close is always `[00]`.
     */
    private fun openData(): ByteArray = openUsed
        ?: (if (prefs.liveQualityHigh) prefs.liveQualityData else null)
        ?: prefs.liveDetailData ?: VideoQuality.ladder(prefs.liveDetailFirst).first()

    /** 4.1.1: the open data the live view is running with now (null before the first open). */
    @Volatile private var openUsed: ByteArray? = null

    /** 4.1.2: the open data the live view is running with, while it runs (for Sharp snapshot's hint). */
    val liveOpenData: ByteArray? get() = if (preview == Preview.ON) openUsed else null

    /** 4.1.1: true while an open is still trying settings, so the screen doesn't start its own test. */
    @Volatile var liveOpening = false; private set

    /** 4.1.1: true while the open closes one setting itself before trying the next one down. */
    @Volatile private var ladderClosing = false

    /** 3.6: what the live view opens with, for the screen ("Standard · [01] smooth" or "High 640×480"). */
    val qualityLabel: String get() {
        val d = openData()
        if (prefs.liveQualityHigh && d.contentEquals(prefs.liveQualityData)) return "High " + (prefs.liveQualitySize?.let { "${it.first}×${it.second}" } ?: VideoQuality.hex(d))
        return "Standard · [${VideoQuality.hex(d)}]" + (VideoQuality.detailName(d)?.let { " $it" } ?: "")
    }

    private fun openPreviewNow(): String? {
        if (link == null) return "Connect the glasses first."
        preview = Preview.OPENING
        videoFrames = 0
        changed()
        startSniff("live view")
        link?.live?.reset()
        ackPicker.restart()
        liveNotes = 0
        dropLog.reset()
        lastSpsAu = null
        lastEntryAu = null
        addLog("Live view: acks for live video fragments: ${ackPicker.current.label}" +
            if (ackPicker.locked) " (saved)" else " (testing; switches if under 2 fps for 5 s)")
        val q5710 = expectPush("5710")
        liveOpening = true
        try {
            return openLadder(q5710)
        } finally {
            liveOpening = false
            pushWaiters.remove("5710", q5710)
        }
    }

    /**
     * 4.1.1: opens with the first setting that works. Tries [VideoQuality.OpenLadder]'s order (High's
     * data first when chosen, then 4.1.2's Smooth order `[01]`, `[01 03]`, `[01 02]`, `[01 01]`, or with
     * Settings › Live view › Detail `[01 03]`, `[01 02]`, `[01 01]`, `[01]`, from the remembered one down):
     * a refused setting goes straight to the next; an accepted one with no picture in
     * [VideoQuality.NO_VIDEO_MS] is closed with `[00]` and, [LIVE_DEBOUNCE_MS] later, the next is opened.
     * The setting that gave pictures is remembered ([Prefs.liveDetailData]). Busy is never a reason to
     * step down. A command the live view test learned (not 5720) opens as before, with no ladder.
     */
    private fun openLadder(q5710: LinkedBlockingQueue<Xk.Frame>): String? {
        val high = if (prefs.liveQualityHigh) prefs.liveQualityData else null
        if (prefs.migrateLiveDetail()) addLog("Live view: 4.1.2 opens Smooth [01] first (30 fps); the remembered detail setting was reset")
        val detail = prefs.liveDetailFirst
        val ladder = VideoQuality.OpenLadder(high, prefs.liveDetailData, detail)
        var data = ladder.current
        while (true) {
            val name = VideoQuality.detailName(data)?.let { " ($it)" } ?: if (high != null && data.contentEquals(high)) " (High)" else ""
            addLog("Live view: opening 5720/${prefs.previewAction} with [${VideoQuality.hex(data)}]$name" +
                if (ladder.index == 0 && prefs.liveDetailData != null && data.contentEquals(prefs.liveDetailData)) ", the setting that worked last time" else "")
            openUsed = data
            val pictures0 = jpegFrames
            val msg = openPreviewInner(data)
            if (openedWith != null) {
                if (preview == Preview.ON) afterOpen(q5710, data)
                return msg
            }
            val outcome = when (preview) {
                Preview.ON -> {
                    val acceptedAt = SystemClock.elapsedRealtime()
                    if (afterOpen(q5710, data)) VideoQuality.Outcome.BUSY
                    else waitForPicture(acceptedAt, pictures0)
                }
                Preview.BUSY -> VideoQuality.Outcome.BUSY
                else -> VideoQuality.Outcome.REFUSED
            }
            val next = ladder.next(outcome)
            when (outcome) {
                VideoQuality.Outcome.VIDEO -> {
                    ladder.remember?.let { r ->
                        if (!r.contentEquals(prefs.liveDetailData)) prefs.liveDetailData = r
                        addLog("Live view: using [${VideoQuality.hex(r)}] (${VideoQuality.detailName(r)}); remembered for next time")
                    } ?: addLog("Live view: using [${VideoQuality.hex(data)}]$name")
                }
                VideoQuality.Outcome.REFUSED -> if (next != null) addLog("Live view: [${VideoQuality.hex(data)}] refused; trying [${VideoQuality.hex(next)}]")
                VideoQuality.Outcome.NO_VIDEO -> if (next != null) {
                    addLog("Live view: no picture from [${VideoQuality.hex(data)}] in ${VideoQuality.NO_VIDEO_MS / 1000} s; " +
                        "closing [00] and trying [${VideoQuality.hex(next)}]")
                    ladderClosing = true
                    try {
                        runCatching { request("5720", prefs.previewAction, VideoQuality.CLOSE, 2_000) }
                        preview = Preview.OPENING
                        liveDebounce.closedNow(SystemClock.elapsedRealtime())
                        changed()
                        Thread.sleep(LIVE_DEBOUNCE_MS)
                    } finally {
                        ladderClosing = false
                    }
                    if (!keepPreview || link == null) return null
                    q5710.clear()
                    link?.live?.reset()
                    ackPicker.restart()
                    videoFrames = 0
                } else addLog("Live view: no picture yet from [${VideoQuality.hex(data)}], the last setting; leaving it open")
                VideoQuality.Outcome.BUSY, VideoQuality.Outcome.STOPPED -> {}
            }
            if (next == null) return msg
            data = next
        }
    }

    /** 4.1.1: waits until [VideoQuality.NO_VIDEO_MS] after [acceptedAt] for the first picture of this open. */
    private fun waitForPicture(acceptedAt: Long, jpeg0: Long): VideoQuality.Outcome {
        val end = acceptedAt + VideoQuality.NO_VIDEO_MS
        while (true) {
            if (videoFrames > 0 || jpegFrames > jpeg0) return VideoQuality.Outcome.VIDEO
            if (!keepPreview || link == null) return VideoQuality.Outcome.STOPPED
            if (SystemClock.elapsedRealtime() >= end) return VideoQuality.Outcome.NO_VIDEO
            Thread.sleep(50)
        }
    }

    /**
     * After an accepted open: the glasses push 5710 (01 on, 02 busy). Busy right after a touch means
     * the mic had them: wait up to 4 s for 00/01 and open once more. A pull the test found useful is sent.
     * 4.1.1: [data] is the open data in use; true when the glasses stayed busy.
     */
    private fun afterOpen(q: LinkedBlockingQueue<Xk.Frame>, data: ByteArray): Boolean {
        var stillBusy = false
        val st = awaitPush("5710", q, 2_000)?.data?.firstOrNull()?.toInt()
        if (st == 2) {
            addLog("Live view: the glasses are busy (5710 = 02); waiting for them")
            val end = SystemClock.elapsedRealtime() + 4_000
            var v: Int? = 2
            while (v == 2 && SystemClock.elapsedRealtime() < end) {
                v = awaitPush("5710", q, maxOf(1L, end - SystemClock.elapsedRealtime()))?.data?.firstOrNull()?.toInt()
            }
            if (v == 0 || v == 1) {
                addLog("Live view: 5710 = %02X, opening once more".format(v))
                val via = openedWith
                val r = if (via != null) request(probeNode(via), probeAction(via), byteArrayOf(1), 4_000)
                else request("5720", prefs.previewAction, data, 4_000)
                if ((r?.errCode ?: 0) == 0) preview = Preview.ON
            } else stillBusy = true
        }
        prefs.livePull?.let { name ->
            PULL_TRIES.firstOrNull { pullName(it) == name }?.let { t ->
                request(t.first, t.second, t.third, 1_500)?.let { addLog("Live view: ${pullName(t)} → ${describeReply(it)}") }
            }
        }
        changed()
        return stillBusy
    }

    private fun openPreviewInner(data: ByteArray): String? {
        // 3.1: a command the live view probe found working on these glasses goes first.
        val learned = prefs.livePath
        if (learned != null && learned in PROBE_PATHS && !learned.startsWith("5720/")) return openVia(learned)
        openedWith = null
        var action = prefs.previewAction
        var r = request("5720", action, data, 4_000)
        if (r?.errCode in setOf(3, 4, 6)) {
            action = if (action == Xk.ACTION_EXECUTE) Xk.ACTION_WRITE else Xk.ACTION_EXECUTE
            addLog("Live view: trying action $action")
            r = request("5720", action, data, 4_000)
        }
        val code = r?.errCode
        preview = when (code) {
            null, 0 -> Preview.ON
            2 -> Preview.BUSY
            3, 4, 6 -> Preview.UNSUPPORTED
            else -> Preview.OFF
        }
        if (preview == Preview.ON && r != null) prefs.previewAction = action
        request("5711", Xk.ACTION_EXECUTE, byteArrayOf(0), 1_500)?.let { addLog("Live view state ${hex(it.data)}") }
        changed()
        return when (preview) {
            Preview.ON -> null
            Preview.BUSY -> "The glasses are busy (the mic or a call is using them). Stop that, then try again."
            Preview.UNSUPPORTED -> "These glasses didn't accept the live view command."
            else -> "The glasses said no (${Xk.errorText(code ?: 1)})."
        }
    }

    /**
     * Always close the live view when leaving it, or the glasses keep flooding the link. 3.5: the close
     * goes out [LIVE_DEBOUNCE_MS] later, unless an open comes first (a screen rebuild, the live view
     * test handing back); [immediate] closes at once (the mic or the snapshot view needs the camera).
     */
    fun closePreview(immediate: Boolean = false) {
        keepPreview = false
        openToken++
        val my = ++closeToken
        if (immediate) { io.execute { closePreviewNow() }; return }
        val delay = liveDebounce.close(SystemClock.elapsedRealtime())
        watchdog.schedule({
            if (my == closeToken && liveDebounce.closeDue(SystemClock.elapsedRealtime())) io.execute { if (!keepPreview) closePreviewNow() }
        }, delay, TimeUnit.MILLISECONDS)
    }

    private fun closePreviewNow() {
        if (!probing && !micStreaming) stopSniff()
        ackPicker.restart()
        openUsed = null
        if (preview == Preview.OFF) return
        liveDebounce.closedNow(SystemClock.elapsedRealtime())
        preview = Preview.OFF
        val via = openedWith
        openedWith = null
        if (via != null) {
            if (link != null) runCatching { request(probeNode(via), probeAction(via), byteArrayOf(0), 2_000) }
        } else if (link != null) runCatching { request("5720", prefs.previewAction, byteArrayOf(0), 2_000) }
        changed()
    }

    /** Opens the live view with a command the probe learned (node and action, data [01]). */
    private fun openVia(path: String): String? {
        openedWith = path
        addLog("Live view: opening with $path (found by the live view test)")
        val r = request(probeNode(path), probeAction(path), byteArrayOf(1), 4_000)
        val code = r?.errCode
        preview = when (code) {
            null, 0 -> Preview.ON
            2 -> Preview.BUSY
            3, 4, 6 -> Preview.UNSUPPORTED
            else -> Preview.OFF
        }
        if (preview != Preview.ON) openedWith = null
        changed()
        return when (preview) {
            Preview.ON -> null
            Preview.BUSY -> "The glasses are busy (the mic or a call is using them). Stop that, then try again."
            Preview.UNSUPPORTED -> "These glasses didn't accept the live view command."
            else -> "The glasses said no (${Xk.errorText(code ?: 1)})."
        }
    }

    // ---------------- higher quality probe (3.6) ----------------

    /** Counts pictures, bytes and the SPS size while "Try higher quality" listens to one setting (reader thread). */
    @Volatile private var qualityMeter: VideoQuality.Meter? = null
    /** True while "Try higher quality" runs. */
    @Volatile var qualityProbing = false; private set

    /** What [runQualityProbe] found: every setting's result, the best one (or null) and one sentence. */
    data class QualityProbe(val standard: VideoQuality.Result?, val results: List<VideoQuality.Result>, val best: VideoQuality.Result?,
                            val summary: String, val complete: Boolean)

    /**
     * 3.6 "Try higher quality", only when the person asks. With the live view closed, opens `5720` (the
     * saved action) with [VideoQuality.STANDARD] and then each of [VideoQuality.CANDIDATES], listens
     * [VideoQuality.LISTEN_MS] to each, reads the SPS size, pictures a second and kilobits a second,
     * and always closes the same node and action with `[00]`, waiting 1.5 s before the next open. 2410
     * and 2420 hold the translation languages and are never written. Nothing is reopened here: the
     * Live view screen opens the standard (or chosen) setting afterwards. [onLine] and [done] run on
     * the main thread.
     */
    fun runQualityProbe(onLine: ((String) -> Unit)?, done: (QualityProbe) -> Unit) {
        if (state != State.READY || recording || capturing || micStreaming || !busyFlag.compareAndSet(false, true)) {
            val why = when {
                state == State.IDLE || state == State.CONNECTING -> "Connect the glasses first."
                recording -> "The glasses are recording video. Stop that first."
                micStreaming -> "The glasses' mic is in use. Stop the voice question first."
                else -> "The glasses are busy. Try again in a moment."
            }
            main.post { done(QualityProbe(null, emptyList(), null, why, complete = false)) }
            return
        }
        probing = true
        qualityProbing = true
        keepPreview = false
        setBusy("Trying higher quality…")
        io.execute {
            fun say(s: String) {
                addLog("Quality: $s")
                onLine?.let { cb -> main.post { cb(s) } }
            }
            var standard: VideoQuality.Result? = null
            val results = mutableListOf<VideoQuality.Result>()
            var complete = false
            val action = prefs.previewAction
            try {
                if (preview != Preview.OFF) {
                    closePreviewNow()
                    Thread.sleep(LIVE_DEBOUNCE_MS)
                }
                say("Glasses ${model ?: "?"}, firmware ${firmware ?: "?"}; open 5720/$action with each setting for " +
                    "${VideoQuality.LISTEN_MS / 1000} s, then close [00]. 2410/2420 (languages) are not written.")
                for (data in listOf(VideoQuality.STANDARD) + VideoQuality.CANDIDATES) {
                    if (link == null) throw LinkException("Lost the connection to the glasses.")
                    link?.live?.reset()
                    val meter = VideoQuality.Meter()
                    preview = Preview.OPENING
                    changed()
                    var r: Xk.Frame? = null
                    var answered = false
                    val t0: Long
                    try {
                        qualityMeter = meter
                        r = request("5720", action, data, 3_000)
                        answered = r != null
                        t0 = SystemClock.elapsedRealtime()
                        val code = r?.errCode
                        if (answered && (code == null || code == 0)) {
                            val end = t0 + VideoQuality.LISTEN_MS
                            while (SystemClock.elapsedRealtime() < end && link != null) Thread.sleep(50)
                        }
                    } finally {
                        qualityMeter = null
                        // Always back to a known state: the same node and action, data [00].
                        if (link != null) {
                            val c = runCatching { request("5720", action, VideoQuality.CLOSE, 2_000) }.getOrNull()
                            if (c == null) say("  close [00] for [${VideoQuality.hex(data)}]: no answer")
                        }
                        preview = Preview.OFF
                        liveDebounce.closedNow(SystemClock.elapsedRealtime())
                        changed()
                    }
                    val listened = if (answered && (r?.errCode ?: 0) == 0) VideoQuality.LISTEN_MS else 0L
                    val res = meter.result(data, r?.errCode, answered, listened)
                    if (data.contentEquals(VideoQuality.STANDARD)) standard = res else results += res
                    say(VideoQuality.line(res, "5720", action))
                    Thread.sleep(LIVE_DEBOUNCE_MS)
                }
                complete = true
            } catch (e: Exception) {
                say("Stopped early: ${e.message}")
            } finally {
                qualityMeter = null
                preview = Preview.OFF
                openedWith = null
                qualityProbing = false
                probing = false
                busyFlag.set(false)
                setReady()
            }
            val best = if (complete) VideoQuality.best(standard, results) else null
            // 4.1.1: the first setting of the chosen ladder that sent pictures becomes the one the live view opens
            // with. 4.1.2: the line also weighs Smooth against Detail by fps × bits a picture.
            val detailFirst = prefs.liveDetailFirst
            val summary = if (complete) VideoQuality.summary(standard, results) + " " + VideoQuality.detailSummary(standard, results, detailFirst)
                else "The test didn't finish, so nothing was changed. The live view is closed; open it again."
            say(summary)
            if (complete) {
                prefs.liveQualityData = best?.data
                prefs.liveQualitySize = best?.size
                if (best == null) prefs.liveQualityHigh = false
                VideoQuality.detailFromProbe(standard, results, detailFirst)?.let { d ->
                    prefs.liveDetailData = d
                    addLog("Quality: live view will open with [${VideoQuality.hex(d)}] (${VideoQuality.detailName(d)})")
                }
                prefs.liveQualityReport = summary
                prefs.liveQualityAt = System.currentTimeMillis()
            }
            val out = QualityProbe(standard, results.toList(), best, summary, complete)
            main.post { done(out) }
        }
    }

    // ---------------- 3.8 "Find full-size photos" ----------------

    /** Media that arrived while one probe request was open: frames, bytes, elements, and any photo slices. */
    private class ProbeMeter {
        var frames = 0; private set
        var bytes = 0L; private set
        var largest = 0; private set
        var elements = 0; private set
        private val jpeg = java.io.ByteArrayOutputStream()

        @Synchronized fun frame(n: Int) { frames++; bytes += n; if (n > largest) largest = n }

        /** A whole element: a photo-type one is `[00][length LE4][JPEG slice]`; its slice is kept (at most 2 MB). */
        @Synchronized fun element(type: Int, e: ByteArray) {
            elements++
            if (type == Xk.MEDIA_PHOTO && e.size > 5 && jpeg.size() < PROBE_MAX_BYTES) jpeg.write(e, 5, e.size - 5)
        }

        @Synchronized fun jpegBytes(): ByteArray = jpeg.toByteArray()

        @Synchronized fun total(): Long = bytes
    }

    @Volatile private var fullResMeter: ProbeMeter? = null
    @Volatile private var fullResProbing = false
    private val fullResUnsolicited = java.util.concurrent.ConcurrentLinkedQueue<String>()

    /** What [runFullResProbe] found: the summary line, every line it logged, and whether it ran to the end. */
    data class FullResProbe(val summary: String, val log: List<String>, val complete: Boolean)

    /** One probe request's outcome. [photo]/[photoBytes] describe a JPEG it brought, if any. */
    private class ProbeReply(val key: String, val sent: Boolean, val reply: Xk.Frame?, val media: FullRes.Media,
                             val photo: JpegInfo.Info?, val photoBytes: Long) {
        val answered get() = reply != null
        val errCode get() = reply?.errCode
        fun line() = FullRes.nodeLine(key, reply?.replyType, reply?.errCode, reply?.json(), reply?.data?.size ?: 0, photo, photoBytes)
    }

    /**
     * 3.8 "Find full-size photos" (docs/FULL-RES-PLAN.md section 2), only when the person taps it in
     * Diagnostics. Takes one photo the normal way, asks once for a part past its last one (7300 action 2
     * [N+1]) before its 7500, reads 5713/5712 before and after, reads 7200/7310/7600 with no data and
     * with [00], then tries the indexes the plan allows, while looking for the glasses on Wi-Fi. Every
     * request passes [FullRes.allowed] first: 7400 (delete), the OTA nodes and 9000/9001 are never sent.
     * After any media burst 7500 goes out. [onLine] and [done] run on the main thread.
     */
    fun runFullResProbe(onLine: ((String) -> Unit)?, wifi: Boolean, done: (FullResProbe) -> Unit) {
        if (state != State.READY || recording || capturing || micStreaming || assembler != null || pendingAnnounce != null ||
            probing || !busyFlag.compareAndSet(false, true)) {
            val why = when {
                state == State.IDLE || state == State.CONNECTING -> "Connect the glasses first."
                recording -> "The glasses are recording video. Stop that first."
                micStreaming -> "The glasses' mic is in use. Stop the voice question first."
                else -> "The glasses are busy (a photo is still coming). Try again in a moment."
            }
            main.post { done(FullResProbe(why, emptyList(), complete = false)) }
            return
        }
        probing = true
        fullResProbing = true
        val wantLive = keepPreview
        setBusy("Looking for full-size photos…")
        io.execute {
            val lines = mutableListOf<String>()
            fun say(s: String) {
                synchronized(lines) { lines += s }
                addLog("Full size: $s")
                onLine?.let { cb -> main.post { cb(s) } }
            }
            var complete = false
            var baseline: BtPhoto? = null
            val found = mutableListOf<FullRes.Found>()
            val nodeLines = mutableListOf<String>()
            var rose: Boolean? = null
            var q7320: LinkedBlockingQueue<Xk.Frame>? = null

            // A request that was in flight when the link dropped last time is skipped from now on.
            val before = prefs.fullResDropped
            val dropped = FullRes.droppedAfterStart(before, prefs.fullResCurrent)
            if (dropped != before) { prefs.fullResDropped = dropped; prefs.fullResCurrent = null }

            fun drainUnsolicited() { while (true) { val u = fullResUnsolicited.poll() ?: break; say("  $u") } }

            /** Sends one request under the plan's rules: 3 s for the answer, 3 s more listening, then restore. */
            fun ask(node: String, action: Int, data: ByteArray = ByteArray(0), restore: Boolean = true): ProbeReply {
                val key = FullRes.key(node, action, data)
                val none = FullRes.Media(0, 0, 0, 0, null, 0)
                if (!FullRes.allowed(node, action, data)) {
                    say("$key: not sent (outside the probe's safety list)")
                    return ProbeReply(key, false, null, none, null, 0)
                }
                if (key in dropped) {
                    say("$key: skipped (it dropped the link in an earlier run)")
                    return ProbeReply(key, false, null, none, null, 0)
                }
                if (link == null) throw LinkException("Lost the connection to the glasses.")
                val meter = ProbeMeter()
                prefs.fullResCurrent = key
                fullResMeter = meter
                var photo: JpegInfo.Info? = null
                var photoBytes = 0L
                val r: Xk.Frame?
                var announce: Xk.Frame? = null
                try {
                    r = request(node, action, data, PROBE_REPLY_MS)
                    val listenEnd = SystemClock.elapsedRealtime() + PROBE_LISTEN_MORE_MS
                    while (SystemClock.elapsedRealtime() < listenEnd && link != null) {
                        q7320?.poll()?.let { if (it !== linkDown) announce = it }
                        Thread.sleep(50)
                    }
                    // Stray media with no 7320: collect for at most 20 s or 2 MB while it keeps coming.
                    if (announce == null && meter.frames > 0) {
                        val cap = SystemClock.elapsedRealtime() + PROBE_STRAY_MS
                        while (link != null && SystemClock.elapsedRealtime() < cap && meter.total() < PROBE_MAX_BYTES &&
                            SystemClock.elapsedRealtime() - lastMediaAt < 1_500) {
                            q7320?.poll()?.let { if (it !== linkDown) announce = it }
                            Thread.sleep(50)
                        }
                    }
                } finally {
                    fullResMeter = null
                    prefs.fullResCurrent = null
                }
                val stray = meter.jpegBytes()
                val strayInfo = if (stray.size > 4) JpegInfo.parse(stray) else null
                val media = FullRes.Media(meter.frames, meter.bytes, meter.largest, meter.elements, strayInfo, stray.size)
                say("$key → " + FullRes.replyText(r?.replyType, r?.errCode, r?.data ?: ByteArray(0), r?.json()) + "; " + media.text())
                drainUnsolicited()
                if (restore) {
                    val a = announce
                    if (a != null) {
                        say("  7320 after $key: " + hex(a.data.take(16).toByteArray()))
                        val count = Xk.elementCount(a)
                        if (count == null) release("unreadable 7320 during the full-size probe")
                        else runCatching { download(count, "P3_probe-${node}_", record = false) }
                            .onSuccess {
                                lastBtPhoto?.let { p ->
                                    photo = p.info; photoBytes = p.bytes.toLong()
                                    say("  saved it: " + JpegInfo.headline(p.info, photoBytes) + " (" + JpegInfo.details(p.info, p.pictures) + ")")
                                }
                            }
                            .onFailure { say("  couldn't fetch it: ${it.message}") }
                    } else if (meter.frames > 0) {
                        release("media arrived during the full-size probe")
                        if (stray.size > 4 && stray[0] == 0xFF.toByte() && stray[1] == 0xD8.toByte()) {
                            photo = strayInfo; photoBytes = stray.size.toLong()
                            runCatching { saveJpeg(stray, "P3_probe-${node}_") }
                            say("  a JPEG came with it: " + JpegInfo.headline(strayInfo, photoBytes) + " (saved as P3_probe-$node)")
                        }
                    }
                    // 1.5 s of quiet before the next request.
                    val quietCap = SystemClock.elapsedRealtime() + 6_000
                    while (link != null && SystemClock.elapsedRealtime() - lastMediaAt < 1_500 && SystemClock.elapsedRealtime() < quietCap) Thread.sleep(50)
                }
                if (photoBytes > 0) found += FullRes.Found(key, photo, photoBytes)
                return ProbeReply(key, true, r, media, photo, photoBytes)
            }

            var finder: WifiFinder? = null
            try {
                say("Takes one photo and asks the glasses about stored photos. Deletes nothing.")
                if (dropped.isNotEmpty()) say("Skipped because they dropped the link before: ${dropped.joinToString(", ")}")
                if (preview != Preview.OFF) {
                    closePreviewNow()
                    Thread.sleep(LIVE_DEBOUNCE_MS)
                }
                // 1. Baseline
                say("1. Baseline. Glasses ${model ?: "?"}, firmware ${firmware ?: "?"}")
                say("7110 flags (at sign-in): ${flags7110 ?: "not answered"}")
                say("1001 preview fields: " + (previewInfo.takeIf { it.isNotEmpty() }?.entries?.joinToString(", ") { "${it.key}=${it.value}" } ?: "none"))
                val count1 = ask("5713", Xk.ACTION_READ)
                val mem1 = ask("5712", Xk.ACTION_READ)
                val photos1 = FullRes.jsonNumber(count1.reply?.json(), "photo_num")
                val remain1 = FullRes.jsonNumber(mem1.reply?.json(), "remain_memory")

                // 2. Baseline photo, the normal way, with one 7300 [N+1] before its 7500.
                say("2. Baseline photo (57B0)")
                if (!FullRes.allowed("57B0", Xk.ACTION_EXECUTE)) throw IllegalStateException("57B0 refused by the safety list")
                capturing = true
                quietCapture = true
                val q = expectPush("7320")
                q7320 = q
                val r = request("57B0", Xk.ACTION_EXECUTE, ByteArray(0), 4_000)
                r?.errCode?.takeIf { it != 0 }?.let { throw LinkException("the camera said ${Xk.errorText(it)}") }
                val ann = awaitPush("7320", q, 12_000) ?: throw LinkException("the glasses didn't report a new photo.")
                say("7320 raw: " + hex(ann.payload.take(32).toByteArray()) + " (data " + hex(ann.data) + ")")
                val count = Xk.elementCount(ann) ?: run { release("bad part count"); throw LinkException("unreadable 7320") }
                download(count, beforeRelease = {
                    val extra = FullRes.extraPartIndex(count)
                    if (extra != null) {
                        val x = ask("7300", Xk.ACTION_WRITE, extra, restore = false)
                        nodeLines += x.line() + if (x.media.any) " (" + x.media.text() + ")" else ""
                    }
                })
                baseline = lastBtPhoto
                capturing = false
                baseline?.let { b ->
                    say("Baseline: " + JpegInfo.headline(b.info, b.bytes.toLong()) + " (" + JpegInfo.details(b.info, b.pictures) + ")")
                    say("Parts (type/size): ${b.parts}")
                }

                // 3. Did the glasses keep it?
                say("3. Counts after the photo")
                val count2 = ask("5713", Xk.ACTION_READ)
                val mem2 = ask("5712", Xk.ACTION_READ)
                val photos2 = FullRes.jsonNumber(count2.reply?.json(), "photo_num")
                val remain2 = FullRes.jsonNumber(mem2.reply?.json(), "remain_memory")
                rose = FullRes.rose(photos1, photos2)
                say("photo_num ${photos1 ?: "?"} → ${photos2 ?: "?"}; remain_memory ${remain1 ?: "?"} → ${remain2 ?: "?"}")

                // 4. Read pass (and the Wi-Fi look while 4 and 5 run)
                if (wifi) finder = WifiFinder(app).also { it.start(wifiTokens()) }
                say("4. Read pass (action 1)" + if (wifi) "; looking for the glasses on Wi-Fi meanwhile" else "")
                val reads = mutableMapOf<String, MutableList<FullRes.ReadOutcome>>()
                for (node in FullRes.READ_PASS) {
                    for (d in listOf(ByteArray(0), byteArrayOf(0))) {
                        val x = ask(node, Xk.ACTION_READ, d)
                        if (x.sent) reads.getOrPut(node) { mutableListOf() } += FullRes.ReadOutcome(x.answered, x.errCode)
                        nodeLines += x.line()
                    }
                }

                // 5. Index pass, only where the plan allows it
                say("5. Index pass (action 2)")
                for (node in FullRes.READ_PASS) {
                    val tries = FullRes.indexTries(node, reads[node].orEmpty(), photos2?.toInt())
                    if (tries.isEmpty()) { say("$node: no index tries (" + (if (reads[node].orEmpty().any { it.errCode == FullRes.ERR_INVALID_URN }) "INVALID_URN" else "not answered") + ")"); continue }
                    for (d in tries) nodeLines += ask(node, Xk.ACTION_WRITE, d).line()
                }

                // 6. Wi-Fi
                finder?.let { f ->
                    val res = f.finish(3_000)
                    finder = null
                    res.lines.forEach { say("Wi-Fi: $it") }
                }

                // 7. Final
                say("7. Final")
                ask("7500", Xk.ACTION_EXECUTE)
                ask("5713", Xk.ACTION_READ)
                complete = true
            } catch (e: Exception) {
                say("Stopped early: ${e.message}")
            } finally {
                finder?.let { f -> runCatching { f.finish(1_000) } }
                q7320?.let { pushWaiters.remove("7320", it) }
                fullResMeter = null
                capturing = false
                quietCapture = false
                fullResProbing = false
                fullResUnsolicited.clear()
                probing = false
                busyFlag.set(false)
                setReady()
                fetchPendingAnnounce()
                if (wantLive && link != null) runCatching { keepPreview = true; openPreviewNow() }
            }
            say("Per request:")
            nodeLines.forEach { say("  $it") }
            val b = baseline
            val summary = FullRes.summary(b?.info, b?.bytes?.toLong() ?: 0L, found.toList(), rose, complete)
            say(summary)
            prefs.fullResReport = summary
            val out = FullResProbe(summary, synchronized(lines) { lines.toList() }, complete)
            main.post { done(out) }
        }
    }

    // ---------------- 3.9: wake the glasses' Wi-Fi ----------------

    /**
     * Asks the glasses, with read-only requests (action 1, no data) on [WifiWake.nodes] only, whether
     * anything switches their Wi-Fi on. Every request passes [FullRes.allowed] and skips any that dropped
     * the link in an earlier full-size probe. Refused while live view, a photo, a recording, the mic or a
     * test is running. Media that arrives anyway is closed with 7500. [done] gets the log lines, on the
     * main thread.
     */
    fun askWifiWake(done: (List<String>) -> Unit) {
        val nodes = WifiWake.nodes()
        if (nodes.isEmpty()) { main.post { done(listOf(WifiWake.intro(nodes))) }; return }
        val why = when {
            state == State.IDLE || state == State.CONNECTING -> "The glasses aren't connected over Bluetooth, so nothing was asked."
            preview == Preview.OPENING || preview == Preview.ON || preview == Preview.BUSY -> "Live view is open, so nothing was asked (close it to try the wake)."
            recording -> "The glasses are recording video, so nothing was asked."
            micStreaming -> "The glasses' mic is in use, so nothing was asked."
            capturing || assembler != null || pendingAnnounce != null || probing -> "The glasses are busy with a photo or a test, so nothing was asked."
            !busyFlag.compareAndSet(false, true) -> "The glasses are busy, so nothing was asked."
            else -> null
        }
        if (why != null) { main.post { done(listOf(why)) }; return }
        setBusy("Asking the glasses about Wi-Fi…")
        io.execute {
            val out = mutableListOf(WifiWake.intro(nodes))
            val dropped = prefs.fullResDropped
            val mediaBefore = lastMediaAt
            try {
                for (node in nodes) {
                    val key = FullRes.key(node, Xk.ACTION_READ, ByteArray(0))
                    if (!FullRes.allowed(node, Xk.ACTION_READ)) { out += "$key: not sent (outside the safety list)"; continue }
                    if (key in dropped) { out += "$key: skipped (it dropped the link in an earlier run)"; continue }
                    if (link == null) throw LinkException("Lost the connection to the glasses.")
                    val r = request(node, Xk.ACTION_READ, ByteArray(0), 1_500)
                    out += "$key → " + FullRes.replyText(r?.replyType, r?.errCode, r?.data ?: ByteArray(0), r?.json())
                    Thread.sleep(300)
                }
                Thread.sleep(700)
                if (lastMediaAt != mediaBefore) { release("media arrived during the Wi-Fi wake"); out += "Media arrived, so the transfer was closed (7500)." }
            } catch (e: Exception) {
                out += "Stopped: ${e.message}"
            } finally {
                busyFlag.set(false)
                setReady()
                fetchPendingAnnounce()
            }
            out.forEach { addLog("Wi-Fi wake: $it") }
            main.post { done(out) }
        }
    }

    // ---------------- live view probe (3.1) ----------------

    /** Result of [runLiveProbe]: the command that produced video, or null, and every line it logged. */
    data class LiveProbe(val path: String?, val summary: String, val log: List<String>, val complete: Boolean, val keptOpen: Boolean = false)

    private fun describeReply(f: Xk.Frame?): String {
        if (f == null) return "no answer"
        val type = f.replyType
        val base = "type 0x%02X, %d byte(s)".format(type and 0xFF, f.data.size)
        return when {
            type == Xk.FMT_ERRCODE && f.data.isNotEmpty() ->
                "$base, status 0x%02X (%s)".format(f.data[0].toInt() and 0xFF, Xk.errorText(f.data[0].toInt() and 0xFF))
            type == Xk.FMT_JSON -> "$base, JSON " + (f.json()?.take(160) ?: "?")
            f.data.isNotEmpty() -> "$base, data " + hex(f.data.take(16).toByteArray())
            else -> base
        }
    }

    /**
     * Learns how (and whether) these glasses send live video over Bluetooth: reads the preview info
     * (1001 preview_*, 57A0, 2410, 2420), then tries each open command in turn. 3.3: a refused command
     * is skipped at once; after an accepted one it waits for the 5710 push (busy → waits and opens once
     * more), listens 10 s when the glasses say the preview is on (5 s otherwise) with the receive
     * sniffer on, then tries requests that might pull frames ([PULL_TRIES]) and, when [wifi] is
     * allowed, looks for the glasses on Wi-Fi. Touches on the glasses are ignored meanwhile. The working
     * command is saved for next time, or "none". [onLine] and [done] run on the main thread.
     */
    fun runLiveProbe(onLine: ((String) -> Unit)?, wifi: Boolean = false, keepOpen: Boolean = false, done: (LiveProbe) -> Unit) {
        if (state != State.READY || recording || capturing || !busyFlag.compareAndSet(false, true)) {
            val why = when {
                state == State.IDLE || state == State.CONNECTING -> "Connect the glasses first."
                recording -> "The glasses are recording video. Stop that first."
                else -> "The glasses are busy. Try again in a moment."
            }
            main.post { done(LiveProbe(null, why, emptyList(), complete = false)) }
            return
        }
        probing = true
        setBusy("Testing live view…")
        io.execute {
            val lines = mutableListOf<String>()
            fun say(s: String) {
                synchronized(lines) { lines += s }
                addLog("Live test: $s")
                onLine?.let { cb -> main.post { cb(s) } }
            }
            var found: String? = null
            var foundPull: String? = null
            var complete = false
            var anyMedia = false
            var wifiTried = false
            var kept = false
            try {
                if (preview != Preview.OFF) {
                    closePreviewNow()
                    // 3.5: the first test command goes out no sooner than 1.5 s after that close.
                    Thread.sleep(LIVE_DEBOUNCE_MS)
                }
                startSniff("live view test")
                say("Phone model ${Build.MANUFACTURER} ${Build.MODEL}; glasses ${model ?: "?"}, firmware ${firmware ?: "?"}")
                say("1001 preview fields at sign-in: " +
                    (previewInfo.takeIf { it.isNotEmpty() }?.entries?.joinToString(", ") { "${it.key}=${it.value}" } ?: "none"))
                val info = request("1001", Xk.ACTION_READ, ByteArray(0), 1_500)
                info?.let { applyInfo(it) }
                say("1001 read again: " + if (info == null) "no answer (it usually answers once per session)" else
                    describeReply(info).take(80) + if (previewInfo.isNotEmpty()) " → " + previewInfo.entries.joinToString(", ") { "${it.key}=${it.value}" } else "")
                for (node in listOf("57A0", "2410", "2420")) {
                    if (link == null) throw LinkException("Lost the connection to the glasses.")
                    val r = request(node, Xk.ACTION_READ, ByteArray(0), 1_500)
                    if (node == "57A0" && r != null && r.replyType == Xk.FMT_BIN && r.data.isNotEmpty()) previewState57A0 = r.data[0].toInt() and 0xFF
                    say("$node read: ${describeReply(r)}")
                }
                for (path in PROBE_PATHS) {
                    if (link == null) throw LinkException("Lost the connection to the glasses.")
                    val node = probeNode(path)
                    val action = probeAction(path)
                    preview = Preview.OPENING
                    changed()
                    val q5710 = expectPush("5710")
                    try {
                        var w = RxWindow()
                        var r = request(node, action, byteArrayOf(1), 3_000)
                        say("$path open [01]: ${describeReply(r)}")
                        val code = r?.errCode
                        if (code != null && code != 0 && code != 2) {
                            say("  refused, not listening")
                            preview = Preview.OFF
                            changed()
                            continue
                        }
                        // What the glasses say about the preview: 01 on, 02 busy (the mic had them), 00 off.
                        var st = awaitPush("5710", q5710, 2_500)?.data?.firstOrNull()?.toInt()
                        say("  5710 after open: " + (st?.let { "%02X".format(it) } ?: "no push"))
                        if (st == 2 || code == 2) {
                            say("  busy: waiting up to 4 s for the glasses, then opening once more")
                            val end = SystemClock.elapsedRealtime() + 4_000
                            while (st == 2 && SystemClock.elapsedRealtime() < end) {
                                st = awaitPush("5710", q5710, maxOf(1L, end - SystemClock.elapsedRealtime()))?.data?.firstOrNull()?.toInt() ?: st
                            }
                            r = request(node, action, byteArrayOf(1), 3_000)
                            say("  $path open again [01]: ${describeReply(r)}")
                            st = awaitPush("5710", q5710, 2_500)?.data?.firstOrNull()?.toInt() ?: st
                            say("  5710 after the second open: " + (st?.let { "%02X".format(it) } ?: "no push"))
                        }
                        // Wi-Fi: the preview might go over the glasses' own access point or Wi-Fi Direct.
                        val finder = if (wifi && !wifiTried) { wifiTried = true; WifiFinder(app).also { it.start(wifiTokens()) } } else null
                        val listen = if (st == 1) PROBE_LISTEN_ON_MS else PROBE_LISTEN_MS
                        val heardFrom = SystemClock.elapsedRealtime()
                        val end = heardFrom + listen
                        while (SystemClock.elapsedRealtime() < end && w.pictures < 3 && link != null) Thread.sleep(100)
                        // 3.4: the real time listened (it stops at 3 pictures), so the rate in the log is true.
                        say("  heard for %.1f s (of %d): %s".format(Locale.US, (SystemClock.elapsedRealtime() - heardFrom) / 1000.0, listen / 1000, w.text()))
                        if (w.media > 0) anyMedia = true
                        if (w.pictures >= 3) { found = path; break }
                        // Maybe the preview is fetched like photos are: ask, then listen.
                        if (w.media == 0L) {
                            for (t in PULL_TRIES) {
                                if (link == null) break
                                w = RxWindow()
                                val pr = request(t.first, t.second, t.third, 1_500)
                                val listenEnd = SystemClock.elapsedRealtime() + 1_500
                                while (SystemClock.elapsedRealtime() < listenEnd && w.pictures < 3 && link != null) Thread.sleep(100)
                                say("  pull ${pullName(t)}: ${describeReply(pr)}; ${w.text()}")
                                if (t.first == "7300") release("live view test asked for a photo part")
                                if (w.media > 0) anyMedia = true
                                if (w.pictures >= 2) { foundPull = pullName(t); break }
                            }
                            if (foundPull != null) { found = path; say("  frames came after ${foundPull}") }
                        }
                        if (finder != null) {
                            val res = finder.finish(3_000)
                            wifiFound = res.matches
                            res.lines.forEach { say("  Wi-Fi: $it") }
                        }
                        if (link != null && !(keepOpen && found != null)) {
                            val st57 = request("57A0", Xk.ACTION_READ, ByteArray(0), 1_000)
                            if (st57 != null) say("  57A0 while open: ${describeReply(st57)}")
                            val c = runCatching { request(node, action, byteArrayOf(0), 2_000) }.getOrNull()
                            say("  close [00]: ${describeReply(c)}")
                        }
                    } finally {
                        pushWaiters.remove("5710", q5710)
                    }
                    if (keepOpen && found != null) break
                    preview = Preview.OFF
                    changed()
                    Thread.sleep(400)
                    if (found != null) break
                }
                complete = true
            } catch (e: Exception) {
                say("Stopped early: ${e.message}")
            } finally {
                val f = found
                // 3.5: from the Live view screen, video that works stays open: no close and reopen.
                if (keepOpen && f != null && link != null) {
                    kept = true
                    preview = Preview.ON
                    keepPreview = true
                    openedWith = if (f.startsWith("5720/")) null else f
                    if (openedWith == null) openUsed = VideoQuality.STANDARD // the live test opens with [01]
                    addLog("Live test: video found with $f; kept open for the Live view screen")
                } else {
                    preview = Preview.OFF
                    openedWith = null
                    stopSniff()
                }
                probing = false
                busyFlag.set(false)
                setReady()
            }
            val wifiNote = wifiFound.takeIf { it.isNotEmpty() }?.let { " On Wi-Fi the glasses show up as ${it.joinToString(", ")}; the app doesn't connect to that yet." } ?: ""
            val summary = when {
                found != null -> "Live video works with command $found" + (foundPull?.let { " (frames follow $it)" } ?: "") + ". The app will use it from now on."
                !complete -> "The test didn't finish, so nothing was changed. Try again with the glasses connected."
                anyMedia -> "The glasses sent some media data but no video the phone could show. Snapshot view will be used." + wifiNote
                else -> "The glasses sent no video over Bluetooth. Snapshot view will be used instead." + wifiNote
            }
            say(summary)
            if (complete) {
                found?.takeIf { it.startsWith("5720/") }?.let { prefs.previewAction = probeAction(it) }
                prefs.livePath = found ?: LIVE_NONE
                prefs.livePull = foundPull
                prefs.liveProbeSummary = summary
                prefs.liveProbeAt = System.currentTimeMillis()
                prefs.liveProbeVersion = PROBE_VERSION
            }
            val result = LiveProbe(found, summary, synchronized(lines) { lines.toList() }, complete, kept)
            main.post { done(result) }
        }
    }

    /** Names the glasses might use on Wi-Fi: their Bluetooth name, model, last 4 hex of the address, brand words. */
    private fun wifiTokens(): List<String> = WifiFinder.tokens(deviceName ?: prefs.glassesName, model, prefs.glassesAddress)

    private fun onPreviewState(v: Int) {
        when (v) {
            // 4.1.1: the open is stepping down the detail ladder and closed one setting itself.
            0 -> if (ladderClosing) {
                addLog("Live view: 5710 = 00 while trying settings (the app's own close)")
            } else if (preview == Preview.ON && mayReopen()) {
                // 3.4: the glasses closed the preview by themselves while Live view is on screen.
                reopenedAt = SystemClock.elapsedRealtime()
                preview = Preview.OPENING
                ackPicker.restart()
                link?.live?.reset()
                addLog("Live view: the glasses closed it (5710 = 00) while it's on screen; opening once more")
                io.execute { reopenAfterClose() }
            } else if (preview == Preview.ON || preview == Preview.OPENING) {
                preview = Preview.OFF
                main.post { previewStateSink?.invoke(false) }
            }
            1 -> preview = Preview.ON
            2 -> preview = Preview.BUSY
        }
        changed()
    }

    /** Once per closing: again only after video flowed for [REOPEN_AGAIN_MS] since the last reopen. */
    private fun mayReopen(): Boolean {
        if (!keepPreview || probing || capturing || link == null) return false
        val at = reopenedAt
        val now = SystemClock.elapsedRealtime()
        return at == 0L || (now - at > REOPEN_AGAIN_MS && lastLiveAt > at + REOPEN_AGAIN_MS / 2)
    }

    /** Sends the open again (5720 with the saved action, data [01], or the learned command). */
    private fun reopenAfterClose() {
        if (!keepPreview || link == null || preview != Preview.OPENING) return
        val via = openedWith
        val r = runCatching {
            if (via != null) request(probeNode(via), probeAction(via), byteArrayOf(1), 4_000)
            else request("5720", prefs.previewAction, openData(), 4_000)
        }.getOrNull()
        val code = r?.errCode
        if ((code == null || code == 0) && keepPreview) {
            if (preview == Preview.OPENING) preview = Preview.ON
            addLog("Live view: reopened (${via ?: "5720/${prefs.previewAction}"})")
        } else {
            addLog("Live view: the glasses didn't reopen it (${code?.let { Xk.errorText(it) } ?: "closed meanwhile"})")
            if (preview != Preview.OFF) {
                preview = Preview.OFF
                main.post { previewStateSink?.invoke(false) }
            }
        }
        changed()
    }

    private fun setPreviewOff() {
        if (!probing && !micStreaming) stopSniff()
        if (preview == Preview.OFF) return
        preview = Preview.OFF
        main.post { previewStateSink?.invoke(false) }
    }

    /** The mic link (SCO) is about to start: the glasses can't stream video at the same time. */
    fun micWillStart() {
        keepPreview = false
        if (preview == Preview.OFF && !liveDebounce.closePending) return
        addLog("Closing live view: the mic is starting")
        // 3.5: the close really goes out now (3.4 marked it off first, so no close was sent).
        if (preview != Preview.OFF) main.post { previewStateSink?.invoke(false) }
        closePreview(immediate = true)
    }

    // ---------------- the glasses' own mic over the data link (3.5) ----------------

    /** True while the glasses' mic stream (node 5750) is on. */
    @Volatile var micStreaming = false; private set
    /** Where the Opus packets were found ("4A type-3 elements"…), once they were. */
    @Volatile var micSource: String? = null; private set
    @Volatile var micPackets = 0L; private set
    @Volatile private var micSink: ((ByteArray) -> Unit)? = null
    private val micFramers = ConcurrentHashMap<String, OpusFramer>()

    /** Plain lines on what the mic stream carried, for Test voice. */
    fun micStreamReport(): String = "Opus packets: $micPackets" + (micSource?.let { " from $it" } ?: "") +
        if (micFramers.isEmpty()) "; no candidate data arrived" else "; looked in " + micFramers.entries.joinToString(", ") {
            "${it.key} (${it.value.packets} packets, ${it.value.skipped} B skipped)"
        }

    /**
     * Starts the glasses' mic stream: `5750` action 3 `[01]` (PROTOCOL-NOTES 4.1). Where the Opus
     * packets travel isn't known yet, so every frame or element that isn't a photo, video or a known
     * reply is searched for `[28][40 bytes]` packets; the first place where they line up is used and
     * logged. [onPacket] gets each 40-byte packet on the reader thread (must not block). [done] (main
     * thread) gets null when the glasses accepted, or why not.
     */
    fun startMicStream(onPacket: (ByteArray) -> Unit, done: (String?) -> Unit) {
        if (state != State.READY) { main.post { done("the glasses aren't connected or are busy") }; return }
        audioBlocker()?.let { why -> main.post { done(why) }; return }
        micWillStart()
        micSink = onPacket
        micFramers.clear()
        micSource = null
        micPackets = 0
        micStreaming = true
        micStartAt = SystemClock.elapsedRealtime()
        link?.parser?.onSkipRun = { run -> micBytes("unframed bytes", run) }
        startSniff("glasses mic stream")
        io.execute {
            voiceButton.appCommand(SystemClock.elapsedRealtime())
            val r = runCatching { request("5750", Xk.ACTION_EXECUTE, byteArrayOf(1), 2_000) }.getOrNull()
            val code = r?.errCode
            val msg = when {
                r == null -> "the glasses didn't answer the mic stream command (5750)"
                code != null && code != 0 -> "the glasses refused the mic stream (${Xk.errorText(code)})"
                else -> null
            }
            if (msg != null) stopMicNow(sendStop = r != null) else addLog("Glasses mic stream: 5750 accepted; looking for Opus packets")
            main.post { done(msg) }
        }
    }

    // ---- 4.1: mic audio the glasses start by themselves ----
    @Volatile var unsolicitedMicFrames = 0L; private set

    /** 4.1.2 (T15): photo and media pushes (57B1, 7320, 0x4A) that came with no photo command from the app. */
    @Volatile var unaskedPhotoPushes = 0L; private set
    @Volatile private var lastUnaskedMediaAt = 0L
    @Volatile private var micStoppedAt = 0L
    /** 4.2.1: when the app's mic stream started (elapsedRealtime), for the 5760 and C107 lines. */
    @Volatile private var micStartAt = 0L
    private var lastUnsolicitedAt = 0L
    private val unsolicitedFramer = OpusFramer()
    /** The last unasked-for packets (about 2 s), so voice chat adopting the stream keeps its start. */
    private val unsolicitedRing = java.util.ArrayDeque<ByteArray>()

    private fun unsolicitedMic(payload: ByteArray) {
        unsolicitedMicFrames++
        val now = SystemClock.elapsedRealtime()
        // The tail of a stream the app itself just stopped is not the glasses starting one.
        if (now - micStoppedAt < APP_STOP_QUIET_MS) return
        val fresh = now - lastUnsolicitedAt > 3_000
        lastUnsolicitedAt = now
        val packets = unsolicitedFramer.feedRecords(payload)
        synchronized(unsolicitedRing) { packets.forEach { unsolicitedRing.addLast(it) }; while (unsolicitedRing.size > 100) unsolicitedRing.removeFirst() }
        if (fresh) {
            addLog("Glasses mic: the glasses are streaming their mic by themselves (head-1F audio, ${payload.size} B frames); offered to voice chat")
            recordHw("1F mic audio started by the glasses")
            onGlassesMic?.let { cb -> main.post { cb() } }
        }
    }

    /**
     * 4.1: takes over a mic stream the glasses started by themselves: the same packet path as
     * [startMicStream] without sending 5750 (it's already on). The packets of the last 2 s come first.
     * [stopMicStream] still sends `5750 [00]`. False when there's no such stream or the mic is in use.
     */
    fun adoptMicStream(onPacket: (ByteArray) -> Unit): Boolean {
        if (micStreaming || state != State.READY || SystemClock.elapsedRealtime() - lastUnsolicitedAt > 3_000) return false
        micSink = onPacket
        micFramers.clear()
        micSource = MIC_1F_SOURCE
        micPackets = 0
        micStreaming = true
        micStartAt = SystemClock.elapsedRealtime()
        val early = synchronized(unsolicitedRing) { unsolicitedRing.toList().also { unsolicitedRing.clear() } }
        micPackets += early.size
        early.forEach { runCatching { onPacket(it) } }
        addLog("Glasses mic stream: adopted the stream the glasses started (${early.size} packets kept from before)")
        return true
    }

    /** True for a couple of seconds after unasked-for mic audio arrived. */
    val glassesMicUnasked: Boolean get() = !micStreaming && SystemClock.elapsedRealtime() - lastUnsolicitedAt < 3_000

    /** Hardware test T13: read 7100 and log the whole 1001 JSON and 2B frames at the next sign-in. */
    @Volatile var rawSetupLog = false

    private fun redactMac(j: Map<*, *>): String = j.entries.joinToString(", ", "{", "}") { (k, v) ->
        "$k=" + if ((k as? String)?.contains("mac", ignoreCase = true) == true) "(hidden)" else v.toString()
    }

    // ---------------- 4.2: the full glasses test (docs/PROTOCOL-RESEARCH.md §4) ----------------

    /** Every control frame from the glasses (node, data), main thread, while the full test listens. */
    @Volatile var pushTap: ((String, ByteArray) -> Unit)? = null
    /** 2B frames seen since the app started, by command id (first payload byte). */
    val customCmdCounts = java.util.concurrent.ConcurrentHashMap<Int, Int>()

    /** One answer to a test request: whether any came, its error, data (hex) and JSON (MAC hidden). */
    data class TestReply(val node: String, val answered: Boolean, val error: String?, val hex: String?, val json: String?, val refused: Boolean = false) {
        fun line(): String = if (refused) "$node: refused by the app (not on the safe list)" else FullTest.readLine(node, answered, error, hex, json)
    }

    /**
     * Sends one request of the full glasses test, only when [SafeNodes.allowed] says so (reads from the safe
     * list; the 2420 and 5110/5120 writes only when [optedIn]). Anything else is refused here, before the link.
     */
    fun testRequest(node: String, action: Int, data: ByteArray, optedIn: Boolean, timeoutMs: Long = 2_000, done: (TestReply) -> Unit) {
        if (!SafeNodes.allowed(node, action, optedIn)) { addLog("Full test: $node action $action refused (not on the safe list)"); main.post { done(TestReply(node, false, null, null, null, refused = true)) }; return }
        if (state != State.READY && state != State.BUSY) { main.post { done(TestReply(node, false, "not connected", null, null)) }; return }
        io.execute {
            val f = runCatching { request(node, action, data, timeoutMs) }.getOrNull()
            val r = if (f == null) TestReply(node, false, null, null, null) else TestReply(
                node, true, f.errCode?.takeIf { it != 0 }?.let { Xk.errorText(it) }, hex(f.data.take(48).toByteArray()),
                Xk.jsonObject(f)?.let { redactMac(it) },
            )
            addLog("Full test: " + r.line())
            main.post { done(r) }
        }
    }

    /** 4.1: the glasses' own prompt language (2410 list, 2420 current), read only. */
    fun readPromptLanguage(done: (List<String>?, String?) -> Unit) {
        if (state != State.READY) { main.post { done(null, null) }; return }
        io.execute {
            val list = runCatching { request("2410", Xk.ACTION_READ, ByteArray(0), 1_500) }.getOrNull()?.let { f -> f.errCode?.let { null } ?: PromptLanguage.tags(f.data) }
            val cur = runCatching { request("2420", Xk.ACTION_READ, ByteArray(0), 1_500) }.getOrNull()?.let { f -> f.errCode?.let { null } ?: PromptLanguage.tags(f.data).firstOrNull() }
            addLog("Prompt language: the glasses offer ${list?.joinToString(", ") ?: "?"}; set to ${cur ?: "?"}")
            main.post { done(list, cur) }
        }
    }

    /**
     * 4.1: sets the glasses' own prompts to English with `2420` action 2 (a 6-byte NUL-padded tag,
     * HARDWARE-MAP §2.7), only when the glasses list "en" in `2410` and aren't English already.
     * [done] gets what happened.
     */
    fun setPromptLanguageEnglish(done: (String) -> Unit) {
        readPromptLanguage { list, cur ->
            when {
                list == null -> done("The glasses didn't answer the language list (2410), so nothing was changed.")
                !PromptLanguage.mayWrite(list, cur, "en") -> done(if (cur == "en") "The glasses' prompts are already English." else "The glasses don't list English (${list.joinToString()}), so nothing was changed.")
                else -> io.execute {
                    val r = runCatching { request("2420", Xk.ACTION_WRITE, PromptLanguage.payload("en"), 1_500) }.getOrNull()
                    val msg = when {
                        r == null -> "The glasses didn't answer the language change."
                        r.errCode != null && r.errCode != 0 -> "The glasses refused the language change (${Xk.errorText(r.errCode!!)})."
                        else -> "The glasses' prompts are set to English."
                    }
                    addLog("Prompt language: $msg")
                    main.post { done(msg) }
                }
            }
        }
    }

    /** Stops the glasses' mic stream (5750 [00]). Safe to call when it isn't on. */
    fun stopMicStream() {
        if (!micStreaming) return
        micSink = null
        io.execute { stopMicNow(sendStop = true) }
    }

    private fun stopMicNow(sendStop: Boolean) {
        if (!micStreaming) return
        micStreaming = false
        micStoppedAt = SystemClock.elapsedRealtime()
        micSink = null
        link?.parser?.onSkipRun = null
        if (!probing && preview == Preview.OFF) stopSniff()
        if (sendStop && link != null) {
            voiceButton.appCommand(SystemClock.elapsedRealtime())
            runCatching { request("5750", Xk.ACTION_EXECUTE, byteArrayOf(0), 2_000) }
        }
        addLog("Glasses mic stream stopped. " + micStreamReport())
    }

    /** Candidate mic bytes from [source] (reader thread). */
    private fun micBytes(source: String, b: ByteArray) {
        if (!micStreaming || b.isEmpty()) return
        val chosen = micSource
        if (chosen != null && chosen != source) return
        val fr = micFramers.getOrPut(source) { OpusFramer() }
        // 3.7: a head-0x1F frame is `02` + whole `[28][40 B]` records (3.6 log), split frame by frame.
        val packets = if (source == MIC_1F_SOURCE || (source.startsWith("head-") && MicRecords.looksLike(b))) fr.feedRecords(b) else fr.feed(b)
        if (packets.isEmpty()) return
        if (chosen == null) {
            if (!fr.locked) return
            micSource = source
            addLog("Glasses mic stream: Opus packets found in $source")
        }
        micPackets += packets.size
        val sink = micSink ?: return
        packets.forEach { runCatching { sink(it) } }
    }

    // ---------------- diagnostics ----------------

    /** Runs [block] on the link thread and waits for it, for the diagnostics checks. */
    fun <T> onLinkThread(timeoutMs: Long, block: () -> T): T = io.submit(Callable(block)).get(timeoutMs, TimeUnit.MILLISECONDS)

    /** Battery read round trip in ms, or null without an answer. Call through [onLinkThread]. */
    fun probeBattery(): Long? {
        if (link == null) return null
        val t0 = SystemClock.elapsedRealtime()
        return request("1003", Xk.ACTION_READ, ByteArray(0), 2_000)?.let { SystemClock.elapsedRealtime() - t0 }
    }

    // ---------------- small helpers ----------------

    private fun setBusy(text: String) { state = State.BUSY; busyText = text; lastError = null; lastMessage = null; changed() }
    private fun setReady() { busyText = null; state = if (link != null) State.READY else State.IDLE; changed() }

    fun clearMessages() { lastError = null; lastMessage = null; changed() }

    /** Settings › Privacy: empties the connection log and the list of link losses. */
    @Synchronized
    fun clearLog() {
        log.clear()
        synchronized(linkLosses) { linkLosses.clear() }
    }

    @Synchronized
    fun addLog(line: String) {
        log.addLast(logTime.format(Date()) + "  " + line)
        while (log.size > 400) log.removeFirst()
    }

    @Synchronized
    fun logLines(max: Int): List<String> = log.toList().takeLast(max)

    @Synchronized
    fun logText(): String = buildString {
        appendLine("P3 Companion glasses log")
        appendLine(appVersionLine())
        appendLine("Device: ${deviceName ?: prefs.glassesName ?: "-"}  Model: ${model ?: "-"}  Firmware: ${firmware ?: "-"}")
        log.forEach { appendLine(it) }
    }

    /** "App 3.7.0 (versionCode 10)", the second line of every shared log. */
    private fun appVersionLine(): String {
        val pi = runCatching { app.packageManager.getPackageInfo(app.packageName, 0) }.getOrNull()
        return "App ${pi?.versionName ?: "?"} (versionCode ${pi?.longVersionCode ?: "?"})"
    }

    companion object {
        /** A second reopen after the glasses close the preview needs this much video since the first. */
        private const val REOPEN_AGAIN_MS = 30_000L
        private val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private const val TOKEN_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        private const val ACTIVE_RETRY_MS = 3 * 60_000L
        private const val ELEMENT_RETRIES = 1
        private const val ELEMENT_IDLE_MS = 4_000L
        private const val ELEMENT_CAP_MS = 15_000L

        /** Live view open commands tried by the probe, in order: node/action, data [01] to open, [00] to close. */
        /**
         * 3.3 dropped 102A (it starts the glasses' own mic: a touch, then the live view closes) and 102C
         * (rejected the data). 5720/3 is the one the owner's E13C-5 accepts.
         */
        val PROBE_PATHS = listOf("5720/3", "5720/2", "5710/3", "5710/2")
        /** Bumped when the probe learns new tricks, so an old "none" result is tested again. */
        const val PROBE_VERSION = 3
        /** Saved when the probe found that no command makes the glasses send video. */
        const val LIVE_NONE = "none"
        /** Least time between sending 102E and the first setup read (validated harness: 150 ms spacing). */
        private const val BIND_SETTLE_MS = 300L
        /** A timed-out request id only marks a reply as late for this long. */
        private const val STALE_MS = 15_000L
        /** State nodes the glasses push by themselves (also when one of them answers a request). */
        /** 3.7: where the E13C-5 sends its mic (3.6 log). */
        const val MIC_1F_SOURCE = "head-1F frames"
        /** The frame head the glasses' mic audio travels on (3.6 log). */
        const val MIC_HEAD = 0x1F
        /** Mic audio this soon after the app stopped the stream is its tail, not a new stream. */
        const val APP_STOP_QUIET_MS = 6_000L
        /** 4.2.1: a C107 this soon after the app starts the mic stream is the glasses opening their mic, not a touch. */
        const val MIC_START_TOUCH_MS = 5_000L
        private val PUSH_NODES = setOf("5710", "5711", "57A0", "5750", "5790")
        /** 4.2: pushes the research lists as never seen here (music control, find phone): logged as hardware events. */
        private val LISTEN_ONLY = setOf("5410", "5210", "5220")
        private const val PROBE_LISTEN_MS = 5_000L
        /** 3.8 full-size probe: reply timeout, extra listening, stray-media cap (time and bytes). */
        private const val PROBE_REPLY_MS = 3_000L
        private const val PROBE_LISTEN_MORE_MS = 3_000L
        private const val PROBE_STRAY_MS = 20_000L
        private const val PROBE_MAX_BYTES = 2 * 1024 * 1024
        /** Listening time after the glasses pushed 5710 = 01 (preview on). */
        private const val PROBE_LISTEN_ON_MS = 10_000L
        /** Requests that might pull preview frames, tried after an accepted open: node, action, data. */
        val PULL_TRIES: List<Triple<String, Int, ByteArray>> = listOf(
            Triple("5711", Xk.ACTION_EXECUTE, byteArrayOf(0)),
            Triple("5711", Xk.ACTION_EXECUTE, byteArrayOf(1)),
            Triple("5711", Xk.ACTION_READ, ByteArray(0)),
            Triple("5750", Xk.ACTION_READ, ByteArray(0)),
            Triple("7300", Xk.ACTION_WRITE, byteArrayOf(1)),
        )

        fun pullName(t: Triple<String, Int, ByteArray>) = "${t.first}/${t.second}" + if (t.third.isNotEmpty()) " " + hex(t.third) else ""

        /** The glasses' call audio may start only this long after the link became ready. */
        const val AUDIO_SETTLE_MS = 3_000L

        /** 3.5: live view closes wait this long for an open, and opens wait this long after a close. */
        const val LIVE_DEBOUNCE_MS = 1_500L

        /**
         * 3.5: a photo the person didn't ask for (the snapshot view's next picture) is only taken while
         * live view is fully closed and nothing else holds the camera or its link.
         */
        fun autoPhotoAllowed(preview: Preview, keepPreview: Boolean, closePending: Boolean, micStream: Boolean): Boolean =
            preview == Preview.OFF && !keepPreview && !closePending && !micStream

        /** Pure rule behind [audioBlocker]. [readyForMs] is the time since the link became ready. */
        fun audioBlockerFor(state: State, probing: Boolean, transferring: Boolean, readyForMs: Long): String? = when {
            state == State.CONNECTING -> "the glasses are still connecting"
            probing -> "the live view test is running"
            transferring -> "a photo is coming over Bluetooth"
            (state == State.READY || state == State.BUSY) && readyForMs < AUDIO_SETTLE_MS -> "the glasses connected a moment ago"
            else -> null
        }

        /** Pure rule behind [tapDelayMs]. */
        fun tapDelayFor(state: State, probing: Boolean, readyForMs: Long): Long? = when {
            probing -> null
            state == State.CONNECTING -> 500L
            (state == State.READY || state == State.BUSY) && readyForMs < AUDIO_SETTLE_MS -> AUDIO_SETTLE_MS - readyForMs
            else -> 0L
        }

        fun probeNode(path: String) = path.substringBefore('/')
        fun probeAction(path: String) = path.substringAfter('/').toIntOrNull() ?: Xk.ACTION_EXECUTE

        @Volatile private var instance: XkGlasses? = null

        /** The instance if one exists, without making one (for logging from elsewhere). */
        fun peek(): XkGlasses? = instance

        fun get(context: Context, prefs: Prefs): XkGlasses =
            instance ?: synchronized(this) { instance ?: XkGlasses(context, prefs).also { instance = it } }

        /** Loose on purpose: the glasses are sold under several names. Used to rank, never to hide. */
        fun looksLikeGlasses(name: String): Boolean {
            val n = name.lowercase(Locale.US)
            return listOf("xk", "glass", "nova", "p3", "lens", "w20", "e13", "shenju", "camera").any { n.contains(it) }
        }

        private val SUFFIX = Regex("(?i)[_ -]([0-9a-f]{4})$")

        /** "xk one Pro_F773" style: the name ends in the last 4 hex digits of the address. */
        fun strongMatch(name: String?, address: String): Boolean {
            val m = SUFFIX.find(name?.trim() ?: return false) ?: return false
            return address.replace(":", "").endsWith(m.groupValues[1], ignoreCase = true)
        }

        fun maskAddress(a: String?): String =
            if (a == null || a.length < 5) "-" else "XX:XX:XX:XX:" + a.takeLast(5).uppercase(Locale.US)

        fun deviceExtra(i: Intent): BluetoothDevice? =
            if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            else @Suppress("DEPRECATION") i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)

        fun hex(b: ByteArray): String = b.joinToString(" ") { "%02X".format(it) }
    }
}
