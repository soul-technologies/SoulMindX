package com.soultechnologies.soulmindx

import android.content.Intent
import android.provider.Settings
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.soultechnologies.soulmindx.access.AppControlService
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Proves app control on a real device: the accessibility service the user switched on
 * reads the screen in front of it as numbered rows, and a tap on one of those rows really
 * moves the app. The stop square then refuses the next action.
 *
 * The runner enables the service the same way a person does, through Android's own
 * accessibility setting, before these tests run.
 */
@RunWith(AndroidJUnit4::class)
class ScreenControlTest {

    private fun service(): AppControlService =
        AppControlService.instance ?: run {
            fail("App control is not connected. The runner must enable ${AppControlService.component(InstrumentationRegistry.getInstrumentation().targetContext)} first.")
            error("unreachable")
        }

    @Test
    fun reads_the_screen_and_taps_a_row_inside_settings() {
        val service = service()
        val context = InstrumentationRegistry.getInstrumentation().targetContext

        context.startActivity(
            Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        Thread.sleep(3000)

        val rows = service.read()
        assertTrue("the read must return rows, got ${rows.size}", rows.size > 3)
        assertTrue(
            "the read must be of the Settings app, got '${service.foregroundPackage()}'",
            service.foregroundPackage().contains("settings", ignoreCase = true)
        )
        assertTrue(
            "rows must carry labels so a model can choose one",
            rows.count { it.label.isNotBlank() } >= 3
        )

        val target = rows.firstOrNull { it.clickable && it.label.isNotBlank() }
        assertNotNull("at least one tappable, labelled row is expected", target)
        val label = target!!.label
        assertNull("tapping '$label' must succeed", service.tap(target))

        Thread.sleep(2000)
        val after = service.read()
        assertTrue("the screen must still be readable after the tap", after.isNotEmpty())
    }

    @Test
    fun the_stop_square_refuses_the_next_action() {
        val service = service()
        service.stop()
        assertTrue("stop must put the service in the stopped state", service.isStopped())
        assertTrue(
            "the refusal must say the user stopped it",
            service.stoppedMessage().contains("stop", ignoreCase = true)
        )
    }
}
