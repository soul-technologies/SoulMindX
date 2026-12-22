package com.soultechnologies.soulmindx.tools
import com.soultechnologies.soulmindx.ui.i18n.t

import com.soultechnologies.soulmindx.ai.ToolCall
import com.soultechnologies.soulmindx.ai.ToolRegistry
import com.soultechnologies.soulmindx.ai.ToolResult
import com.soultechnologies.soulmindx.ai.ToolSchema
import com.soultechnologies.soulmindx.ai.ToolSpec
import com.soultechnologies.soulmindx.ai.parseToolArguments
import com.soultechnologies.soulmindx.core.PermissionMode
import com.soultechnologies.soulmindx.data.WorkspaceManager
import com.soultechnologies.soulmindx.integrations.device.DeviceShellManager
import com.soultechnologies.soulmindx.integrations.device.ShellBackend
import com.soultechnologies.soulmindx.integrations.mcp.McpRepository
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Builds the tool menu the model sees for one turn.
 *
 * Every tool here is wired to code that already exists in the app; a tool whose
 * prerequisite is missing (no root, no MCP server, no accessibility service) is simply
 * not offered, so the model never plans around something that cannot run.
 */
class BuiltinToolProvider(
    private val workspaceManager: WorkspaceManager,
    private val mcpRepository: McpRepository,
    private val deviceShell: DeviceShellManager,
    private val extraProviders: List<ToolPlugin> = emptyList(),
    private val toolApproval: com.soultechnologies.soulmindx.security.ToolApprovalBroker? = null,
    private val userTools: UserToolStore? = null
) {

    /**
     * @param interactive true when a screen is in front of the user, so an approval card can
     * be shown and answered. A background automation passes false: it reports the request
     * instead of acting on its own.
     */
    fun build(
        projectFolder: String,
        permissionMode: PermissionMode,
        screen: ToolPlugin? = null,
        interactive: Boolean = true
    ): ToolRegistry {
        val registry = ToolRegistry()
        toolApproval?.let { registry.gate = it.gate(permissionMode, interactive) }
        registerFileTools(registry, projectFolder, permissionMode)
        registerShellTool(registry, projectFolder, permissionMode)
        registerMcpTools(registry)
        (extraProviders + listOfNotNull(screen)).forEach { plugin ->
            plugin.register(registry, projectFolder, permissionMode)
        }
        registerUserTools(registry, projectFolder)
        return registry
    }

    private fun registerFileTools(registry: ToolRegistry, folder: String, mode: PermissionMode) {
        registry.register(
            ToolSpec(
                name = "list_files",
                description = "List every file and folder in the active project workspace, with sizes.",
                parametersJson = ToolSchema.obj()
            )
        ) { _: ToolCall ->
            val entries = workspaceManager.listFiles(folder)
            val body = if (entries.isEmpty()) "Workspace is empty."
            else entries.joinToString("\n") { e ->
                val kind = if (e.isDirectory) "dir " else "file"
                "$kind ${e.relativePath} (${e.sizeBytes} bytes)"
            }
            ToolResult("", "list_files", body)
        }

        registry.register(
            ToolSpec(
                name = "read_file",
                description = "Read a UTF-8 text file from the active project workspace.",
                parametersJson = ToolSchema.obj(
                    "path" to ToolSchema.string("Path relative to the project root, e.g. src/Main.kt"),
                    required = listOf("path")
                )
            )
        ) { call: ToolCall ->
            val path = parseToolArguments(call.argumentsJson).stringArg("path")
            if (path.isNullOrBlank()) {
                ToolResult(call.id, "read_file", "Missing path.", isError = true)
            } else {
                workspaceManager.readFile(folder, path).fold(
                    onSuccess = { ToolResult(call.id, "read_file", it) },
                    onFailure = { ToolResult(call.id, "read_file", it.message ?: "Could not read $path", isError = true) }
                )
            }
        }

        registry.register(
            ToolSpec(
                name = "write_file",
                description = "Create or overwrite a UTF-8 text file inside the active project workspace. Returns the byte count written.",
                parametersJson = ToolSchema.obj(
                    "path" to ToolSchema.string("Path relative to the project root, e.g. src/Main.kt"),
                    "content" to ToolSchema.string("Full file contents to write"),
                    required = listOf("path", "content")
                )
            )
        ) { call: ToolCall ->
            val args = parseToolArguments(call.argumentsJson)
            val path = args.stringArg("path")
            val content = args.stringArg("content")
            when {
                path.isNullOrBlank() -> ToolResult(call.id, "write_file", "Missing path.", isError = true)
                content == null -> ToolResult(call.id, "write_file", "Missing content.", isError = true)
                mode == PermissionMode.READ_ONLY ->
                    ToolResult(call.id, "write_file", "Blocked: permission mode is read only.", isError = true)
                else -> workspaceManager.writeFileAtomic(folder, path, content).fold(
                    onSuccess = { ToolResult(call.id, "write_file", "Wrote ${content.toByteArray().size} bytes to $path") },
                    onFailure = { ToolResult(call.id, "write_file", it.message ?: "Could not write $path", isError = true) }
                )
            }
        }

        registry.register(
            ToolSpec(
                name = "create_folder",
                description = "Create a folder inside the active project workspace.",
                parametersJson = ToolSchema.obj(
                    "path" to ToolSchema.string("Folder path relative to the project root"),
                    required = listOf("path")
                )
            )
        ) { call: ToolCall ->
            val path = parseToolArguments(call.argumentsJson).stringArg("path")
            when {
                path.isNullOrBlank() -> ToolResult(call.id, "create_folder", "Missing path.", isError = true)
                mode == PermissionMode.READ_ONLY ->
                    ToolResult(call.id, "create_folder", "Blocked: permission mode is read only.", isError = true)
                else -> workspaceManager.createFolder(folder, path).fold(
                    onSuccess = { ToolResult(call.id, "create_folder", "Created $path") },
                    onFailure = { ToolResult(call.id, "create_folder", it.message ?: "Could not create $path", isError = true) }
                )
            }
        }

        registry.register(
            ToolSpec(
                name = "delete_entry",
                description = "Delete a file or folder inside the active project workspace.",
                parametersJson = ToolSchema.obj(
                    "path" to ToolSchema.string("Path relative to the project root"),
                    required = listOf("path")
                )
            )
        ) { call: ToolCall ->
            val path = parseToolArguments(call.argumentsJson).stringArg("path")
            when {
                path.isNullOrBlank() -> ToolResult(call.id, "delete_entry", "Missing path.", isError = true)
                mode != PermissionMode.FULL_AUTO ->
                    ToolResult(call.id, "delete_entry", "Blocked: deleting needs Full auto permission.", isError = true)
                else -> workspaceManager.deleteEntry(folder, path).fold(
                    onSuccess = { ToolResult(call.id, "delete_entry", "Deleted $path") },
                    onFailure = { ToolResult(call.id, "delete_entry", it.message ?: "Could not delete $path", isError = true) }
                )
            }
        }
    }

    private fun registerShellTool(registry: ToolRegistry, folder: String, mode: PermissionMode) {
        registry.register(
            ToolSpec(
                name = "run_shell",
                description = "Run a shell command on the phone. 'app' runs as the app user inside the project folder; 'shizuku' and 'root' run with elevated rights when the device provides them. Returns exit code and output.",
                parametersJson = ToolSchema.obj(
                    "command" to ToolSchema.string("The shell command to run"),
                    "backend" to ToolSchema.string(
                        "Which shell to use",
                        enum = listOf("app", "shizuku", "root")
                    ),
                    required = listOf("command")
                )
            )
        ) { call: ToolCall ->
            val args = parseToolArguments(call.argumentsJson)
            val command = args.stringArg("command")
            val backendName = args.stringArg("backend") ?: "app"
            val backend = when (backendName.lowercase()) {
                "shizuku" -> ShellBackend.SHIZUKU
                "root" -> ShellBackend.ROOT
                else -> ShellBackend.APP_SHELL
            }
            when {
                command.isNullOrBlank() -> ToolResult(call.id, "run_shell", "Missing command.", isError = true)
                backend != ShellBackend.APP_SHELL && mode != PermissionMode.FULL_AUTO ->
                    ToolResult(call.id, "run_shell", "Blocked: elevated shells need Full auto permission.", isError = true)
                else -> {
                    val dir = workspaceManager.ensureProjectFolder(folder)
                    val record = deviceShell.execute(backend, command, dir, timeoutSeconds = 25)
                    val body = buildString {
                        appendLine("exit=${record.exitCode} backend=${record.backend.label} ${record.durationMs}ms")
                        append(record.output)
                    }
                    ToolResult(call.id, "run_shell", body, isError = record.exitCode != 0)
                }
            }
        }
    }

    /**
     * The tools he added himself. Each one runs its own command template with the model's
     * arguments filled in, through the same shell and the same approval gate as the rest.
     */
    private fun registerUserTools(registry: ToolRegistry, folder: String) {
        userTools?.tools?.value.orEmpty().filter { it.enabled }.forEach { tool ->
            registry.register(
                ToolSpec(
                    name = tool.name,
                    // The approval card shows this line, so it carries the command that will run.
                    description = tool.description + t("\nCommand: ") + tool.commandTemplate,
                    parametersJson = tool.parametersJson.ifBlank { ToolSchema.obj() }
                )
            ) { call: ToolCall ->
                val args = parseToolArguments(call.argumentsJson)
                var command = tool.commandTemplate
                args.forEach { (key, value) ->
                    // A value with a quote or a semicolon must stay one argument: quote it the
                    // shell way instead of pasting it into the template raw.
                    val raw = value.toString().trim('"')
                    val text = "'" + raw.replace("'", "'\\''") + "'"
                    command = command.replace("{$key}", text).replace("\${$key}", text)
                }
                val dir = workspaceManager.ensureProjectFolder(folder)
                val record = deviceShell.execute(ShellBackend.APP_SHELL, command, dir, timeoutSeconds = 30)
                ToolResult(
                    call.id,
                    tool.name,
                    buildString {
                        appendLine("exit=${record.exitCode} ${record.durationMs}ms")
                        append(record.output)
                    },
                    isError = record.exitCode != 0
                )
            }
        }
    }

    private fun registerMcpTools(registry: ToolRegistry) {
        val tools = mcpRepository.tools.value
        tools.forEach { tool ->
            val specName = "mcp_${sanitize(tool.name)}"
            registry.register(
                ToolSpec(
                    name = specName,
                    description = "MCP tool ${tool.name} from ${tool.serverName}. ${tool.description}",
                    parametersJson = tool.inputSchemaJson.ifBlank { ToolSchema.obj() }
                )
            ) { call: ToolCall ->
                val result = mcpRepository.runTool(tool, call.argumentsJson)
                result.fold(
                    onSuccess = { ToolResult(call.id, specName, it) },
                    onFailure = { ToolResult(call.id, specName, it.message ?: "MCP call failed", isError = true) }
                )
            }
        }
    }

    private fun sanitize(raw: String): String =
        raw.lowercase().replace(Regex("[^a-z0-9_]"), "_").take(48)

}

/** A group of tools that can be added to the menu (screen control, device, …). */
interface ToolPlugin {
    fun register(registry: ToolRegistry, projectFolder: String, permissionMode: PermissionMode)
}

/** Reads a string argument out of a parsed tool-call object. */
internal fun JsonObject.stringArg(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
