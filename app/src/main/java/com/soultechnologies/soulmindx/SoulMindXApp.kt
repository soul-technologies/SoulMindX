package com.soultechnologies.soulmindx

import android.app.Application
import com.soultechnologies.soulmindx.core.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class SoulMindXApp : Application() {
    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // The alarm is the trigger; this is what catches it when it does not fire.
        com.soultechnologies.soulmindx.reminder.ReminderSweepWorker.ensureScheduled(this)
        appScope.launch {
            runCatching {
                container.repository.ensureSeeded()
            }.onFailure { err ->
                AppLogger.error("SoulMindXApp", "Failed seeding starter workspace", err)
            }
        }
    }
}
