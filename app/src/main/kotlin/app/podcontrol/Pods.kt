package app.podcontrol

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalTime
import java.time.temporal.ChronoUnit

private const val TAG = "PodControl"

/** The parts of a Bluetooth socket we use, so tests can stand in for the AirPods. */
internal interface Channel {
    fun connect()
    val input: InputStream
    val output: OutputStream
    fun close()
}

enum class Link { OFF, CONNECTING, READY, FAILED }

data class PodsState(
    val link: Link = Link.OFF,
    val name: String? = null,
    val error: String? = null,
    val battery: Map<Part, Cell> = emptyMap(),
    /** Last value the AirPods reported, or we sent, per control id. */
    val controls: Map<Int, Pair<Int, Int>> = emptyMap(),
    /** Asked for, not yet confirmed by the AirPods. */
    val pendingNoise: Noise? = null,
    val stems: Map<Stem, StemAction> = emptyMap(),
    val samples: List<Sample> = emptyList(),
    val spatial: SpatialState = SpatialState(),
    val earPause: Boolean = true,
    /** Buds in an ear, null when unknown. */
    val worn: Int? = null,
    /** Newest first. Shown in the app to find out why a pause did not happen. */
    val earLog: List<String> = emptyList(),
) {
    val noise get() = Noise.of(controls[Ctl.NOISE]?.first)
}

/** The one connection to the AirPods. Lives as long as the process; [PodsService] starts and stops it. */
@SuppressLint("MissingPermission", "StaticFieldLeak") // application context; callers check the permission
object Pods {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeLock = Mutex()
    private val _state = MutableStateFlow(PodsState())
    val state: StateFlow<PodsState> = _state.asStateFlow()

    private lateinit var context: Context
    lateinit var prefs: Prefs private set
    private lateinit var history: History

    private var job: Job? = null
    @Volatile private var socket: Channel? = null
    internal var open: (BluetoothDevice) -> Channel = { d ->
        val s = openSocket(d)
        object : Channel {
            override fun connect() = s.connect()
            override val input get() = s.inputStream
            override val output get() = s.outputStream
            override fun close() = s.close()
        }
    }
    @Volatile private var answered = false
    /** A battery report came in this session. */
    @Volatile private var reporting = false
    /** Reopening forever would cost battery and break up noise control, so only a few times. */
    private var reopensLeft = 0
    /** During calls the AirPods must handle presses, or answering and hanging up would break. */
    @Volatile private var inCall = false
    var onStem: (StemAction) -> Unit = {}
    var onWorn: (Int) -> Unit = {}

    @Synchronized
    fun init(c: Context) {
        if (::context.isInitialized) return
        context = c.applicationContext
        prefs = Prefs(context)
        history = History(context)
        _state.update { it.copy(earPause = prefs.earPause, stems = prefs.stems(), controls = prefs.controls(), spatial = it.spatial.copy(on = prefs.spatial, strength = prefs.spatialStrength)) }
        scope.launch {
            val old = history.since(System.currentTimeMillis() - History.KEEP)
            fun last(f: (Sample) -> Int?) = old.asReversed().firstNotNullOfOrNull(f)?.let { Cell(it, charging = false, present = false) }
            val seen = listOfNotNull(
                last { it.left }?.let { Part.LEFT to it },
                last { it.right }?.let { Part.RIGHT to it },
                last { it.case }?.let { Part.CASE to it },
            ).toMap()
            _state.update { it.copy(samples = old + it.samples, battery = seen + it.battery) }
        }
    }

    // --- finding the AirPods ---

    private val aapUuid = ParcelUuid.fromString(Aap.UUID)

    fun isAirPods(d: BluetoothDevice) =
        d.uuids?.contains(aapUuid) == true || d.name?.contains("AirPods", ignoreCase = true) == true

    private fun adapter(c: Context): BluetoothAdapter? = c.getSystemService(BluetoothManager::class.java)?.adapter

    fun connectedDevice(c: Context): BluetoothDevice? =
        adapter(c)?.takeIf { it.isEnabled }?.bondedDevices?.firstOrNull { isAirPods(it) && isLinked(it) }

    private fun isLinked(d: BluetoothDevice): Boolean = runCatching {
        exempt()
        BluetoothDevice::class.java.getMethod("isConnected").invoke(d) as Boolean
    }.getOrElse { Log.w(TAG, "isConnected failed", it); false }

    private fun exempt() {
        runCatching { HiddenApiBypass.addHiddenApiExemptions("Landroid/bluetooth/") }.onFailure { Log.w(TAG, "no exemption", it) }
    }

    // --- connection ---

