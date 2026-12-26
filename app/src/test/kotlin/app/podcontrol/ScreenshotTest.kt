package app.podcontrol

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import app.podcontrol.ui.App
import app.podcontrol.ui.Tab
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Renders each tab with demo data into build/screens. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h1300dp-420dpi")
class ScreenshotTest(private val tab: Tab) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun tabs() = Tab.entries.map { arrayOf(it) }
    }

    @get:Rule val rule = createComposeRule()

    @Test fun render() {
        val now = System.currentTimeMillis()
        val min = 60_000L
        val samples = (0..60).map { i ->
            Sample(now - 20 * 60 * min + i * 5 * min, 100 - i, 100 - i, null, false, false, Noise.ANC)
        } + (0..30).map { i ->
            Sample(now - 150 * min + i * 5 * min, 92 - i, 95 - i, 64, false, false, if (i < 15) Noise.ANC else Noise.TRANSPARENCY)
        }
        val state = PodsState(
            link = Link.READY, worn = 2, name = "AirPods Pro",
            battery = mapOf(Part.LEFT to Cell(62, false, true), Part.RIGHT to Cell(65, false, true), Part.CASE to Cell(64, false, false)),
            controls = mapOf(Ctl.NOISE to (2 to 0), Ctl.HOLD_ACTION to (1 to 5), Ctl.HOLD_MODES to (6 to 0), Ctl.CALLS to (0 to 3), Ctl.VOLUME_SWIPE to (1 to 0), Ctl.PRESS_SPEED to (0 to 0), Ctl.HOLD_DURATION to (0 to 0)),
            samples = samples, spatial = SpatialState(true, 700, "Active on all media"),
            stems = mapOf(Stem(true, Press.DOUBLE) to StemAction.VOLUME_UP),
        )
        rule.setContent { App(state, true, {}, tab) }
        val out = File("build/screens").apply { mkdirs() }
        rule.onRoot().captureToImage().asAndroidBitmap()
            .compress(Bitmap.CompressFormat.PNG, 100, File(out, "${tab.name}.png").outputStream())
    }
}
