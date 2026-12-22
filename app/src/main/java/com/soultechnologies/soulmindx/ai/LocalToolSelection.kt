package com.soultechnologies.soulmindx.ai

/**
 * Which tools a phone sized model is given.
 *
 * The registry has about twenty tools, and every schema is prompt tokens on every round. On a
 * 1.7B with a 2048 token window that is most of the prompt spent on definitions, and the model
 * answers in words instead of calling anything. Liquid's own guidance for on-device models is
 * the same: three to eight well described tools, not the whole registry.
 *
 * Nothing is removed from the app. The cloud models still get every tool; only the on-device
 * turn is trimmed, and the tools it gets are the ones a person actually asks a phone for.
 */
object LocalToolSelection {

    const val LIMIT = 8

    fun chatOrder(): List<String> = listOf(
        "open_app",
        "screen_read",
        "screen_tap",
        "screen_type",
        "screen_back",
        "create_reminder",
        "set_reminder",
        "dial",
        "compose_message",
    )

    fun codeOrder(): List<String> = listOf(
        "list_files",
        "read_file",
        "write_file",
        "run_shell",
        "create_folder",
        "delete_entry",
    )

    /**
     * The preferred tools first, then whatever is left, cut to [limit]. A registry that already
     * fits is passed through untouched, in its own order.
     */
    fun select(specs: List<ToolSpec>, order: List<String>, limit: Int = LIMIT): List<ToolSpec> {
        if (specs.size <= limit) return specs
        val byName = specs.associateBy { it.name }
        val preferred = order.mapNotNull { byName[it] }
        val rest = specs.filterNot { it.name in order }
        return (preferred + rest).distinctBy { it.name }.take(limit)
    }
}
