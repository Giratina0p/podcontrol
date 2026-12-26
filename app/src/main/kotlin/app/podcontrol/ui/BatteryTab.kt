package app.podcontrol.ui

import android.text.format.DateFormat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.podcontrol.*
import kotlinx.coroutines.delay
import java.util.Date
import java.util.Locale
import kotlin.math.abs

private val SeriesColor = mapOf(Part.LEFT to Color(0xFF3987E5), Part.RIGHT to Color(0xFFD95926), Part.CASE to Color(0xFF199E70))
private const val DAY = 24 * 3_600_000L

private fun Sample.level(p: Part) = when (p) { Part.LEFT -> left; Part.RIGHT -> right; Part.CASE -> case }

@Composable
internal fun BatteryTab(s: PodsState) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(s.samples) { while (true) { now = System.currentTimeMillis(); delay(60_000) } }
    val i = remember(s.samples, now) { BatteryMath.insights(s.samples, now) }

    BatteryRings(s)
    Section("Insights") {
        Stat("Listening time left", i.minutesLeft?.let { "${it / 60} h ${it % 60} min" })
        Stat("Drain now", i.drain?.let { "${fmt(it)} % per hour" })
        Stat("Full charge lasts about", i.fullChargeHours?.let { "${fmt(it)} h" })
        Stat("Left and right differ by", i.imbalance?.let {
            if (it == 0) "0 %" else "${abs(it)} % (${if (it > 0) "right" else "left"} lower)"
        })
        if (i.byMode.isNotEmpty()) {
            HorizontalDivider()
            Text("Average drain by noise mode", style = MaterialTheme.typography.titleSmall)
            i.byMode.forEach { (m, d) -> Stat(m.label, "${fmt(d)} % per hour") }
        }
        Note("Estimates from the last 14 days. They need about 15 minutes of listening first. New AirPods Pro 2 are rated up to 6 h with noise cancelling.")
    }
    val day = remember(s.samples, now) { s.samples.filter { it.time >= now - DAY } }
    Section("Last 24 hours") {
        if (day.size < 2) Note("No history yet. It fills while the AirPods are connected.")
        else {
            BatteryChart(day, now)
            Readings(day)
        }
    }
}

private fun fmt(d: Double) = String.format(Locale.getDefault(), "%.1f", d)

@Composable
private fun Stat(label: String, value: String?) = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Text(label, Modifier.weight(1f), color = Muted)
    Text(value ?: "Not enough data", color = if (value == null) Muted else Color.White)
}

@Composable
private fun BatteryChart(day: List<Sample>, now: Long) {
    val context = LocalContext.current
    val time = remember { DateFormat.getTimeFormat(context) }
    val measurer = rememberTextMeasurer()
    var picked by remember { mutableStateOf<Sample?>(null) }
    val shown = picked ?: day.last()
    val label = TextStyle(color = Muted, fontSize = 11.sp)
    val grid = MaterialTheme.colorScheme.outlineVariant
    val surface = MaterialTheme.colorScheme.surfaceContainer
    val start = now - DAY

    // Legend doubles as the readout for the touched moment.
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Part.entries.forEach { p ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).background(SeriesColor.getValue(p), CircleShape))
                Text("  ${p.label} ${shown.level(p)?.let { "$it%" } ?: "–"}", style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    Note(if (picked == null) "Latest reading, ${time.format(Date(shown.time))}. Drag on the chart for others." else time.format(Date(shown.time)))

    fun pick(x: Float, width: Int) {
        val t = start + (x / width * DAY).toLong()
        picked = day.minBy { abs(it.time - t) }
    }
    Canvas(
        Modifier.fillMaxWidth().height(180.dp)
            .pointerInput(day) { detectTapGestures { pick(it.x, size.width) } }
            .pointerInput(day) { detectHorizontalDragGestures { c, _ -> pick(c.position.x, size.width) } }
    ) {
        val bottom = size.height - 20.dp.toPx()
        val top = 8.dp.toPx()
        fun x(t: Long) = (t - start).toFloat() / DAY * size.width
        fun y(v: Int) = bottom - (bottom - top) * v / 100f
        listOf(0, 50, 100).forEach { v ->
            drawLine(grid, Offset(0f, y(v)), Offset(size.width, y(v)), 1.dp.toPx())
            if (v > 0) drawText(measurer, "$v%", Offset(0f, y(v) + 2.dp.toPx()), label)
        }
        listOf(18, 12, 6).forEach { h ->
            val t = now - h * 3_600_000L
            val m = measurer.measure(time.format(Date(t)), label)
            drawText(m, topLeft = Offset(x(t) - m.size.width / 2, bottom + 4.dp.toPx()))
        }
        // Case first, then left wider than right: when both buds match, both lines still show.
        listOf(Part.CASE to 2, Part.LEFT to 5, Part.RIGHT to 2).forEach { (p, width) ->
            val path = Path()
            var before: Sample? = null
            day.forEach { r ->
                val v = r.level(p)
                if (v != null) {
                    if (before == null || r.time - before.time > BatteryMath.MAX_GAP) path.moveTo(x(r.time), y(v))
                    else path.lineTo(x(r.time), y(v))
                }
                before = if (v == null) null else r
            }
            drawPath(path, SeriesColor.getValue(p), style = Stroke(width.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        picked?.let { r ->
            drawLine(Muted, Offset(x(r.time), top), Offset(x(r.time), bottom), 1.dp.toPx())
            Part.entries.forEach { p ->
                r.level(p)?.let {
                    drawCircle(surface, 6.dp.toPx(), Offset(x(r.time), y(it)))
                    drawCircle(SeriesColor.getValue(p), 4.dp.toPx(), Offset(x(r.time), y(it)))
                }
            }
        }
    }
}

@Composable
private fun Readings(day: List<Sample>) {
    var open by remember { mutableStateOf(false) }
    TextButton({ open = !open }) { Text(if (open) "Hide readings" else "Show readings") }
    if (!open) return
    val context = LocalContext.current
    val time = remember { DateFormat.getTimeFormat(context) }
    @Composable fun line(cells: List<String>, color: Color) = Row(Modifier.fillMaxWidth()) {
        cells.forEach { Text(it, Modifier.weight(1f), color = color, style = MaterialTheme.typography.bodySmall) }
    }
    line(listOf("Time") + Part.entries.map { it.label }, Muted)
    day.takeLast(30).asReversed().forEach { r ->
        line(listOf(time.format(Date(r.time))) + Part.entries.map { p -> r.level(p)?.let { "$it%" } ?: "–" }, Color.White)
    }
}
