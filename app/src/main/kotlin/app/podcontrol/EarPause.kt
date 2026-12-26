package app.podcontrol

/** Pauses when a bud comes out, resumes when it goes back in. Never starts music it did not pause. */
class EarPause {
    enum class Do { PAUSE, PLAY }

    private var worn: Int? = null
    /** Buds worn when we paused, and when that was. */
    private var paused: Pair<Int, Long>? = null

    fun reset() { worn = null; paused = null }

    fun onWorn(now: Int, playing: Boolean, time: Long): Do? {
        val before = worn
        worn = now
        if (before == null || now == before) return null
        if (now < before) {
            if (!playing) return null
            paused = before to time
            return Do.PAUSE
        }
        val (target, at) = paused ?: return null
        if (now < target) return null
        paused = null
        return if (time - at <= RESUME_WITHIN) Do.PLAY else null
    }

    companion object { const val RESUME_WITHIN = 10 * 60_000L }
}
