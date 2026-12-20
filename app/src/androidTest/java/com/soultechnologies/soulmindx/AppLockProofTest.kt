package com.soultechnologies.soulmindx

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.soultechnologies.soulmindx.access.AppControlService
import com.soultechnologies.soulmindx.core.ProviderKind
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Proves the app lock is not decoration: with the switch on, launching the app shows the
 * lock screen and the app's own screens are not reachable until the device check passes.
 *
 * The screen is read through the app-control service, so this also shows the two features
 * working together on one device.
 */
@RunWith(AndroidJUnit4::class)
class AppLockProofTest {

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @After
    fun tearDown() = runBlocking {
        AppContainer(context).settings.updateAppLock(false)
    }

    @Test
    fun the_lock_screen_stands_in_front_of_the_app() = runBlocking {
        val container = AppContainer(context)
        container.settings.updateAppLock(true)

        val connected = AppControlService.instance
        if (connected == null) {
            fail("App control must be enabled by the runner")
            return@runBlocking
        }
        val service = connected
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
        if (launch == null) {
            fail("no launch intent")
            return@runBlocking
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        context.startActivity(launch)
        Thread.sleep(4000)

        val labels = service.read().map { it.label }
        val joined = labels.joinToString(" | ")
        assertTrue("the lock screen must be on screen, saw: $joined", joined.contains("locked", ignoreCase = true))
        assertTrue(
            "the app must not be usable behind the lock, saw: $joined",
            !joined.contains("New coding task") && !joined.contains("Start a conversation")
        )
    }
}
