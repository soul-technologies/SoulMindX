package com.soultechnologies.soulmindx.core

/**
 * One rule for the language of an answer, shared by chat, Code and the call.
 *
 * The answer follows what he actually wrote or said, never the app's language and never the
 * persona: the persona is his, but it does not get to pick the language. The call path learned
 * this first ("hello hello" answered in Arabic). Chat and Code carried the same rule at the top
 * of the prompt, where an Arabic persona buried it, so an English message came back in Arabic.
 *
 * It lives in one object so the app has one detector instead of three that drift apart.
 */
object ReplyLanguage {

    /**
     * Which language a message was in, decided from its script. Arabic letters win ties, so
     * a message that is mostly Arabic counts as Arabic however the app is set.
     */
    fun isArabic(text: String): Boolean {
        // Words decide, not letters. Counting letters called "افتح Facebook" English, because one
        // Latin app name is longer than the Arabic verb that is the whole instruction, and the
        // answer came back in English. Ties go to Arabic: a word in Arabic means he wrote Arabic.
        if (text.none { it in '\u0600'..'\u06FF' }) return false
        val arabicWords = Regex("[\u0600-\u06FF]+").findAll(text).count()
        val latinWords = Regex("[A-Za-z]+").findAll(text).count()
        return arabicWords >= latinWords
    }

    /** The instruction for one message, written in the terms of that message. */
    fun rule(text: String): String =
        if (isArabic(text)) {
            "Answer in Egyptian colloquial Arabic only, because this message is Arabic. " +
                "Never answer in Modern Standard Arabic."
        } else {
            "Answer in English only, because this message is English. Do not answer in Arabic."
        }

    /** Said next to the rule, so a long persona above it cannot be read as the stronger order. */
    const val PERSONA_YIELDS: String =
        "The persona and the instructions above change tone and content only. They never change the language."

    /**
     * The end of the system prompt: the persona and everything else first, the language rule
     * last. A small model leans on what it read most recently, which is why this is the tail.
     */
    fun promptTail(message: String): String = PERSONA_YIELDS + "\n" + rule(message)

    /**
     * Whether an answer came back in the wrong script and is worth one more ask. A short answer
     * is not judged: a model may answer a name or a number in either script.
     */
    fun mismatched(message: String, answer: String): Boolean {
        if (answer.count { it.isLetter() } < 12) return false
        return isArabic(message) != isArabic(answer)
    }

    /** What the one second ask says. */
    fun retryNote(message: String): String =
        "Your last answer was in the wrong language. " + rule(message)
}
