package app.podcontrol.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.podcontrol.*
import app.podcontrol.R

internal val Muted = Color(0xFFA9A89F)
internal val Good = Color(0xFF199E70)
private val Critical = Color(0xFFE66767)

private val Scheme = darkColorScheme(
    primary = Color(0xFF6DA7EC), onPrimary = Color(0xFF04203F),
    primaryContainer = Color(0xFF1C5CAB), onPrimaryContainer = Color.White,
    secondaryContainer = Color(0xFF1C3A5E), onSecondaryContainer = Color.White,
    background = Color(0xFF0D0D0D), onBackground = Color.White,
    surface = Color(0xFF0D0D0D), onSurface = Color.White, onSurfaceVariant = Muted,
    surfaceContainer = Color(0xFF1A1A19), surfaceContainerHigh = Color(0xFF262624), surfaceContainerHighest = Color(0xFF30302D),
    outline = Color(0xFF55544E), outlineVariant = Color(0xFF383835),
)

enum class Tab(val label: String, val icon: Int) {
    HOME("AirPods", R.drawable.ic_pods),
    BATTERY("Battery", R.drawable.ic_battery),
    BUTTONS("Buttons", R.drawable.ic_touch),
    SOUND("Spatial", R.drawable.ic_sound),
}

@Composable
fun App(state: PodsState, allowed: Boolean, askPermission: () -> Unit, start: Tab = Tab.HOME) {
    var tab by rememberSaveable { mutableStateOf(start) }
    MaterialTheme(Scheme) {
        Scaffold(bottomBar = {
            NavigationBar(containerColor = Scheme.surfaceContainer) {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = t == tab, onClick = { tab = t },
                        icon = { Icon(painterResource(t.icon), null, Modifier.size(22.dp)) },
                        label = { Text(t.label) },
                    )
                }
            }
        }) { pad ->
            key(tab) {
                Column(
                    Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    StatusHeader(state, allowed, askPermission)
                    when (tab) {
                        Tab.HOME -> HomeTab(state)
                        Tab.BATTERY -> BatteryTab(state)
                        Tab.BUTTONS -> ButtonsTab(state)
                        Tab.SOUND -> SoundTab(state)
                    }
                }
            }
        }
    }
}

internal fun Context.open(vararg intents: Intent) {
    for (i in intents) if (runCatching { startActivity(i) }.isSuccess) return
}

@Composable
private fun StatusHeader(s: PodsState, allowed: Boolean, askPermission: () -> Unit) {
    val context = LocalContext.current
    Column(Modifier.padding(horizontal = 4.dp, vertical = 8.dp)) {
        Text(s.name ?: "AirPods", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
        Text(
            when (s.link) {
                Link.READY -> "Connected"
                Link.CONNECTING -> "Connecting…"
                Link.FAILED -> "No control link"
                Link.OFF -> "Not connected"
            },
            color = if (s.link == Link.READY) Good else Muted,
        )
    }
    when {
        !allowed -> Section {
            Text("Bluetooth permission needed to talk to the AirPods.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(askPermission) { Text("Allow") }
                // After two refusals Android stops showing the dialog.
                TextButton({
                    context.open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                }) { Text("App settings") }
            }
        }
        s.error != null -> Section { Text(s.error, color = Critical) }
        s.link == Link.OFF -> Section {
            Text("Connect the AirPods in Bluetooth settings. First time: open the case, hold the back button until the light blinks white.")
            Button({ context.open(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }) { Text("Bluetooth settings") }
        }
    }
}

@Composable
internal fun Section(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Scheme.surfaceContainer).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (title != null) Text(title, style = MaterialTheme.typography.titleMedium)
        content()
    }
}

@Composable
internal fun Note(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = Muted)

