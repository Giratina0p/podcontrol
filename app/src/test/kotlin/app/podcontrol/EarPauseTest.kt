package app.podcontrol

import app.podcontrol.EarPause.Do
import org.junit.Assert.*
import org.junit.Test

class EarPauseTest {
    private val e = EarPause()

    @Test fun parsesPacket() {
        fun ear(a: Int, b: Int) = Aap.parse(Aap.bytes(4, 0, 4, 0, 6, 0, a, b))
        assertEquals(Aap.Event.Ear(2), ear(0, 0))
        assertEquals(Aap.Event.Ear(1), ear(0, 1))
        assertEquals(Aap.Event.Ear(0), ear(1, 2))
    }

    @Test fun pausesThenResumes() {
        assertNull(e.onWorn(2, true, 0))
        assertEquals(Do.PAUSE, e.onWorn(1, true, 1))
        assertEquals(Do.PLAY, e.onWorn(2, false, 2))
        assertNull(e.onWorn(1, false, 3))
        assertNull(e.onWorn(2, false, 4))
    }

    @Test fun bothOutResumesOnlyWhenBothBack() {
        e.onWorn(2, true, 0); e.onWorn(1, true, 1)
        assertNull(e.onWorn(0, false, 2))
        assertNull(e.onWorn(1, false, 3))
        assertEquals(Do.PLAY, e.onWorn(2, false, 4))
    }

    @Test fun oneBudListeningWorks() {
        e.onWorn(1, true, 0)
        assertEquals(Do.PAUSE, e.onWorn(0, true, 1))
        assertEquals(Do.PLAY, e.onWorn(1, false, 2))
    }

    @Test fun neverStartsWhatItDidNotPause() {
        e.onWorn(0, false, 0)
        assertNull(e.onWorn(2, false, 1))
    }

    @Test fun noResumeAfterLongBreakOrReset() {
        e.onWorn(2, true, 0); e.onWorn(1, true, 1)
        assertNull(e.onWorn(2, false, 2 + EarPause.RESUME_WITHIN))
        e.linked(0); e.onWorn(2, true, 0); e.onWorn(1, true, 1)
        e.lost(2); e.linked(3 + EarPause.SHORT_DROP)
        assertNull(e.onWorn(2, false, 40_000))
    }

    @Test fun firstRemovalCountsWhenAirPodsWereSilent() {
        e.linked(0)
        assertEquals(Do.PAUSE, e.onWorn(1, true, 60_000))
        assertEquals(Do.PLAY, e.onWorn(2, false, 61_000))
    }

    @Test fun connectingWithOneBudDoesNotPause() {
        e.linked(0)
        assertNull(e.onWorn(1, true, 500))
    }

    @Test fun shortDropKeepsResume() {
        e.linked(0); e.onWorn(2, true, 0); e.onWorn(1, true, 1)
        e.lost(2_000); e.lost(3_000); e.linked(5_000)
        assertNull(e.onWorn(1, false, 5_100))
        assertEquals(Do.PLAY, e.onWorn(2, false, 6_000))
    }

    @Test fun bothOutQuicklyStillWaitsForBoth() {
        e.onWorn(2, true, 0); e.onWorn(1, true, 1_000)
        assertEquals(Do.PAUSE, e.onWorn(0, true, 1_500)) // pause not in effect yet
        assertNull(e.onWorn(1, false, 5_000))
        assertEquals(Do.PLAY, e.onWorn(2, false, 6_000))
    }
}
