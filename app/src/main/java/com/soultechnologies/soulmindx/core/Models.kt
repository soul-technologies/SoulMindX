package com.soultechnologies.soulmindx.core
import com.soultechnologies.soulmindx.ui.i18n.tf
import com.soultechnologies.soulmindx.ui.i18n.t

import kotlinx.serialization.Serializable

@Serializable
enum class ConversationKind { CODE, CHAT }

@Serializable
enum class MessageRole { SYSTEM, USER, ASSISTANT, TOOL }

@Serializable
enum class PermissionMode(val label: String, val summary: String) {
    READ_ONLY("Read only", "Look and suggest. Nothing that writes or runs ever executes."),
    CONFIRM_RISKY("Ask me", "Every tool action stops and waits for your tap before it runs."),
    FULL_AUTO("Full auto", "Run tool actions without asking. Only for a session you are watching.");

    /** The menu a person reads. The English pair stays for logs and the proofs. */
    val displayLabel: String get() = t(label)
    val displaySummary: String get() = t(summary)
}

@Serializable
enum class ThemeMode(val label: String) {
    DARK("Dark"),
    LIGHT("Light"),
    SYSTEM("System")
}

/** The language the interface is drawn in. Arabic also flips the layout to right to left. */
enum class AppLanguage(val label: String) {
    ENGLISH("English"),
    ARABIC("العربية")
}

@Serializable
enum class ChatDensity(val label: String, val spacingMultiplier: Float) {
    COMPACT("Compact", 0.78f),
    DEFAULT("Default", 1.0f),
    COMFORTABLE("Comfortable", 1.25f)
}

/**
 * Preserves all 12 SoulMind color palettes; defaults to FOREST (signature emerald #3DDC84).
 */
@Serializable
enum class ThemePalette(val displayName: String) {
    FOREST("Emerald"),
    BLUE("Blue"),
    OCEAN("Ocean"),
    INDIGO("Indigo"),
    LAVENDER("Lavender"),
    ORCHID("Orchid"),
    ROSE("Rose"),
    CORAL("Coral"),
    AMBER("Amber"),
    LIME("Lime"),
    TEAL("Teal"),
    SLATE("Slate");

    companion object {
        fun fromStored(value: String?): ThemePalette =
            entries.firstOrNull { it.name == value } ?: FOREST
    }
}

@Serializable
enum class ProviderKind(
    val displayName: String,
    val defaultBaseUrl: String,
    val defaultModel: String,
    val requiresApiKey: Boolean,
    val sampleModels: List<String>
) {
    GEMINI(
        displayName = "Google Gemini",
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta",
        defaultModel = "gemini-2.5-flash",
        requiresApiKey = true,
        sampleModels = listOf("gemini-2.5-flash", "gemini-2.5-pro", "gemini-2.0-flash")
    ),
    OPENAI_COMPAT(
        displayName = "OpenAI / Compatible",
        defaultBaseUrl = "https://api.openai.com/v1",
        defaultModel = "gpt-4o-mini",
        requiresApiKey = true,
        sampleModels = listOf("gpt-4o-mini", "gpt-4.1", "o4-mini", "deepseek-chat")
    ),
    ON_DEVICE(
        displayName = "Local model (on device)",
        defaultBaseUrl = "",
        defaultModel = "",
        requiresApiKey = false,
        sampleModels = emptyList()
    ),
    ANTHROPIC(
        displayName = "Anthropic Claude",
        defaultBaseUrl = "https://api.anthropic.com/v1",
        defaultModel = "claude-sonnet-4-20250514",
        requiresApiKey = true,
        sampleModels = listOf("claude-sonnet-4-20250514", "claude-3-5-haiku-latest")
    ),
    LOCAL_OLLAMA(
        displayName = "Local / Ollama",
        defaultBaseUrl = "http://127.0.0.1:11434/v1",
        defaultModel = "qwen2.5-coder:7b",
        requiresApiKey = false,
        sampleModels = listOf("qwen2.5-coder:7b", "llama3.2:3b", "deepseek-r1:7b")
    )
}

@Serializable
enum class MemoryScope(val label: String) {
    SHARED("Shared"),
    CODE("Code"),
    CHAT("Chat"),
    PROJECT("Project")
}

