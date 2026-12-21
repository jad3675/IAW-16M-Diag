package app.iaw16m.diag

import android.app.Application
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.activity.compose.setContent
import androidx.test.core.app.ApplicationProvider
import m16.core.SimEcu
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders the app's real screens to PNG files for the README, with the simulated ECU supplying the
 * data. Only runs when SCREENSHOT_DIR is set, so ordinary test runs do not rewrite the images:
 *
 *     SCREENSHOT_DIR=docs/screenshots ./gradlew :app:testDebugUnitTest --tests '*ScreenshotTest*'
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h892dp-420dpi")
class ScreenshotTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val dir: File? = System.getenv("SCREENSHOT_DIR")?.let { File(it).absoluteFile }

    private fun shot(name: String) {
        compose.waitForIdle()
        // Copy the window's pixels, the same way a screenshot is taken on a real device.
        val window = compose.activity.window
        val view = window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        var result = -1
        compose.runOnUiThread {
            PixelCopy.request(window, bitmap, { result = it }, Handler(Looper.getMainLooper()))
        }
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        check(result == PixelCopy.SUCCESS) { "screen copy failed with code $result" }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun waitFor(timeoutMs: Long = 20_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!cond() && System.currentTimeMillis() < end) Thread.sleep(50)
    }

    private fun tab(label: String) {
        compose.onAllNodesWithText(label, substring = true)[0].performClick()
        compose.waitForIdle()
    }

    @Test fun capture() {
        assumeTrue("SCREENSHOT_DIR not set", dir != null)
        dir!!.mkdirs()
        val vm = DiagViewModel(ApplicationProvider.getApplicationContext<Application>())
        compose.activity.setContent { App(vm, onShareLog = {}, onRecord = { vm.startRecording() }, onShareFile = { _, _ -> }, onLoadChip = {}) }
        shot("connect")

        val sim = SimEcu(lineEcho = true, testTimeScale = 0.3)
        // a chip with the diagnostic extension, so the Tests tab shows the screw and coil cards
        sim.screwPatch = true; sim.vertPatch = true; sim.screw = 0x70
        sim.powerOn()
        sim.engineRunning = true
        sim.riding = true
        vm.connectForTest(sim)
        waitFor { vm.ui.value.conn == Conn.CONNECTED && vm.ui.value.live != null }
        // let the simulated ride wander round the map so the heat map and surfaces have something in them
        val until = System.currentTimeMillis() + (System.getenv("SCREENSHOT_RIDE_SECONDS")?.toLongOrNull() ?: 60) * 1000
        while (System.currentTimeMillis() < until) { compose.waitForIdle(); Thread.sleep(200) }

        shot("live")
        compose.onNodeWithText("BATTERY").performClick()
        compose.waitForIdle(); Thread.sleep(600); compose.waitForIdle()
        shot("trace")
        compose.onNodeWithText("Close").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("INJECTOR").performClick()
        compose.waitForIdle(); Thread.sleep(600); compose.waitForIdle()
        shot("trace_injector")
        compose.onNodeWithText("Close").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.waitForIdle(); shot("settings")
        compose.onNodeWithText("Close").performClick()
        compose.waitForIdle()
        tab("Record"); shot("record")
        compose.runOnUiThread { vm.showSurface(true) }
        shot("surface")
        compose.runOnUiThread { vm.showSurface(false) }
        tab("Faults")
        compose.runOnUiThread { vm.readFaults() }
        waitFor(5_000) { vm.ui.value.faults != null }
        shot("faults")
        tab("Tests"); shot("tests")
        // throttle setup is checked with the engine stopped and the throttle on its idle stop
        sim.riding = false
        sim.engineRunning = false
        Thread.sleep(1500)
        compose.runOnUiThread { vm.showThrottle(true) }
        Thread.sleep(800)
        shot("throttle")
        compose.runOnUiThread { vm.showThrottle(false) }
        vm.disconnect()
    }
}

