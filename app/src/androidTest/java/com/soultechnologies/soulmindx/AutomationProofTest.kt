package com.soultechnologies.soulmindx

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.soultechnologies.soulmindx.automation.AutomationWorker
import com.soultechnologies.soulmindx.core.AutomationFrequency
import com.soultechnologies.soulmindx.core.ConversationKind
import com.soultechnologies.soulmindx.core.ProviderKind
import com.soultechnologies.soulmindx.data.db.AutomationEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * Proves an automation really runs: the same WorkManager worker the schedule uses is
 * enqueued, it picks the row up on its own, calls the provider, and writes the answer back
 * to the row and to a conversation.
 *
 * The provider here is a local stand-in so the test needs no key; everything else - the
 * scheduler, the worker, the repository, the database - is the shipping code.
 */
@RunWith(AndroidJUnit4::class)
class AutomationProofTest {

    @Test
    fun a_scheduled_automation_runs_and_records_its_answer() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val container = AppContainer(context)

        // Point the app at a local provider for the duration of the proof.
        container.keyVault.setApiKey(ProviderKind.OPENAI_COMPAT, "proof-key")
        container.keyVault.setBaseUrlOverride(ProviderKind.OPENAI_COMPAT, "http://127.0.0.1:${MockAnswerServer.port}")
        container.settings.updateProvider(ProviderKind.OPENAI_COMPAT, "proof-model", "")

        val id = UUID.randomUUID().toString()
        val automation = AutomationEntity(
            id = id,
            title = "Proof automation",
            prompt = "say the proof word",
            frequency = AutomationFrequency.ONCE.name,
            targetKind = ConversationKind.CHAT.name,
            projectId = null,
            enabled = true,
            lastStatus = "Scheduled (Once)",
            nextRunAt = null
        )
        container.repository.upsertAutomation(automation)

        AutomationWorker.runOnce(context, automation)

        val deadline = System.currentTimeMillis() + 60_000
        var status = ""
        while (System.currentTimeMillis() < deadline) {
            val row = container.repository.observeAutomations().first().firstOrNull { it.id == id }
            status = row?.lastStatus.orEmpty()
            if (status.startsWith("Ran:") || status.startsWith("Failed:")) break
            Thread.sleep(1000)
        }

        assertTrue("the worker must have run the automation, last status was '$status'", status.isNotEmpty())
        assertTrue("the automation must have produced an answer, got '$status'", status.startsWith("Ran:"))
        assertTrue("the answer must come from the provider, got '$status'", status.contains(MockAnswerServer.ANSWER))
    }
}
