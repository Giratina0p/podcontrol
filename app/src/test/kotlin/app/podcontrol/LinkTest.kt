package app.podcontrol

import android.bluetooth.BluetoothAdapter
import android.content.Context
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream

/** Runs the real connection code against stand-in AirPods. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LinkTest {
    private val battery = Aap.bytes(4, 0, 4, 0, 4, 0, 2, 4, 1, 80, 2, 1, 2, 1, 75, 2, 1)
    private val ear = Aap.bytes(4, 0, 4, 0, 6, 0, 0, 0)

    /** Real AirPods sometimes drop report requests. [ignore] says how many to drop. */
    private inner class FakePods(private val ignore: Int) : Channel {
        private val toApp = PipedOutputStream()
        override val input = PipedInputStream(toApp, 8192)
        var requests = 0
        private var answered = false
        override fun connect() = Unit
        override fun close() { toApp.close(); input.close() }
        private fun say(b: ByteArray) { toApp.write(b); toApp.flush() }
        override val output = object : OutputStream() {
            private val packet = ByteArrayOutputStream()
            override fun write(b: Int) = packet.write(b)
            override fun flush() {
                val p = packet.toByteArray(); packet.reset()
                if (p[0].toInt() == 0 && !answered) { answered = true; say(Aap.control(Ctl.NOISE, Noise.ANC.wire)) }
                else if (p[4].toInt() == 0x0F && ++requests > ignore) { say(battery); say(ear) }
                else if (p[4].toInt() == 0x09) say(p)
            }
        }
    }

    private val opened = mutableListOf<FakePods>()

    private fun connect(ignore: (Int) -> Int) {
        Pods.init(RuntimeEnvironment.getApplication() as Context)
        Pods.open = { FakePods(ignore(opened.size)).also(opened::add) }
        val device = BluetoothAdapter.getDefaultAdapter().getRemoteDevice("00:11:22:33:44:55")
        shadowOf(device).setConnected(true)
        Pods.start(device) {}
    }

    private fun waitFor(seconds: Int, what: () -> Boolean): Boolean {
        repeat(seconds * 20) { if (what()) return true; Thread.sleep(50) }
        return what()
    }

    private fun reports() = Pods.state.value.let { it.battery[Part.LEFT]?.present == true && it.worn == 2 }

    @After fun stop() = Pods.stop()

    @Test fun reportsArriveAtOnce() {
        connect { 0 }
        assertTrue(waitFor(5, ::reports))
        assertEquals(80, Pods.state.value.battery[Part.LEFT]?.level)
    }

    @Test fun earlyRequestIgnoredThenAskedAgain() {
        connect { 1 }
        assertTrue("noise control works", waitFor(5) { Pods.state.value.noise == Noise.ANC })
        assertTrue("battery and ear reports", waitFor(8, ::reports))
    }

    @Test fun deafChannelIsReopened() {
        connect { n -> if (n == 0) Int.MAX_VALUE else 0 }
        assertTrue(waitFor(25, ::reports))
        assertEquals(2, opened.size)
    }
}
