package app.podcontrol

/** Apple accessory protocol, as spoken over classic L2CAP PSM 0x1001. Pure Kotlin: no Android. */
object Aap {
    const val PSM = 0x1001
    const val UUID = "74ec2172-0bad-4d01-8f77-997b2be0722a"

    private const val OP_BATTERY = 0x04
    private const val OP_EAR = 0x06
    private const val OP_CONTROL = 0x09
    private const val OP_NOTIFY = 0x0F
    private const val OP_STEM = 0x19
    private const val OP_FEATURES = 0x4D

    private val HEADER = bytes(0x04, 0x00, 0x04, 0x00)

    fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    fun handshake(variant: Int) =
        bytes(0, 0, 4, 0, 1, 0, variant, 0, 0, 0, 0, 0, 0, 0, 0, 0)

    /** Unlocks Adaptive mode. */
    fun features() = HEADER + bytes(OP_FEATURES, 0, 0xD7, 0, 0, 0, 0, 0, 0, 0)

    fun requestNotifications() = HEADER + bytes(OP_NOTIFY, 0, 0xFF, 0xFF, 0xFF, 0xFF)

    fun control(id: Int, a: Int, b: Int = 0) = HEADER + bytes(OP_CONTROL, 0, id, a, b, 0, 0)

    sealed interface Event {
        data class Battery(val cells: Map<Part, Cell>) : Event
        data class Control(val id: Int, val a: Int, val b: Int) : Event
        data class Stem(val press: Press, val left: Boolean) : Event
        /** How many buds are in an ear, 0 to 2. */
        data class Ear(val worn: Int) : Event
    }

    fun parse(p: ByteArray): Event? {
        if (p.size < 7 || !headerAt(p, 0)) return null
        fun u(i: Int) = p[i].toInt() and 0xFF
        return when (u(4)) {
            OP_BATTERY -> {
                val cells = mutableMapOf<Part, Cell>()
                for (n in 0 until u(6)) {
                    val o = 7 + n * 5
                    if (o + 5 > p.size) break
                    val part = Part.entries.find { it.wire == u(o) } ?: continue
                    val level = u(o + 2)
                    val present = u(o + 3) != 4 && level <= 100
                    cells[part] = Cell(level.coerceAtMost(100), u(o + 3) == 1, present)
                }
                Event.Battery(cells)
            }
            OP_EAR -> if (p.size >= 8) Event.Ear((6..7).count { u(it) == 0 }) else null
            OP_CONTROL -> if (p.size >= 9) Event.Control(u(6), u(7), u(8)) else null
            OP_STEM -> {
                if (p.size < 8) return null
                val press = Press.entries.find { it.wire == u(6) } ?: return null
                Event.Stem(press, left = u(7) == 1)
            }
            else -> null
        }
    }

    internal fun headerAt(b: ByteArray, i: Int) =
        i + 4 <= b.size && (0..3).all { b[i + it] == HEADER[it] }

    /** Total frame length, 0 if more bytes are needed to tell, -1 if the opcode has no fixed length. */
    internal fun frameLength(b: ByteArray): Int {
        if (b.size < 5) return 0
        return when (b[4].toInt() and 0xFF) {
            OP_CONTROL -> 11
            OP_EAR, OP_STEM -> 8
            OP_BATTERY -> if (b.size < 7) 0 else 7 + (b[6].toInt() and 0xFF) * 5
            else -> -1
        }
    }
}

/** One socket read may hold several packets, or part of one. */
class Framer {
    private var buf = ByteArray(0)

    fun feed(chunk: ByteArray): List<ByteArray> {
        buf += chunk
        val out = mutableListOf<ByteArray>()
        while (true) {
            val start = nextHeader(0)
            if (start < 0) {
                buf = buf.copyOfRange((buf.size - 3).coerceAtLeast(0), buf.size)
                return out
            }
            if (start > 0) buf = buf.copyOfRange(start, buf.size)
            var len = Aap.frameLength(buf)
            if (len == -1) {
                // Unknown opcode: it ends at the next header, or with this read.
                val next = nextHeader(4)
                len = if (next < 0) buf.size else next
            }
            if (len == 0 || buf.size < len) return out
            out += buf.copyOfRange(0, len)
            buf = buf.copyOfRange(len, buf.size)
        }
    }

    private fun nextHeader(from: Int): Int =
        (from..buf.size - 4).firstOrNull { Aap.headerAt(buf, it) } ?: -1
}

enum class Part(val wire: Int, val label: String) { LEFT(4, "Left"), RIGHT(2, "Right"), CASE(8, "Case") }

/** [present] false means out of reach: [level] is then the last one seen. */
data class Cell(val level: Int, val charging: Boolean, val present: Boolean)

enum class Noise(val wire: Int, val label: String) {
    ANC(2, "Noise cancel"), TRANSPARENCY(3, "Transparency"), ADAPTIVE(4, "Adaptive"), OFF(1, "Off");

    companion object {
        fun of(wire: Int?) = entries.find { it.wire == wire }
    }
}

enum class Press(val wire: Int, val label: String, val bit: Int, val default: StemAction) {
    SINGLE(5, "Press once", 1, StemAction.PLAY_PAUSE),
    DOUBLE(6, "Press twice", 2, StemAction.NEXT),
    TRIPLE(7, "Press three times", 4, StemAction.PREVIOUS),
}

enum class StemAction(val label: String) {
    PLAY_PAUSE("Play / pause"),
    NEXT("Next track"),
    PREVIOUS("Previous track"),
    VOLUME_UP("Volume up"),
    VOLUME_DOWN("Volume down"),
    MUTE("Mute media"),
    NOISE("Switch noise mode"),
    NONE("Do nothing"),
}

data class Stem(val left: Boolean, val press: Press)

/**
 * Press types this app must handle itself. Default ones stay with the AirPods, so they keep
 * working when the app is not running.
 */
fun gestureMask(map: Map<Stem, StemAction>): Int =
    map.entries.filter { it.value != it.key.press.default }.fold(0) { m, e -> m or e.key.press.bit }

object Ctl {
    const val EAR_DETECTION = 0x0A // 1 = on, 2 = off
    const val NOISE = 0x0D
    const val HOLD_ACTION = 0x16 // right, left: 1 = noise control, 5 = assistant
    const val PRESS_SPEED = 0x17
    const val HOLD_DURATION = 0x18
    const val HOLD_MODES = 0x1A // bits: off 1, ANC 2, transparency 4, adaptive 8
    const val CALLS = 0x24 // second byte: 3 = once mutes, 2 = once hangs up
    const val VOLUME_SWIPE = 0x25
    const val ALLOW_OFF = 0x34
    const val RAW_GESTURES = 0x39
}
