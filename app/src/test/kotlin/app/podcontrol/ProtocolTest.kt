package app.podcontrol

import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalStdlibApi::class)
class ProtocolTest {
    private fun hex(s: String) = s.replace(" ", "").hexToByteArray()
    private val battery = hex("04000400040003 0201640201 0401630101 0801110201")

    @Test fun parsesCapturedBatteryPacket() {
        val e = Aap.parse(battery) as Aap.Event.Battery
        assertEquals(Cell(100, false, true), e.cells[Part.RIGHT])
        assertEquals(Cell(99, true, true), e.cells[Part.LEFT])
        assertEquals(Cell(17, false, true), e.cells[Part.CASE])
    }

    @Test fun missingCaseIsNotPresent() {
        val e = Aap.parse(hex("04000400040001 0801000401")) as Aap.Event.Battery
        assertFalse(e.cells[Part.CASE]!!.present)
    }

    @Test fun encodesNoiseMode() {
        assertArrayEquals(hex("0400040009000d02000000"), Aap.control(Ctl.NOISE, Noise.ANC.wire))
        assertArrayEquals(hex("0400040009001605010000"), Aap.control(Ctl.HOLD_ACTION, 5, 1))
    }

    @Test fun parsesStem() {
        assertEquals(Aap.Event.Stem(Press.DOUBLE, true), Aap.parse(hex("0400040019000601")))
        assertEquals(Aap.Event.Stem(Press.SINGLE, false), Aap.parse(hex("0400040019000502")))
    }

    @Test fun ignoresJunk() {
        assertNull(Aap.parse(hex("0102")))
        assertNull(Aap.parse(hex("040004001900ff01")))
        assertEquals(0, (Aap.parse(hex("04000400040005")) as Aap.Event.Battery).cells.size)
    }

    @Test fun framerSplitsAndJoins() {
        val noise = Aap.control(Ctl.NOISE, 3)
        val unknown = hex("040004001d0002d500")
        val stream = battery + unknown + noise
        assertEquals(3, Framer().feed(stream).size)
        val f = Framer()
        val got = f.feed(noise.copyOfRange(0, 6)) + f.feed(noise.copyOfRange(6, 11) + battery)
        assertEquals(2, got.size)
        assertArrayEquals(noise, got[0])
        assertArrayEquals(battery, got[1])
    }

    @Test fun framerSkipsGarbageAndSplitHeader() {
        val f = Framer()
        assertTrue(f.feed(hex("ffff0400")).isEmpty())
        assertArrayEquals(battery, f.feed(battery.copyOfRange(2, battery.size)).single())
    }

    @Test fun maskOnlyCoversChangedPresses() {
        val d = Press.entries.flatMap { p -> listOf(true, false).map { Stem(it, p) to p.default } }.toMap()
        assertEquals(0, gestureMask(d))
        assertEquals(2, gestureMask(d + (Stem(true, Press.DOUBLE) to StemAction.VOLUME_UP)))
        assertEquals(5, gestureMask(d + (Stem(true, Press.SINGLE) to StemAction.NONE) + (Stem(false, Press.TRIPLE) to StemAction.NOISE)))
    }
}

class InsightsTest {
    private val min = 60_000L
    private fun run(n: Int, start: Long = 0, from: Int = 100, mode: Noise = Noise.ANC) =
        (0..n).map { Sample(start + it * 6 * min, from - it, from - it, 50, false, false, mode) }

    @Test fun drainAndTimeLeft() {
        val s = run(10) // 1% per 6 min = 10%/h, down to 90
        val i = BatteryMath.insights(s, s.last().time)
        assertEquals(10.0, i.drain!!, 0.01)
        assertEquals(540, i.minutesLeft)
        assertEquals(10.0, i.fullChargeHours!!, 0.01)
        assertEquals(0, i.imbalance)
    }

    @Test fun gapsAndChargingDoNotCount() {
        val a = run(10)
        val b = run(10, start = 100 * 60 * min, from = 60)
        assertEquals(10.0, BatteryMath.insights(a + b, b.last().time).drain!!, 0.01)
        val charging = a.map { it.copy(leftCharging = true, rightCharging = true) }
        val i = BatteryMath.insights(charging, a.last().time)
        assertNull(i.drain); assertNull(i.minutesLeft)
    }

    @Test fun tooLittleDataSaysNothing() {
        assertNull(BatteryMath.insights(run(1), 6 * min).drain)
        assertNull(BatteryMath.insights(emptyList(), 0).drain)
    }

    @Test fun staleReadingHasNoTimeLeft() {
        val s = run(10)
        assertNull(BatteryMath.insights(s, s.last().time + 60 * min).minutesLeft)
    }

    @Test fun splitsByMode() {
        val i = BatteryMath.insights(run(10) + run(10, 100 * 60 * min, 80, Noise.OFF), 0)
        assertEquals(setOf(Noise.ANC, Noise.OFF), i.byMode.keys)
    }
}
