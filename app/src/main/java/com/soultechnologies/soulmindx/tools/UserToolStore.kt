package com.soultechnologies.soulmindx.tools

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.soultechnologies.soulmindx.core.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

private val Context.userToolsStore by preferencesDataStore(name = "soulmindx_user_tools")

/**
 * A tool the user adds himself, without rebuilding the app.
 *
 * [commandTemplate] is what the tool actually does: a shell command with `{argument}`
 * placeholders filled from the model's arguments. It runs through the same approval gate
 * as every built-in tool, so adding a tool never adds a way around his tap.
 */
@Serializable
data class UserTool(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val description: String,
    val parametersJson: String = """{"type":"object","properties":{}}""",
    val commandTemplate: String,
    val enabled: Boolean = true,
)

/**
 * The user's own tools, kept in DataStore so a restart keeps them.
 *
 * The registry reads [tools] when it builds a turn, so a tool he adds is offered to the
 * model on the very next message.
 */
class UserToolStore(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }
    private val _tools = MutableStateFlow<List<UserTool>>(emptyList())
    val tools: StateFlow<List<UserTool>> = _tools.asStateFlow()

    init {
        scope.launch {
            runCatching { load() }
                .onSuccess { _tools.value = it }
                .onFailure { AppLogger.warn("UserTools", "Could not read the saved tools", it) }
        }
    }

    private suspend fun load(): List<UserTool> {
        val raw = context.userToolsStore.data.first()[KEY] ?: return emptyList()
        return runCatching { json.decodeFromString<List<UserTool>>(raw) }.getOrDefault(emptyList())
    }

    private suspend fun persist(list: List<UserTool>) {
        context.userToolsStore.edit { it[KEY] = json.encodeToString(list) }
        _tools.value = list
    }

    /** Adds or replaces a tool by name, which is what the model sees. */
    suspend fun save(tool: UserTool): Result<Unit> = runCatching {
        require(tool.name.isNotBlank()) { "The tool needs a name." }
        require(tool.name.matches(Regex("[a-z][a-z0-9_]{1,48}"))) {
            "The name must be lowercase letters, digits and underscores, starting with a letter."
        }
        require(tool.commandTemplate.isNotBlank()) { "The tool needs a command to run." }
        require(BUILTIN_NAMES.none { it == tool.name }) { "${tool.name} is already a built-in tool." }
        val next = _tools.value.filterNot { it.name == tool.name || it.id == tool.id } + tool
        persist(next.sortedBy { it.name })
    }

    suspend fun remove(id: String) {
        persist(_tools.value.filterNot { it.id == id })
    }

    suspend fun setEnabled(id: String, enabled: Boolean) {
        persist(_tools.value.map { if (it.id == id) it.copy(enabled = enabled) else it })
    }

    private companion object {
        val KEY = stringPreferencesKey("tools")

        /** Names the app already ships, so a user tool cannot shadow one of them. */
        val BUILTIN_NAMES = setOf(
            "list_files", "read_file", "write_file", "create_folder", "delete_entry", "run_shell",
            "screen_read", "screen_tap", "screen_type", "screen_scroll",
        )
    }
}
