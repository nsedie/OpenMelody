package dev.openmelody

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.core.graphics.createBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import dev.openmelody.protocol.Action
import dev.openmelody.protocol.Key
import dev.openmelody.protocol.Side
import dev.openmelody.protocol.Slot
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-xxhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MockAppTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun preview(name: String) {
        if (System.getenv("OPENMELODY_PREVIEWS") != "1") return
        val bitmap = ui.runOnIdle {
            val view = ui.activity.window.decorView
            createBitmap(view.width,view.height).also { view.draw(Canvas(it)) }
        }
        val file = File("build/previews/$name.png")
        file.parentFile?.mkdirs()
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
    }

    @Test fun openMockApplyPresetAndVisitAllTabs() {
        val app = ui.activity.melody
        assertFalse(app.session.value.demo)
        assertNull(app.session.value.buds.state.value.left.battery)
        if (app.nearby()) ui.onNodeWithContentDescription("Choose connection").performClick()
        ui.onNode(hasText("RFCOMM") and isSelected()).assertExists()
        ui.onNodeWithText("Mock").performClick()
        ui.onNodeWithText("Start simulator").performScrollTo().performClick()
        ui.onNodeWithText("Nord Buds 3 Pro").assertIsDisplayed()
        preview("Buds")
        ui.onNodeWithText("Touch").performClick()
        ui.onNodeWithText("Apply quick preset").assertIsEnabled().performClick()
        // The rollback snapshot is committed on IO and resumed on Android's main looper.
        ui.waitUntil(10000) {
            ShadowLooper.idleMainLooper()
            !app.session.value.controls.state.value.busy
        }
        val verdict = app.session.value.controls.state.value.message
        assertTrue(verdict,verdict.startsWith("Verified in Mock"))
        assertEquals(Action.PLAY_PAUSE,app.simulator.state.value.mappings[Key(Side.RIGHT,Slot.HOLD)])
        preview("Touch")
        ui.onNodeWithText("Sound").performClick()
        ui.onNodeWithText("PHONE EQ").assertIsDisplayed()
        preview("Sound")
        ui.onNodeWithText("A   Bypass").performScrollTo().performClick()
        ui.runOnIdle { assertFalse(app.dsp.state.value.settings.enabled) }
        ui.onNodeWithText("Tools").performClick()
        ui.onNodeWithText("Find my earbuds").assertIsDisplayed()
        preview("Tools")
        ui.onNodeWithText("Library").performClick()
        ui.onNodeWithText("JSON backup").assertExists()
        ui.onNodeWithText("Lab").performClick()
        ui.onNodeWithText("Developer Lab").assertIsDisplayed()
        preview("Lab")
        // [COMMUNITY-BASELINE-064414] Export the REGISTER header only.
        val report = diagnosticReport(app.simulator.state.value.copy(
            deviceId = "sensitive-device-id", firmware = "private-firmware",
            message = "sensitive-message", unknownSlots = listOf("private-rows")
        ), listOf("TX  AA 0C 00 00 00 85 41 05 00 00 B5 50 A0 69", "RX  private-token"))
        assertTrue(report.contains("AA 0C 00 00 00 85 41"))
        assertFalse(report.contains("B5 50 A0 69") || report.contains("private") || report.contains("sensitive"))
        ui.onNodeWithText("Choose connection").performClick()
        ui.onNodeWithText("RFCOMM").assertExists()
    }
}