    @Synchronized
    fun start(device: BluetoothDevice, onGone: () -> Unit) {
        if (job?.isActive == true) return
        job = scope.launch {
            reopensLeft = 2
            _state.update { it.copy(link = Link.CONNECTING, name = device.name, error = null) }
            var fails = 0
            while (isActive) {
                val began = System.currentTimeMillis()
                try {
                    session(device)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ensureActive() // stop() closes the socket: not a failure
                    Log.w(TAG, "session ended", e)
                    if (!answered) {
                        fails++
                        if (fails >= 3) _state.update { it.copy(link = Link.FAILED, error = explain(e)) }
                    }
                }
                if (answered) {
                    if (System.currentTimeMillis() - began > 10_000) fails = 0 else fails++
                    markGone(Link.CONNECTING)
                }
                delay((500L shl fails.coerceAtMost(6)).coerceAtMost(30_000))
                if (!isLinked(device)) { onGone(); return@launch }
            }
        }
    }

    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
        closeSocket()
        markGone(Link.OFF)
    }

    private fun closeSocket() { runCatching { socket?.close() }; socket = null }

    private fun markGone(link: Link) = _state.update { s ->
        s.copy(link = link, worn = null, pendingNoise = null, battery = s.battery.mapValues { it.value.copy(present = false, charging = false) })
    }

    private fun explain(e: Exception) =
        if (Build.VERSION.SDK_INT < 37) "This phone runs Android ${Build.VERSION.RELEASE}. AirPods control needs Android 17 (One UI 9)."
        else "AirPods did not answer (${e.message ?: e.javaClass.simpleName}). Put them in the case, wait 10 seconds, take them out."

    private suspend fun session(device: BluetoothDevice) = kotlinx.coroutines.coroutineScope {
        answered = false
        reporting = false
        val s = open(device)
        socket = s
        val watchdog = launch {
            // connect() and an unanswered handshake can both hang for good; closing the socket frees them.
            delay(12_000)
            if (!answered) runCatching { s.close() }
        }
        val ticker = launch { while (true) { delay(5 * 60_000L); if (answered) record() } }
        try {
            runInterruptible { s.connect() }
            launch {
                // Firmwares differ on the version byte. No answer at all: reopen the channel.
                for (variant in intArrayOf(2, 3)) {
                    runCatching {
                        write(Aap.handshake(variant)); write(Aap.features()); write(Aap.requestNotifications())
                    }
                    delay(1_500)
                    if (answered) return@launch
                }
                runCatching { s.close() }
            }
            val framer = Framer()
            val buf = ByteArray(2048)
            while (isActive) {
                val n = s.input.read(buf)
                if (n < 0) throw IOException("closed by AirPods")
                if (!answered) { answered = true; launch { onReady() }; launch { askForReports(s) } }
                framer.feed(buf.copyOf(n)).forEach(::handle)
            }
        } finally {
            watchdog.cancel(); ticker.cancel()
            runCatching { s.close() }
            if (socket === s) socket = null
            coroutineContext[Job]?.children?.forEach { it.cancel() }
        }
    }

    /** Android has no public API for a classic L2CAP channel, so call the hidden constructor. */
    private fun openSocket(d: BluetoothDevice): BluetoothSocket {
        exempt()
        val int = Int::class.javaPrimitiveType!!
        val bool = Boolean::class.javaPrimitiveType!!
        val dev = BluetoothDevice::class.java
        val uuid = ParcelUuid::class.java
        val l2cap = BluetoothSocket.TYPE_L2CAP
        val attempts = listOf(
            arrayOf(BluetoothAdapter::class.java, dev, int, bool, bool, int, uuid) to
                arrayOf<Any?>(adapter(context), d, l2cap, true, true, Aap.PSM, aapUuid),
            arrayOf(dev, int, bool, bool, int, uuid) to
                arrayOf<Any?>(d, l2cap, true, true, Aap.PSM, aapUuid),
        )
        var last: Throwable? = null
        for ((types, args) in attempts) {
            try {
                return BluetoothSocket::class.java.getDeclaredConstructor(*types)
                    .apply { isAccessible = true }.newInstance(*args)
            } catch (e: ReflectiveOperationException) { last = e }
        }
        throw IOException("Bluetooth socket blocked by this Android build", last)
    }

    /**
     * The AirPods can ignore a report request that comes before their first answer. Noise control
     * then works, but battery and in-ear reports never come. So ask again now, and until they do.
     */
    private suspend fun askForReports(s: Channel) {
        for (pause in longArrayOf(0, 1_000, 2_000, 4_000)) {
            delay(pause)
            if (pause > 0 && reporting) return
            runCatching { write(Aap.requestNotifications()) }
        }
        delay(4_000)
        if (reporting) return
        if (reopensLeft-- > 0) {
            logEar("no battery or in-ear reports, reopening link")
            runCatching { s.close() }
        } else logEar("AirPods send no reports")
    }

    private suspend fun write(p: ByteArray) = writeLock.withLock {
        val out = socket?.output ?: throw IOException("not connected")
        out.write(p); out.flush()
    }

    private suspend fun onReady() {
        _state.update { it.copy(link = Link.READY, error = null) }
        delay(500) // let the AirPods finish their own settings report first
        prefs.controls().forEach { (id, v) -> send(id, v.first, v.second) }
        if (prefs.earPause) send(Ctl.EAR_DETECTION, 1)
        pushGestures()
    }

    private fun handle(packet: ByteArray) {
        when (val e = Aap.parse(packet)) {
            is Aap.Event.Battery -> {
                if (!reporting) { reporting = true; logEar("battery reports on") }
                _state.update { s ->
                    s.copy(battery = s.battery + e.cells.mapValues { (part, c) ->
                        // Parts out of reach report 0: keep the last real level.
                        if (c.present) c else Cell(s.battery[part]?.level ?: 0, charging = false, present = false)
                    }.filter { (part, c) -> c.present || part in s.battery })
                }
                record()
            }
            is Aap.Event.Control -> {
                val before = _state.value.noise
                _state.update {
                    it.copy(
                        controls = it.controls + (e.id to (e.a to e.b)),
                        pendingNoise = if (e.id == Ctl.NOISE) null else it.pendingNoise,
                    )
                }
                if (e.id == Ctl.NOISE && before != _state.value.noise) record()
            }
            is Aap.Event.Stem -> {
                // Presses we did not claim are already handled by the AirPods: acting too would do it twice.
                val stems = _state.value.stems
                if (inCall || gestureMask(stems) and e.press.bit == 0) return
                stems[Stem(e.left, e.press)]?.let { if (it == StemAction.NOISE) cycleNoise() else onStem(it) }
            }
            is Aap.Event.Ear -> {
                _state.update { it.copy(worn = e.worn) }
                onWorn(e.worn)
            }
            null -> Unit
        }
    }

    @Synchronized
    private fun record() {
        val s = _state.value
        fun level(p: Part) = s.battery[p]?.takeIf { it.present }?.level
        val now = Sample(
            System.currentTimeMillis(), level(Part.LEFT), level(Part.RIGHT), level(Part.CASE),
            s.battery[Part.LEFT]?.charging == true, s.battery[Part.RIGHT]?.charging == true, s.noise,
        )
        if (now.left == null && now.right == null && now.case == null) return
        val last = s.samples.lastOrNull()
        if (last != null && last.copy(time = now.time) == now && now.time - last.time < 4 * 60_000L) return
        _state.update { it.copy(samples = it.samples + now) }
        history.add(now)
    }

    // --- commands ---

    private suspend fun send(id: Int, a: Int, b: Int = 0): Boolean =
        runCatching { write(Aap.control(id, a, b)) }.onFailure { Log.w(TAG, "send failed", it) }.isSuccess

    fun setNoise(mode: Noise) {
        if (_state.value.link != Link.READY) return
        _state.update { it.copy(pendingNoise = mode) }
        scope.launch {
            if (mode == Noise.OFF) { // newer firmware refuses Off until it is allowed
                send(Ctl.ALLOW_OFF, 1); delay(150)
            }
            send(Ctl.NOISE, mode.wire)
            delay(3_000)
            _state.update { if (it.pendingNoise == mode) it.copy(pendingNoise = null) else it }
        }
    }

    fun cycleNoise() = setNoise(if (state.value.noise == Noise.ANC) Noise.TRANSPARENCY else Noise.ANC)

    fun setControl(id: Int, a: Int, b: Int = 0) {
        prefs.setControl(id, a, b)
        _state.update { it.copy(controls = it.controls + (id to (a to b))) }
        scope.launch { send(id, a, b) }
    }

    fun setStem(stem: Stem, action: StemAction) {
        prefs.setStem(stem, action)
        _state.update { it.copy(stems = it.stems + (stem to action)) }
        scope.launch { pushGestures() }
    }

    fun resetStems() {
        _state.value.stems.keys.forEach { prefs.setStem(it, it.press.default) }
        _state.update { it.copy(stems = prefs.stems()) }
        scope.launch { pushGestures() }
    }

    fun setEarPause(on: Boolean) {
        prefs.earPause = on
        _state.update { it.copy(earPause = on) }
        if (on) scope.launch { send(Ctl.EAR_DETECTION, 1) }
    }

    fun logEar(line: String) {
        Log.i(TAG, "ear: $line")
        val timed = "${LocalTime.now().truncatedTo(ChronoUnit.SECONDS)}  $line"
        _state.update { it.copy(earLog = (listOf(timed) + it.earLog).take(12)) }
    }

    fun setInCall(v: Boolean) {
        if (inCall == v) return
        inCall = v
        scope.launch { pushGestures() }
    }

    private suspend fun pushGestures() {
        send(Ctl.RAW_GESTURES, if (inCall) 0 else gestureMask(_state.value.stems))
    }

    fun setSpatial(on: Boolean = prefs.spatial, strength: Int = prefs.spatialStrength) {
        prefs.spatial = on; prefs.spatialStrength = strength
        updateSpatial { it.copy(on = on, strength = strength) }
    }

    fun updateSpatial(f: (SpatialState) -> SpatialState) = _state.update { it.copy(spatial = f(it.spatial)) }
}
