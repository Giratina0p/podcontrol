package app.podcontrol

/** One battery reading. Levels are null when that part was out of reach. */
data class Sample(
    val time: Long,
    val left: Int?, val right: Int?, val case: Int?,
    val leftCharging: Boolean, val rightCharging: Boolean,
    val noise: Noise?,
)

data class Insights(
    /** Percent per hour. */
    val drain: Double?,
    val minutesLeft: Int?,
    val fullChargeHours: Double?,
    val byMode: Map<Noise, Double>,
    /** Left minus right. */
    val imbalance: Int?,
)

object BatteryMath {
    private const val HOUR = 3_600_000.0
    /** Readings come at least every 5 minutes while linked. A longer hole is a disconnect. */
    const val MAX_GAP = 12 * 60_000L
    private const val RECENT = 2 * 3_600_000L
    private const val MIN_HOURS = 0.25

    private class Usage(var drop: Double = 0.0, var hours: Double = 0.0) {
        /** Too little data gives nonsense rates, so say nothing. */
        val rate get() = if (hours >= MIN_HOURS && drop >= 2) drop / hours else null
    }

    fun insights(samples: List<Sample>, now: Long): Insights {
        val all = Usage()
        val recent = Usage()
        val modes = mutableMapOf<Noise, Usage>()
        samples.zipWithNext { a, b ->
            val dt = b.time - a.time
            if (dt <= 0 || dt > MAX_GAP) return@zipWithNext
            fun bud(from: Int?, to: Int?, charging: Boolean) {
                if (from == null || to == null || charging || to > from) return
                val targets = listOfNotNull(
                    all,
                    recent.takeIf { a.time >= now - RECENT },
                    a.noise?.let { modes.getOrPut(it) { Usage() } },
                )
                targets.forEach { it.drop += from - to; it.hours += dt / HOUR }
            }
            bud(a.left, b.left, a.leftCharging || b.leftCharging)
            bud(a.right, b.right, a.rightCharging || b.rightCharging)
        }
        val drain = recent.rate ?: all.rate
        val last = samples.lastOrNull()?.takeIf { now - it.time <= MAX_GAP }
        val inUse = last?.let {
            listOfNotNull(it.left.takeIf { _ -> !last.leftCharging }, it.right.takeIf { _ -> !last.rightCharging })
        }.orEmpty()
        return Insights(
            drain = drain,
            minutesLeft = if (drain != null && inUse.isNotEmpty()) (inUse.min() / drain * 60).toInt() else null,
            fullChargeHours = all.rate?.let { 100 / it },
            byMode = modes.mapNotNull { (m, u) -> u.rate?.let { m to it } }.toMap(),
            imbalance = if (last?.left != null && last.right != null) last.left - last.right else null,
        )
    }
}