@Serializable
enum class MemoryFolder(val label: String) {
    PROFILE("Profile"),
    PREFERENCE("Preference"),
    PROJECT("Project"),
    DECISION("Decision"),
    FACT("Fact")
}

@Serializable
enum class AutomationFrequency(val label: String) {
    ONCE("Once"),
    HOURLY("Hourly"),
    DAILY("Daily"),
    MANUAL("Manual")
}

/**
 * Whether the language is his fixed choice or the app follows what he speaks.
 *
 * Manual is the default and the promise: nothing switches on its own, so a reply never changes
 * language under him. Auto is a switch he turns on, and even then the screen shows what it picked.
 */
@Serializable
enum class LanguageMode { MANUAL, AUTO }

@Serializable
data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.DARK,
    val palette: ThemePalette = ThemePalette.FOREST,
    val chatDensity: ChatDensity = ChatDensity.DEFAULT,
    val collapseThinkingByDefault: Boolean = true,
    val permissionMode: PermissionMode = PermissionMode.CONFIRM_RISKY,
    val activeProviderKind: ProviderKind = ProviderKind.GEMINI,
    val activeModel: String = ProviderKind.GEMINI.defaultModel,
    val customBaseUrl: String = "",
    val activeProjectId: String = "default-workspace",
    val globalInstructions: String = "",
    val memoryEnabledForChat: Boolean = true,
    val memoryEnabledForCode: Boolean = true,
    val streamingEnabled: Boolean = true,
    val appLockEnabled: Boolean = false,
    val language: AppLanguage = AppLanguage.ARABIC,
    /**
     * The language the recogniser is asked for, and nothing else: the reply still follows what he
     * actually said. Empty means "follow the app language", which is the default until he picks.
     */
    val recognitionLanguage: String = "",
    /** Manual unless he turns auto on; the interface, the reply and the voice all read this. */
    val languageMode: LanguageMode = LanguageMode.MANUAL,
    /** What auto last picked, so the screen can say it instead of switching quietly. */
    val detectedLanguage: String = "",
    /** The persona he made active: its prompt is what the model and the call are given. */
    val activeProfileId: String = ""
)

@Serializable
data class ToolActivity(
    val name: String,
    val target: String,
    val summary: String,
    val isError: Boolean = false
)

@Serializable
data class ProviderStatus(
    val kind: ProviderKind,
    val baseUrl: String,
    val model: String,
    val hasKey: Boolean,
    val isActive: Boolean
)

/**
 * What the reply card says about the engine that answered: the provider by name, then the
 * model, so a reply can never look like it came from an engine it did not come from.
 */
fun ProviderKind.badge(model: String): String =
    if (model.isBlank()) displayName else "$displayName · ${displayModelName(model)}"

/**
 * The model as a person reads it.
 *
 * A local model is stored as a document reference, and a reference that came back through the
 * document picker is percent encoded ("raw%3A%2Fstorage%2F..."), so splitting on a slash finds
 * nothing and the whole URI used to land on the badge. Decode first, then keep the file name.
 */
fun displayModelName(model: String): String {
    val raw = model.trim()
    if (raw.isEmpty()) return ""
    if (!raw.startsWith("content://") && !raw.startsWith("file://") &&
        !raw.startsWith("raw:") && !raw.contains("%2F", ignoreCase = true) &&
        !raw.contains("%3A", ignoreCase = true)
    ) return raw
    val decoded = runCatching {
        java.net.URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8")
    }.getOrDefault(raw)
    val tail = decoded.trimEnd('/').substringAfterLast('/')
    return tail.ifBlank { "Local model" }
}

/**
 * The same line, plus the measured speed when this phone's own engine answered. The number is
 * the decode rate, after the first word: loading the model and reading the prompt are not the
 * model's speed and are reported separately as the wait before the first word. A local run that
 * reports no speed leaves the line as it was rather than printing a zero.
 */
fun ProviderKind.badge(model: String, tokensPerSecond: Double): String {
    val name = if (this == ProviderKind.ON_DEVICE && model.isNotBlank()) {
        displayModelName(model).ifBlank { model }
    } else {
        model
    }
    val base = badge(name)
    if (this != ProviderKind.ON_DEVICE || tokensPerSecond <= 0.0) return base
    return base + " · " + String.format(java.util.Locale.US, "%.1f", tokensPerSecond) + " tok/s"
}
