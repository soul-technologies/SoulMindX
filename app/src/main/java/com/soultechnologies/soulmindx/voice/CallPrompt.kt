package com.soultechnologies.soulmindx.voice

/**
 * The two things the call must never guess: which language it answers in, and what it says when
 * the recogniser refuses the language he chose.
 *
 * Both used to live inside the call screen as one fixed Arabic sentence and a silent fallback,
 * which is exactly what produced "hello hello" answered in Arabic while Arabic was lit on
 * screen. They are plain values here so a JVM test can hold them without an emulator.
 */
object CallPrompt {

    /**
     * The rule the model is given. It follows what he actually says, not the app's language:
     * an English sentence gets an English answer even when the interface is Arabic.
     */
    const val FOLLOW_SPOKEN_LANGUAGE: String =
        "Answer in the language the user is speaking right now. " +
            "If he speaks Arabic, answer in Egyptian colloquial Arabic only, never in Modern " +
            "Standard Arabic. If he speaks English, answer in English only. " +
            "Never switch language on your own and never translate your own answer."

    /** The persona is his, but it may not overrule the language rule above it. */
    const val PERSONA_KEEPS_LANGUAGE: String =
        "Persona (it changes tone and content, never the language rule above):"

    /** The tag the recogniser is asked for, from the listening language he chose. */
    fun recogniserTag(arabic: Boolean): String = if (arabic) "ar-EG" else "en-US"

    /**
     * Which language a transcribed turn was in, decided from its script. Latin text with no
     * Arabic letters is English however the app is set, which is the case that produced the
     * Arabic reply to "hello hello".
     */
    fun spokenIsArabic(text: String): Boolean {
        val arabic = text.count { it in '\u0600'..'\u06FF' }
        val latin = text.count { (it in 'a'..'z') || (it in 'A'..'Z') }
        return arabic > 0 && arabic >= latin
    }

    /** The per-turn rule for the fallback path, pinned to the words he actually said. */
    fun answerRule(spoken: String): String =
        if (spokenIsArabic(spoken)) {
            "Answer in Egyptian colloquial Arabic only. Never answer in Modern Standard Arabic."
        } else {
            "Answer in English only. Do not answer in Arabic."
        }

    /** How far down the language step-down went, so the call screen can say it in his language. */
    enum class StepDown { PHONE_LANGUAGE, SERVICE_PICK }

    /**
     * 0 is the language he chose, 1 is the phone's own language, 2 is no language at all.
     * The step-down is never silent: the call screen keeps the note until a listen succeeds in
     * the language he asked for.
     */
    fun stepDownLevel(attempt: Int): StepDown =
        if (attempt <= 1) StepDown.PHONE_LANGUAGE else StepDown.SERVICE_PICK
}
