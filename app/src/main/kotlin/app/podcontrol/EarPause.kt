package app.podcontrol

/** Pauses when a bud comes out, resumes when it goes back in. Never starts music it did not see stop. */
class EarPause {
    enum class Do { PAUSE, PLAY }

    private var worn: Int? = null
    private var linkedAt = 0L
    private var lostAt: Long? = null
    /** Buds worn when we paused, and when that was. */
    private var paused: Pair<Int, Long>? = null

    fun linked(time: Long) {
        // A short radio drop while a bud is out must not lose the resume.
        if (lostAt?.let { time - it > SHORT_DROP } == true) paused = null
        lostAt = null
        worn = null
        linkedAt = time
    }

    fun lost(time: Long) { if (lostAt == null) lostAt = time }

    /** [playing]: music plays now, or stopped a moment ago because the bud came out. */
    fun onWorn(now: Int, playing: Boolean, time: Long): Do? {
        // The AirPods may stay silent until the first change. A late first report is that change.
        val before = worn ?: if (time - linkedAt > FIRST_REPORT && now < 2 && playing) now + 1 else null
        worn = now
        if (before != null && now < before) {
            if (!playing) return null
            // Second bud out while the pause still takes effect: keep waiting for both.
            val earlier = paused?.takeIf { time - it.second < PAUSE_SETTLES }?.first ?: 0
            paused = maxOf(before, earlier) to time
            return Do.PAUSE
        }
        val (target, at) = paused ?: return null
        if (now == before || now < target) return null
        paused = null
        return if (time - at <= RESUME_WITHIN) Do.PLAY else null
    }

    companion object {
        const val RESUME_WITHIN = 10 * 60_000L
        const val SHORT_DROP = 30_000L
        const val FIRST_REPORT = 5_000L
        const val PAUSE_SETTLES = 3_000L
    }
}
