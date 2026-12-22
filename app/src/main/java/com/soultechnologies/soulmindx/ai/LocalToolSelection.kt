package com.soultechnologies.soulmindx.ai

/**
 * Which tools a phone sized model is given.
 *
 * The registry has about twenty tools, and every schema is prompt tokens on every round. On a
 * 1.7B with a 2048 token window that is most of the prompt spent on definitions, and the model
 * answers in words instead of calling anything. Liquid's own guidance for on-device models is
 * the same: three to eight well described tools, not the whole registry.
 *
 * So the set follows the request. A keyword and intent match against each tool's name and
 * description picks the few that could serve what he just asked, and when nothing matches it
 * falls back to the eight that cover a phone. The bias is deliberate: adding a tool the request
 * did not need costs a few prompt tokens, while leaving one out makes the model say it cannot do
 * something the app can, which is worse.
 *
 * Nothing is removed from the app. Cloud models still get every tool; only the on-device turn is
 * trimmed.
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
     * The words that mean a tool, in both languages he uses. Matching is on stems and on whole
     * words, so "opening" and "افتح" both land on open_app. A tool missing from this map is
     * still matched by its own name and description, which is what carries MCP and user tools.
     */
    private val words: Map<String, List<String>> = mapOf(
        "open_app" to listOf("open", "launch", "start", "run app", "app", "افتح", "شغل", "برنامج", "تطبيق"),
        "dial" to listOf("call", "dial", "phone", "ring", "اتصل", "كلم", "اتصال", "رن"),
        "compose_message" to listOf("message", "whatsapp", "sms", "text ", "send", "ابعت", "رسالة", "واتس"),
        "create_reminder" to listOf("remind", "reminder", "فكرني", "ذكرني", "تذكير", "فاكر"),
        "set_reminder" to listOf("remind", "reminder", "فكرني", "ذكرني", "تذكير"),
        "set_alarm" to listOf("alarm", "wake", "منبه", "نبهني", "صحيني"),
        "flashlight" to listOf("torch", "flashlight", "light", "كشاف", "نور", "ضوء"),
        "volume" to listOf("volume", "sound", "mute", "loud", "صوت", "علّي", "وطّي", "اسكت"),
        "screen_read" to listOf("screen", "read", "what is on", "visible", "شاشة", "الشاشة", "اقرأ"),
        "screen_tap" to listOf("tap", "click", "press", "button", "دوس", "اضغط", "زرار"),
        "screen_type" to listOf("type", "write in", "enter text", "اكتب", "كتابة"),
        "screen_scroll" to listOf("scroll", "اسكرول", "انزل", "طلع"),
        "screen_back" to listOf("back", "go back", "ارجع", "رجوع"),
        "list_files" to listOf("files", "folder", "list", "ملف", "مجلد", "قائمة"),
        "read_file" to listOf("read file", "open file", "ملف", "اقرأ"),
        "write_file" to listOf("write file", "edit", "save", "اكتب", "احفظ", "عدل"),
        "create_folder" to listOf("folder", "directory", "مجلد", "اعمل"),
        "delete_entry" to listOf("delete", "remove", "امسح", "احذف"),
        "run_shell" to listOf("shell", "terminal", "command", "build", "gradle", "امر", "امرر", "تيرمنال"),
    )

    /** Screen actions depend on seeing the screen first, so reading it always comes along. */
    private const val SCREEN_READ = "screen_read"

    /**
     * The tools for one request: the plausible ones, plus the fallback when nothing is
     * plausible. A registry that already fits is passed through untouched.
     */
    fun forRequest(
        message: String,
        specs: List<ToolSpec>,
        order: List<String>,
        limit: Int = LIMIT,
    ): List<ToolSpec> {
        if (specs.size <= limit) return specs
        val text = message.lowercase()
        val scored = specs.mapNotNull { spec ->
            val score = score(spec, text)
            if (score > 0) spec to score else null
        }
        if (scored.isEmpty()) return select(specs, order, limit)

        val byScore = scored.sortedByDescending { it.second }.map { it.first }
        val chosen = byScore.take(limit).toMutableList()
        if (chosen.any { it.name.startsWith("screen_") }) {
            specs.firstOrNull { it.name == SCREEN_READ }?.let { read ->
                if (chosen.none { it.name == read.name }) {
                    if (chosen.size >= limit) chosen.removeAt(chosen.lastIndex)
                    chosen += read
                }
            }
        }
        return chosen
    }

    private fun score(spec: ToolSpec, text: String): Int {
        var score = 0
        words[spec.name].orEmpty().forEach { word ->
            if (text.contains(word.lowercase())) score += 3
        }
        // A tool with no keyword list (an MCP or user tool) still matches on its own name and
        // description, so a request about the weather finds a get_weather tool.
        val own = (spec.name.replace('_', ' ') + " " + spec.description).lowercase()
        own.split(' ', ',', '.', '(', ')', '/', '-').filter { it.length > 3 }.forEach { token ->
            if (text.contains(token)) score += 1
        }
        return score
    }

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