@Composable
internal fun BatteryRings(s: PodsState) = Section {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        Part.entries.forEach { p ->
            val c = s.battery[p]
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(84.dp), contentAlignment = Alignment.Center) {
                    val color = when {
                        c == null || !c.present -> Scheme.outline
                        c.level <= 20 && !c.charging -> Critical
                        else -> Good
                    }
                    Canvas(Modifier.fillMaxSize().padding(4.dp)) {
                        val stroke = Stroke(7.dp.toPx(), cap = StrokeCap.Round)
                        drawArc(Scheme.surfaceContainerHighest, 0f, 360f, false, style = stroke)
                        if (c != null) drawArc(color, -90f, 3.6f * c.level, false, style = stroke)
                    }
                    Text(c?.let { "${it.level}%" } ?: "–", style = MaterialTheme.typography.titleLarge)
                }
                Text(p.label)
                Note(
                    when {
                        c == null -> "No data"
                        !c.present -> "Last seen"
                        c.charging -> "⚡ Charging"
                        c.level <= 20 -> "Low"
                        else -> "On battery"
                    }
                )
            }
        }
    }
}

@Composable
private fun HomeTab(s: PodsState) {
    BatteryRings(s)
    Section("Noise control") {
        val ready = s.link == Link.READY
        Noise.entries.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { m ->
                    val on = s.noise == m && s.pendingNoise == null
                    val pending = s.pendingNoise == m
                    Box(
                        Modifier.weight(1f).heightIn(min = 60.dp).clip(RoundedCornerShape(18.dp))
                            .background(if (on && ready) Scheme.primaryContainer else Scheme.surfaceContainerHigh)
                            .selectable(on, enabled = ready, role = Role.RadioButton) { Pods.setNoise(m) }
                            .padding(12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            if (pending) "${m.label}…" else m.label,
                            color = if (ready) Color.White else Muted, textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
        Note("Also in Quick Settings: edit panel, add \"Noise control\".")
    }
    Section("In-ear detection") {
        Toggle("Pause when a bud comes out", s.earPause) { Pods.setEarPause(it) }
        s.worn?.let { Text(listOf("Not in ear", "One bud in ear", "Both buds in ear")[it], color = Muted) }
        Note("Put it back within 10 minutes: music resumes.")
        var open by remember { mutableStateOf(false) }
        TextButton({ open = !open }) { Text(if (open) "Hide events" else "Show events") }
        if (open) Note(s.earLog.joinToString("\n").ifEmpty { "Nothing yet. Take a bud out." })
    }
}

@Composable
internal fun <T> Choice(label: String, options: List<Pair<T, String>>, selected: T, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { open = true }.heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f))
        Box {
            Text((options.find { it.first == selected }?.second ?: "Not set") + "  ▾", color = Scheme.primary)
            DropdownMenu(open, { open = false }) {
                options.forEach { (v, name) ->
                    DropdownMenuItem({ Text(name) }, { open = false; onPick(v) }, trailingIcon = { if (v == selected) Text("✓") })
                }
            }
        }
    }
}

