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
    /** 4.3.0: live fragments are always acked per fragment (the only strategy the E13C-5 needed). */
    val liveAckLabel: String get() = LiveAck.Strategy.PER_FRAGMENT.label
    @Volatile private var lastLiveAt = 0L
    private var liveStatAt = 0L
    private var liveStatPics = 0L
    private var liveStatBytes = 0L
    private var liveNotes = 0
    @Volatile private var livePicturesAtOpen = 0L
    /** The Live view screen wants video: a 5710 = 00 from the glasses is answered by opening once more. */
    @Volatile private var keepPreview = false
    /** 3.5: closes wait 1.5 s (an open meanwhile keeps the stream), opens wait 1.5 s after a real close. */
    private val liveDebounce = LiveDebounce { Tuning.ms(Knob.L3) }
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
        // 4.4.1: the link stayed up past the early-death window: the next loss starts a new retry window.
        if (attempt != 0 && ReconnectCap.stayedUp(state == State.READY || state == State.BUSY, now - l.openedAt)) main.post { if (link === l) attempt = 0 }
        liveTick(now)
    }

    /** Every 500 ms: the ack strategy's verdict, and once per 5 s the live video rate in the log. */
    private fun liveTick(now: Long) {
        if (preview == Preview.OFF) { liveStatAt = 0L; liveFps = 0.0; liveKbps = 0.0; return }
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
     * Without a saved key it still opens the link and reads the battery and device info only.
     */
    fun connect(address: String, name: String?, manual: Boolean = true) {
        if (state != State.IDLE) return
        val key = prefs.userKey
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
                if (key != null) signInWith(key) else readWithoutKey()
                if (mine != session.get()) { dropLink("cancelled"); return@execute }
                state = State.READY
                readySince = SystemClock.elapsedRealtime()
                recovery.ready(readySince)
                lastMessage = if (signedIn) "Connected." else "Connected without your key. Add it in Setup to use the glasses."
                // 4.4.1: `attempt` goes back to 0 only once this link has stayed up (tick), so a link that dies within
                // 5 s doesn't restart the 3-minute retry window and its wake lock every cycle.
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
        // 4.5.0: Fine-tuning C4 (one time limit for every method; 0 keeps each one's own) and C4S (skip sdp-insecure).
        val limit = Tuning.ms(Knob.C4)
        val order = attempts.filter { !(Tuning.on(Knob.C4S) && it.id == "sdp-insecure") }
            .map { if (limit > 0) Attempt(it.id, limit, it.make) else it }
            .sortedByDescending { it.id == prefs.linkMethod }
        // 4.5.0: Fine-tuning B4 (ignore the voice button after the app's mic) and B4D (one press, one action), per connect.
        voiceButton.appCauseMs = Tuning.ms(Knob.B4); voiceButton.debounceMs = Tuning.ms(Knob.B4D)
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
        // 4.8.0: LensMoo's order goes on 7100, then C10A (the wake word switch; it answers in the setup order). 7100 is
        // only logged (never used to turn a feature on or off); C10A's one byte shows in Settings › Glasses.
        request("7100", Xk.ACTION_READ, ByteArray(0), 1_200)?.let { f ->
            addLog("7100 capabilities: " + (f.errCode?.takeIf { it != 0 }?.let { "refused (${Xk.errorText(it)})" } ?: hex(f.data.take(24).toByteArray())))
        }
        wakeSwitch.read("on connect")
        changed()
        val info = request("1001", Xk.ACTION_READ, ByteArray(0), 2_000)
        info?.let { applyInfo(it) }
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

    /** Without a key: only the battery and device info are read (read only). */
    private fun readWithoutKey() {
        request("1003", Xk.ACTION_READ, ByteArray(0), 2_500)?.let { f -> Xk.battery(f)?.let { charging = it.first; battery = it.second } }
        request("1001", Xk.ACTION_READ, ByteArray(0), 2_000)?.let { applyInfo(it) }
        infoRead = true
        addLog("Connected without a key: battery and device info only")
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
            } catch (e: Exception) {
                lastError = e.message ?: "Couldn't sign in."
            } finally {
                setReady()
            }
        }
    }

    /**
     * 4.3.0: nothing more is read after connecting. The 5713 counts (always 0 on the E13C-5) and the sign-in reads
     * 5712/1017/2600 are gone, so the first photo or live view after connecting starts at once.
     */
    private fun readInfo() {
        if (link == null) return
        infoRead = true
        changed()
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
        micStreaming = false
        micSink = null
        wakeSwitch.forget()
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

    @Volatile private var attempt = 0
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
        val cap = Tuning.ms(Knob.C1)
        if (attempt == 0) { retryStart = now; runCatching { retryLock?.acquire(cap) } }
        when (ReconnectCap.step(now, retryStart, recovery.settling, cap)) {
            // 4.4.1: the 3-minute cap is checked first, so links that keep dying within 5 s stop retrying too.
            ReconnectCap.Step.WAIT_FOR_WAKE -> {
                attempt = 0
                main.removeCallbacks(settleCheck)
                runCatching { retryLock?.release() }
                addLog("Waiting for the glasses to come back ($why)")
                changed(); return
            }
            ReconnectCap.Step.SETTLE -> {
                // 3.9.1: after the glasses dropped Bluetooth (or a reconnect died at once), wait for them to settle.
                attempt = maxOf(attempt, 1)
                settlePhase = null
                pumpSettle()
                return
            }
            ReconnectCap.Step.BACKOFF -> {}
        }
        val d = DropRecovery.backoffMs(attempt++, Tuning.now[Knob.C2])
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
        recovery.handsFreeMs = Tuning.ms(Knob.C3); recovery.settleExtraMs = Tuning.ms(Knob.C3E)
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
                    if (f.fragment == 5) mediaFrag5++
                    lastMediaAt = SystemClock.elapsedRealtime()
                    burstOpen = f.fragment == 1 || f.fragment == 2
                    // The glasses wait for this on every last fragment, so it goes first, whatever happens next.
                    if (f.fragment == 3) l.trySend(Xk.mediaAck(nextOrder()).encode())
                    if (sniffing && assembler == null) sniffLog("0x4A frame divide %04X, %d B: %s".format(f.divide, f.payload.size, hex(f.payload.take(24).toByteArray())))
                    if (micStreaming && assembler == null) micBytes("4A frames", f.payload)
                    // 4.1.2 (T15): media the app asked for nothing about (no photo, live view, probe or mic): an
                    // offline "take a photo" would look like this. Listed once per burst, never acted on here.
                    if (assembler == null && !capturing && !previewWanted && !micStreaming) {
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
                    if (micSource != "2B frames") addLog(Xk.customFrameLine(f.payload, false))
                    if (!micStreaming && !previewWanted) recordHw("2B " + hex(f.payload.take(32).toByteArray()))
                    if (sniffing) sniffLog("2B " + Xk.describeRaw(f.payload))
                    wake.record("2B " + hex(f.payload.take(16).toByteArray()) + " (${f.payload.size} B)", SystemClock.elapsedRealtime())
                    if (previewWanted) liveElement(f.payload, "a 2B frame")
                }
                else -> {
                    otherFrames++
                    val now = SystemClock.elapsedRealtime()
                    // 4.8.0: a 1F frame after 3 s of none is a stream starting (one already going on never is).
                    val micStart = f.head == MIC_HEAD && now - lastMicHeadAt >= WakeRouter.AUDIO_GAP_MS
                    if (f.head == MIC_HEAD) lastMicHeadAt = now
                    if (!micStreaming) when {
                        f.head != MIC_HEAD -> wake.record("frame head %02X cmd %04X, %d B".format(f.head, f.cmd, f.payload.size), now)
                        micStart -> wake.record("1F mic audio starts (${f.payload.size} B)", now)
                    }
                    // 4.1: mic audio the app didn't ask for (the glasses' own button or wake word). 4.8.0: its start may be the wake word.
                    if (!micStreaming && f.head == MIC_HEAD && MicRecords.looksLike(f.payload)) { unsolicitedMic(f.payload, micStart); return }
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
            }
        }
        when (node) {
            "7320" -> {
                val waiter = pushWaiters["7320"]
                // 4.1.2 (T15): a photo announce with no photo command from the app (button, or a voice command?).
                if (waiter == null && !capturing) {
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
                wake.record("$node touch push" + if (data.isNotEmpty()) " " + hex(data.take(16).toByteArray()) else "", now)
                // 4.2.1: the E13C-5 pushes C107 when its mic stream opens; that isn't a touch.
                if (node == "C107" && micStreaming && now - micStartAt < MIC_START_TOUCH_MS) addLog("Touch push C107 at the mic stream's start: not a touch, ignored")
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
                if (!capturing) {
                    unaskedPhotoPushes++
                    addLog("← 57B1 shutter with no photo command from the app (the photo button, or a voice command?)")
                    recordHw("57B1 shutter, no photo command from the app")
                }
                if (!quietCapture) onShutter?.let { cb -> main.post { cb() } } // 2.1 hook: phone-side shutter sound
                if (capturing) { busyText = "Processing the photo…"; changed() }
            }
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
                wake.record("5760 = ${v ?: "-"} (${verdict.note})", now)
                // 4.8.0: 5760 = 1 with no app command may be the wake word: it runs the voice button's action (a voice turn
                // by default), and the mic audio that follows it doesn't start a second one.
                if (verdict == VoiceButton.Verdict.GESTURE && v == 1) {
                    wake.noteStarted(now)
                    addLog(WakeWord.LOG_MIC_STATE + " (the voice button, or the wake word): the voice button's action runs")
                }
                if (verdict == VoiceButton.Verdict.GESTURE) onButtonPush?.let { cb -> main.post { cb("5760", f.data.copyOf()) } }
            }
            // 4.8.0: the wake word switch, sent by the glasses with no request waiting.
            "C10A" -> { wake.record("C10A " + hex(f.data), SystemClock.elapsedRealtime()); wakeSwitch.pushed(f.data); changed() }
            "C109" -> { wake.record("C109 " + hex(f.data), SystemClock.elapsedRealtime()); addLog("Wake word: a C109 answer with no change waiting (${hex(f.data)})") }
            // Video-preview state per the vendor SDK (0 off, 1 on). Recorded only; the live view decides by frames.
            "57A0" -> if (f.replyType == Xk.FMT_BIN && f.data.isNotEmpty()) {
                previewState57A0 = f.data[0].toInt() and 0xFF
                addLog("Video preview state (57A0): $previewState57A0")
            }
            // 4.8.0: a C1xx push the app has no meaning for: maybe the wake word firing.
            else -> if (node.startsWith("C1")) {
                val now = SystemClock.elapsedRealtime()
                val d = f.data
                val shown = if (d.isEmpty()) "(no data)" else hex(d.take(24).toByteArray())
                addLog("Push $node $shown: not mapped")
                recordHw("$node push $shown")
                wake.record("$node push $shown", now)
                wakeEvent(WakeRouter.Source.PUSH, "$node $shown", now)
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
    private fun photoSaved(uri: Uri, fromButton: Boolean) {
        // 4.5.0: the Device check's P8 counts the glasses' own button apart from the app's photos.
        if (fromButton) addLog("Photo: from the glasses' photo button")
        onPhotoSaved?.let { cb -> main.post { cb(uri, fromButton) } }
    }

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
    private val previewWanted get() = preview != Preview.OFF

    private fun onMediaElement(type: Int, e: ByteArray) {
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
        LiveAck.framesFor(LiveAck.Strategy.PER_FRAGMENT, f, fed.lastOfPicture, ::nextOrder).forEach { l.trySend(it.encode()) }
        liveFragments++
        liveBytes += f.payload.size
        lastLiveAt = now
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
        state, false, capturing || assembler != null, SystemClock.elapsedRealtime() - readySince,
    )

    /** How long a glasses tap should wait before starting a voice question: 0 now, null to drop it. */
    fun tapDelayMs(): Long? = tapDelayFor(state, false, SystemClock.elapsedRealtime() - readySince)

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
        if (state != State.READY || !busyFlag.compareAndSet(false, true)) {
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
                val announce = awaitPush("7320", q, Tuning.ms(Knob.L6)) ?: throw LinkException("the glasses didn't report a new photo.")
                // 4.4.1: from here a 7320 is another photo (the glasses' button): it waits for this download
                // (pendingAnnounce) instead of going into this waiter's queue, which nobody reads any more.
                pushWaiters.remove("7320", q)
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
                    if (keepPreview && link != null && preview != Preview.ON) {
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
                // 4.5.0: Fine-tuning L7: Quick (3 s idle, 10 s cap, 1 retry), Normal (4/15/1), Patient (6/20/2).
                val (idleMs, capMs, retriesAllowed) = when (Tuning.now[Knob.L7]) { 0 -> Triple(3_000L, 10_000L, 1); 2 -> Triple(6_000L, 20_000L, 2)
                    else -> Triple(ELEMENT_IDLE_MS, ELEMENT_CAP_MS, ELEMENT_RETRIES) }
                while (!asm.has(i)) {
                    if (tries > retriesAllowed) throw LinkException(asm.failReason ?: "part $i never arrived")
                    if (tries > 0) {
                        retries++
                        addLog("Retry part $i: ${asm.failReason ?: "no data"}")
                        waitQuiet()
                    }
                    busyText = "Downloading photo ${(i - 1) * 100 / count}%"
                    changed()
                    mediaDone.clear()
                    // 4.4.1: a half element left from the last try (its last fragment was lost) must not fail this one.
                    if (tries > 0) link?.demux?.reset()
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
                            if (now - maxOf(sentAt, lastMediaAt) > idleMs || now - sentAt > capMs) {
                                asm.fail("no data for ${idleMs / 1000} s")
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
        }
        changed()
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
            addLog("Live view: kept open (closed and opened again within ${Tuning.ms(Knob.L3)} ms)")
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

    /** 4.3.0: live view always opens Smooth `[01]` (every other 5720 setting gave 320x240 or no video). */
    private fun openData(): ByteArray = OPEN_SMOOTH

    /** The open data the live view is running with, while it runs (for Sharp snapshot's hint). */
    val liveOpenData: ByteArray? get() = if (preview == Preview.ON) OPEN_SMOOTH else null

    /** True while an open is still waiting for its first picture, so the screen doesn't start its own retry. */
    @Volatile var liveOpening = false; private set

    /** What the live view opens with, for the screen. */
    val qualityLabel: String get() = "320×240 · Smooth [01]"

    private fun openPreviewNow(): String? {
        if (link == null) return "Connect the glasses first."
        preview = Preview.OPENING
        videoFrames = 0
        changed()
        startSniff("live view")
        link?.live?.reset()
        liveNotes = 0
        dropLog.reset()
        lastSpsAu = null
        lastEntryAu = null
        val q5710 = expectPush("5710")
        liveOpening = true
        try {
            return openOnce(q5710)
        } finally {
            liveOpening = false
            pushWaiters.remove("5710", q5710)
        }
    }

    /**
     * 4.3.0: sends `5720 [01]`; when it is accepted but no picture comes in [NO_PICTURE_MS], closes with `[00]` and
     * opens once more (one plain re-open replaces 4.1's detail ladder and 3.4's 6 s probe).
     */
    private fun openOnce(q5710: LinkedBlockingQueue<Xk.Frame>): String? {
        val data = openData()
        addLog("Live view: opening 5720/${prefs.previewAction} with [01] (Smooth), acks per fragment")
        var msg = openPreviewInner(data)
        if (msg != null) return msg
        val acceptedAt = SystemClock.elapsedRealtime()
        // 4.4.1: still busy after the 4 s wait: say so (4.4.0 returned "opened" and the screen spun forever).
        if (afterOpen(q5710, data)) return BUSY_LINE
        if (waitForPicture(acceptedAt)) return msg
        if (!keepPreview || link == null) return null
        addLog("Live view: no picture in ${Knob.L1.format(Tuning.now[Knob.L1])}; closing [00] and opening once more")
        runCatching { request("5720", prefs.previewAction, CLOSE_DATA, 2_000) }
        preview = Preview.OPENING
        liveDebounce.closedNow(SystemClock.elapsedRealtime())
        changed()
        Thread.sleep(Tuning.ms(Knob.L3))
        if (!keepPreview || link == null) return null
        q5710.clear()
        link?.live?.reset()
        videoFrames = 0
        msg = openPreviewInner(data)
        if (msg == null && afterOpen(q5710, data)) return BUSY_LINE
        return msg
    }

    /** Waits until [NO_PICTURE_MS] after [acceptedAt] for the first picture of this open; true when one came. */
    private fun waitForPicture(acceptedAt: Long): Boolean {
        val end = acceptedAt + Tuning.ms(Knob.L1)
        while (true) {
            if (videoFrames > 0) return true
            if (!keepPreview || link == null) return false
            if (SystemClock.elapsedRealtime() >= end) return false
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
                val r = request("5720", prefs.previewAction, data, 4_000)
                if ((r?.errCode ?: 0) == 0) preview = Preview.ON else stillBusy = true
            } else stillBusy = true
            if (stillBusy) { preview = Preview.BUSY; addLog("Live view: the glasses stayed busy") }
        }
        changed()
        return stillBusy
    }

    private fun openPreviewInner(data: ByteArray): String? {
        var action = prefs.previewAction
        var r = request("5720", action, data, 4_000)
        if (r?.errCode in setOf(3, 4, 6)) {
            action = if (action == Xk.ACTION_EXECUTE) Xk.ACTION_WRITE else Xk.ACTION_EXECUTE
            addLog("Live view: trying action $action")
            r = request("5720", action, data, 4_000)
        }
        val code = r?.errCode
        // 4.4.1: decided from the reply code alone: the reader thread's 5710 push can land on `preview` at the same
        // moment, and 4.4.0 then returned "busy" for an open the glasses had accepted (and never waited for them).
        val verdict = LivePreviewState.verdict(code)
        preview = verdict
        if (verdict == Preview.ON && r != null) prefs.previewAction = action
        request("5711", Xk.ACTION_EXECUTE, byteArrayOf(0), 1_500)?.let { addLog("Live view state ${hex(it.data)}") }
        changed()
        return when (verdict) {
            Preview.ON -> null
            Preview.BUSY -> BUSY_LINE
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
        if (!micStreaming) stopSniff()
        if (preview == Preview.OFF) return
        liveDebounce.closedNow(SystemClock.elapsedRealtime())
        preview = Preview.OFF
        if (link != null) runCatching { request("5720", prefs.previewAction, CLOSE_DATA, 2_000) }
        changed()
    }

    private fun onPreviewState(v: Int) {
        when (v) {
            0 -> if (preview == Preview.ON && mayReopen()) {
                // 3.4: the glasses closed the preview by themselves while Live view is on screen.
                reopenedAt = SystemClock.elapsedRealtime()
                preview = Preview.OPENING
                link?.live?.reset()
                addLog("Live view: the glasses closed it (5710 = 00) while it's on screen; opening once more")
                io.execute { reopenAfterClose() }
            } else if (preview == Preview.ON || preview == Preview.OPENING) {
                preview = Preview.OFF
                main.post { previewStateSink?.invoke(false) }
            }
            // 4.4.1: the glasses answer the app's close with 5710 = 02 (logs of Nov 23 and 25). After a close (OFF) a
            // 01/02 push changes nothing; 4.4.0 set BUSY there and the app thought live view was open until the link dropped.
            1, 2 -> preview = LivePreviewState.onPush(preview, v)
        }
        changed()
    }

    /** Once per closing: again only after video flowed for [REOPEN_AGAIN_MS] since the last reopen. */
    private fun mayReopen(): Boolean {
        if (!keepPreview || capturing || link == null) return false
        val at = reopenedAt
        val now = SystemClock.elapsedRealtime()
        return at == 0L || (now - at > REOPEN_AGAIN_MS && lastLiveAt > at + REOPEN_AGAIN_MS / 2)
    }

    /** Sends the open again (5720 with the saved action, data [01], or the learned command). */
    private fun reopenAfterClose() {
        if (!keepPreview || link == null || preview != Preview.OPENING) return
        val r = runCatching { request("5720", prefs.previewAction, openData(), 4_000) }.getOrNull()
        val code = r?.errCode
        if ((code == null || code == 0) && keepPreview) {
            if (preview == Preview.OPENING) preview = Preview.ON
            addLog("Live view: reopened (5720/${prefs.previewAction})")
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
        if (!micStreaming) stopSniff()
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
    /** 4.5.0: the longest gap between two bursts of mic packets (sniff mode bunches them), ms. */
    @Volatile private var micGapMax = 0L
    @Volatile private var lastMicBytesAt = 0L

    fun micStreamReport(): String = "Opus packets: $micPackets" + (if (micGapMax > 0) ", longest gap $micGapMax ms" else "") + (micSource?.let { " from $it" } ?: "") +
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
        // 4.4.1: this stream's number: a stop queued before it (voice chat started right after a question) can't stop it.
        val gen = micGate.started()
        micSink = onPacket
        micFramers.clear()
        micSource = null
        micPackets = 0
        micGapMax = 0; lastMicBytesAt = 0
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
            if (msg != null) { if (micGate.stillCurrent(gen)) stopMicNow(sendStop = r != null) } else {
                addLog("Glasses mic stream: 5750 accepted; looking for Opus packets")
                keepAwake(gen)
            }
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

    private fun unsolicitedMic(payload: ByteArray, start: Boolean) {
        unsolicitedMicFrames++
        val now = SystemClock.elapsedRealtime()
        // The tail of a stream the app itself just stopped is not the glasses starting one.
        if (now - micStoppedAt < APP_STOP_QUIET_MS) return
        val fresh = now - lastUnsolicitedAt > 3_000
        lastUnsolicitedAt = now
        if (fresh) {
            addLog("Glasses mic: the glasses are streaming their mic by themselves (head-1F audio, ${payload.size} B frames)")
            recordHw("1F mic audio started by the glasses")
        }
        // 4.8.0: a stream starting after quiet may be the wake word: one voice turn (its own mic stream takes this audio).
        if (start) wakeEvent(WakeRouter.Source.AUDIO, "", now)
    }

    // ---- 4.8.0: the glasses' wake word ----

    /** Decides when a glasses event is the wake word, and keeps the W1 wake test's frames. */
    val wake = WakeRouter()
    /** Reads and sets the wake word switch (C10A / C109). C109 goes out only from [setWakeWord]. */
    val wakeSwitch = WakeSwitch({ n, a, d, t -> request(n, a, d, t) }, { addLog(it) })
    /** Main thread: the wake word fired; the screen starts a voice turn ([WakeWord.LOG_TURN]). Null in the background. */
    @Volatile var onWake: ((String) -> Unit)? = null
    /** Whether a voice turn, voice chat or memo is running (set by the screen; read on the reader thread). */
    @Volatile var turnActive: (() -> Boolean)? = null
    @Volatile private var lastMicHeadAt = 0L

    private fun wakeEvent(source: WakeRouter.Source, detail: String, now: Long) {
        val active = micStreaming || runCatching { turnActive?.invoke() == true }.getOrDefault(false)
        val d = wake.on(source, detail, now, active, wakeSwitch.state)
        addLog("Wake word: " + d.note)
        if (!d.start) return
        val cb = onWake
        if (cb == null) addLog("Wake word: the app isn't on screen, so no voice turn")
        else main.post { cb(source.label) }
    }

    /** The wake word switch as last read (null: not read on this link, or no answer). */
    val wakeWordState: Boolean? get() = wakeSwitch.state

    /** Reads the switch again (C10A only). [done] on the main thread with the state. */
    fun readWakeWord(done: (Boolean?) -> Unit) {
        if (state != State.READY && state != State.BUSY) { main.post { done(null) }; return }
        io.execute {
            val v = runCatching { wakeSwitch.read("read again") }.getOrNull()
            changed()
            main.post { done(v) }
        }
    }

    /** Rick's switch in Settings › Glasses: C109 [01]/[00], then C10A read back. [done] on the main thread with one line. */
    fun setWakeWord(on: Boolean, done: (String) -> Unit) {
        if (state != State.READY && state != State.BUSY) { main.post { done("Connect the glasses first.") }; return }
        io.execute {
            val line = runCatching { wakeSwitch.userSet(on) }.getOrElse { "Couldn't change the wake word: ${it.message}" }
            changed()
            main.post { done(line) }
        }
    }

    /** W1: listens [ms] for the wake word; every C1xx, 5760, 1F start, 2B and unknown frame is kept with its time. */
    fun startWakeTest(ms: Long = WakeWord.TEST_MS) {
        wake.startTest(SystemClock.elapsedRealtime(), ms)
        startSniff("wake test")
        addLog("Wake test: listening ${ms / 1000} s; the wake word reads ${WakeWord.label(wakeSwitch.state)}")
    }

    fun stopWakeTest() {
        wake.stopTest()
        if (!micStreaming && preview == Preview.OFF) stopSniff()
    }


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

    /** Stops the glasses' mic stream (5750 [00]). Safe to call when it isn't on. */
    fun stopMicStream() {
        if (!micStreaming) return
        micSink = null
        val ticket = micGate.gen
        io.execute {
            // 4.4.1: a newer stream started meanwhile: its 5750 [01] follows, so this stop would only kill it.
            if (micGate.stillCurrent(ticket)) stopMicNow(sendStop = true)
            else addLog("Glasses mic stream: an older stop was skipped (a new stream started)")
        }
    }

    private val micGate = MicStreamGate()

    /**
     * 4.5.0 (Fine-tuning C7): while the mic streams, a harmless battery read every few seconds. Android puts a Classic
     * link into sniff mode after about 5 s with no write from the phone (the glasses' data doesn't count), and in sniff
     * the mic's packets arrive in bunches 0.1-0.9 s late. A tick is skipped while another command waits for its answer.
     */
    private fun keepAwake(gen: Int) {
        val every = Tuning.ms(Knob.C7)
        if (every <= 0) return
        main.postDelayed({
            if (!KeepAwake.due(micStreaming, micGate.stillCurrent(gen), link != null)) return@postDelayed
            if (KeepAwake.skip(pending.size)) { keepAwake(gen); return@postDelayed }
            io.execute {
                if (!micStreaming || !micGate.stillCurrent(gen)) return@execute
                val t0 = SystemClock.elapsedRealtime()
                val r = runCatching { request("1003", Xk.ACTION_READ, ByteArray(0), 1_500) }.getOrNull()
                detail("Keep-awake read: " + (r?.let { "${SystemClock.elapsedRealtime() - t0} ms" } ?: "no answer"))
            }
            keepAwake(gen)
        }, every)
    }

    /** 4.5.0: a line only Fine-tuning › Logging › Detailed keeps (every key, keep-awake read, packet gaps). */
    fun detail(line: String) { if (Tuning.now[Knob.G3] >= 2) addLog(line) }

    private fun stopMicNow(sendStop: Boolean) {
        if (!micStreaming) return
        micStreaming = false
        micStoppedAt = SystemClock.elapsedRealtime()
        micSink = null
        link?.parser?.onSkipRun = null
        if (preview == Preview.OFF) stopSniff()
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
        val now = SystemClock.elapsedRealtime()
        if (lastMicBytesAt > 0) micGapMax = maxOf(micGapMax, now - lastMicBytesAt)
        lastMicBytesAt = now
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
        logCount++
        // 4.5.0: Fine-tuning › Logging sets how many lines are kept (400 by default; a 15-minute check needs about 1,500).
        val keep = Tuning.logLines()
        while (log.size > keep) log.removeFirst()
    }

    /** 4.3.0: how many lines were ever logged (the Device check reads what came after a mark). */
    @Volatile var logCount = 0L; private set

    @Synchronized
    fun logLines(max: Int): List<String> = log.toList().takeLast(max)

    /** 4.3.0: the lines logged since [count] was [logCount] (at most the 400 kept). */
    @Synchronized
    fun logSince(count: Long): List<String> = log.toList().takeLast((logCount - count).coerceIn(0, log.size.toLong()).toInt())

    @Synchronized
    fun logText(): String = buildString {
        appendLine("P3 Companion glasses log")
        appendLine(appVersionLine())
        // 4.5.0: the fine-tuning in effect (only the rows changed from default), so a log can be tied to its values.
        appendLine(Tuning.line(Tuning.now))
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
        const val BUSY_LINE = "The glasses are busy (the mic or a call is using them). Stop that, then try again."
        private const val ELEMENT_RETRIES = 1
        private const val ELEMENT_IDLE_MS = 4_000L
        private const val ELEMENT_CAP_MS = 15_000L

        /** 4.3.0: the one live view open (Smooth) and its close. */
        val OPEN_SMOOTH: ByteArray = byteArrayOf(1)
        val CLOSE_DATA: ByteArray = byteArrayOf(0)
        /** 4.3.0: an accepted open with no picture this long is closed and opened once more. */
        const val NO_PICTURE_MS = 4_000L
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
            (state == State.READY || state == State.BUSY) && readyForMs < Tuning.ms(Knob.B6) -> "the glasses connected a moment ago"
            else -> null
        }

        /** Pure rule behind [tapDelayMs]. */
        fun tapDelayFor(state: State, probing: Boolean, readyForMs: Long): Long? = when {
            probing -> null
            state == State.CONNECTING -> 500L
            (state == State.READY || state == State.BUSY) && readyForMs < Tuning.ms(Knob.B6) -> Tuning.ms(Knob.B6) - readyForMs
            else -> 0L
        }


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
