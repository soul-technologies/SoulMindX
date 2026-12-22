package com.soultechnologies.soulmindx.ui.screens.integrations

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.soultechnologies.soulmindx.integrations.local.LocalSelfTest
import com.soultechnologies.soulmindx.ui.i18n.t
import com.soultechnologies.soulmindx.ui.i18n.tf
import com.soultechnologies.soulmindx.ui.viewmodel.IntegrationsViewModel

/**
 * The answer he asked for, in one tap: can the model on this phone call a tool, which tool, did
 * the arguments come through, and how fast was it. No log reading, no settings digging.
 */
@Composable
fun LocalSelfTestCard(viewModel: IntegrationsViewModel, hasModels: Boolean = true) {
    val running by viewModel.selfTestRunning.collectAsStateWithLifecycle()
    val result by viewModel.selfTest.collectAsStateWithLifecycle()
    val model by viewModel.activeModel.collectAsStateWithLifecycle()

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth().testTag("local_self_test_card")
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(t("Can this model call tools?"), style = MaterialTheme.typography.titleMedium)
            Text(
                t("One short prompt, sent to the model you have loaded, asking it to call a test tool that only repeats text. Nothing is carried out on your phone and nothing needs your approval."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(2.dp))
            Button(
                onClick = { viewModel.runLocalSelfTest() },
                // A button that can only fail is worse than a button that says why it is off:
                // with no model imported there is nothing to test.
                enabled = !running && hasModels && model.isNotBlank(),
                modifier = Modifier.fillMaxWidth().testTag("local_self_test_run")
            ) {
                Text(if (running) t("Testing the model…") else t("Test this model now"))
            }
            if (!hasModels) {
                Text(
                    t("Import a model first, then this button will test it."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            result?.let { answer ->
                Spacer(Modifier.height(6.dp))
                when (answer.outcome) {
                    LocalSelfTest.Outcome.CALLED -> {
                        Text(
                            tf("The model asked for the %s tool.", answer.tool),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            if (answer.argumentsOk) {
                                tf("The arguments came through: %s", answer.arguments)
                            } else {
                                t("The call came without the text argument, so the app would have refused it rather than run it half filled.")
                            },
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            tf("%.1f seconds, and %.1f tokens a second once it started writing.", answer.seconds, answer.decodePerSecond),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    LocalSelfTest.Outcome.NO_CALL -> {
                        Text(
                            t("The model did not ask for a tool. It answered in words instead:"),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                        if (answer.said.isNotBlank()) {
                            Text(answer.said, style = MaterialTheme.typography.bodySmall)
                        }
                        Text(
                            tf("%.1f seconds, and %.1f tokens a second once it started writing.", answer.seconds, answer.decodePerSecond),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    LocalSelfTest.Outcome.ERROR -> Text(
                        tf("The test could not run: %s", answer.error),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}