@Composable
private fun ButtonsTab(s: PodsState) {
    var left by rememberSaveable { mutableStateOf(true) }
    fun ctl(id: Int) = s.controls[id]
    val hold = ctl(Ctl.HOLD_ACTION)

    Section {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            listOf(true to "Left", false to "Right").forEachIndexed { i, (v, name) ->
                SegmentedButton(left == v, { left = v }, SegmentedButtonDefaults.itemShape(i, 2)) { Text(name) }
            }
        }
        Press.entries.forEach { p ->
            Choice(p.label, StemAction.entries.map { it to it.label }, s.stems[Stem(left, p)] ?: p.default) {
                Pods.setStem(Stem(left, p), it)
            }
        }
        // Right bud is the first byte, left the second.
        Choice("Press and hold", listOf(1 to "Switch noise mode", 5 to "Assistant"), if (left) hold?.second else hold?.first) {
            val a = it ?: 1
            if (left) Pods.setControl(Ctl.HOLD_ACTION, hold?.first ?: 1, a)
            else Pods.setControl(Ctl.HOLD_ACTION, a, hold?.second ?: 1)
        }
        TextButton({ Pods.resetStems() }) { Text("Reset presses to default") }
        Note("Changed presses run through this app, so it must stay allowed in the background. Default ones run in the AirPods.")
    }

    Section("Press and hold switches between") {
        val mask = ctl(Ctl.HOLD_MODES)?.first ?: 0b0110
        Noise.entries.forEach { m ->
            val bit = when (m) { Noise.OFF -> 1; Noise.ANC -> 2; Noise.TRANSPARENCY -> 4; Noise.ADAPTIVE -> 8 }
            Toggle(m.label, mask and bit != 0) { on ->
                val new = if (on) mask or bit else mask and bit.inv()
                if (Integer.bitCount(new) >= 2) { // the AirPods need two modes to switch between
                    if (on && m == Noise.OFF) Pods.setControl(Ctl.ALLOW_OFF, 1)
                    Pods.setControl(Ctl.HOLD_MODES, new)
                }
            }
        }
        Note("Two at least.")
    }

    Section("More") {
        val speeds = listOf(0 to "Default", 1 to "Slower", 2 to "Slowest")
        Choice("Press speed", speeds, ctl(Ctl.PRESS_SPEED)?.first) { Pods.setControl(Ctl.PRESS_SPEED, it ?: 0) }
        Choice("Hold duration", listOf(0 to "Default", 1 to "Shorter", 2 to "Shortest"), ctl(Ctl.HOLD_DURATION)?.first) {
            Pods.setControl(Ctl.HOLD_DURATION, it ?: 0)
        }
        Choice("In a call, press once", listOf(3 to "Mute", 2 to "Hang up"), ctl(Ctl.CALLS)?.second) {
            Pods.setControl(Ctl.CALLS, 0, it ?: 3)
        }
        Toggle("Swipe stem for volume", ctl(Ctl.VOLUME_SWIPE)?.first == 1) { Pods.setControl(Ctl.VOLUME_SWIPE, if (it) 1 else 2) }
    }
}

@Composable
internal fun Toggle(label: String, on: Boolean, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(on, set)
    }
}

@Composable
private fun SoundTab(s: PodsState) {
    val context = LocalContext.current
    Section("Spatial effect") {
        Toggle("Wider sound", s.spatial.on) { Pods.setSpatial(on = it) }
        var level by remember(s.spatial.strength) { mutableFloatStateOf(s.spatial.strength.toFloat()) }
        Slider(level, { level = it }, valueRange = 0f..1000f, enabled = s.spatial.on,
            onValueChangeFinished = { Pods.setSpatial(strength = level.toInt()) })
        s.spatial.active?.let { Text(if (s.link == Link.OFF) "Starts when the AirPods connect" else it, color = Muted) }
        Note("The phone makes this effect, not the AirPods. The AirPods have no spatial switch to flip. No head tracking.")
    }
    Section("Phone spatial audio") {
        val sp = remember(s.link) {
            context.getSystemService(android.media.AudioManager::class.java)?.spatializer
        }
        Text(
            when {
                sp == null || !sp.isAvailable -> "Android spatial audio: not offered for this output"
                sp.isEnabled -> "Android spatial audio: on"
                else -> "Android spatial audio: off"
            }
        )
        Note("Samsung's Dolby Atmos works with any headphones. Android lets only you switch it, not an app. Use it or the effect above, not both.")
        Button({
            context.open(
                Intent(android.media.audiofx.AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL)
                    .putExtra(android.media.audiofx.AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
                    .putExtra(android.media.audiofx.AudioEffect.EXTRA_CONTENT_TYPE, android.media.audiofx.AudioEffect.CONTENT_TYPE_MUSIC),
                Intent(Settings.ACTION_SOUND_SETTINGS),
            )
        }) { Text("Open sound effects") }
    }
}
