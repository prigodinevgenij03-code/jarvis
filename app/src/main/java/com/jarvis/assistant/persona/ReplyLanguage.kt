package com.jarvis.assistant.persona

import java.util.Locale

/**
 * The language Jarvis answers in. Its voices speak English, so answers are always English: in Hindi mode only the
 * listening changes (Google's Hindi recognizer), never the reply. Models are told so explicitly, because a request,
 * a remembered note or the screen (Hindi video titles, say) containing Hindi otherwise makes them switch.
 */
object ReplyLanguage {

    /** One line for the model, given with every request. [speechLanguage] is "en" or "hi" (see Settings). */
    fun instruction(speechLanguage: String): String = when (speechLanguage) {
        "ru" -> "The user speaks Russian. Every user-facing reply, spoken sentence, task summary, and question must be entirely in natural Russian using Cyrillic. " +
            "Never begin with an English acknowledgement, filler, preamble, or status phrase such as \"Let me check\" or \"Sure\". " +
            "Do not mix English into a Russian reply unless the user explicitly asks for English or an exact English quote is necessary. " +
            "This rule overrides the language of the screen, app names, earlier messages, tool results, and retrieved content."
        "hi" -> "The user may speak Hindi or Hinglish. Understand it, but always answer in English, in Latin letters, " +
            "because the selected default voice may speak English only."
        else -> "Always answer in English, even when the request, the screen or earlier messages contain Hindi or another language."
    }

    /**
     * The language Google's recognizer listens for. English is asked for by name: left unset, the recognizer uses the
     * phone's language, so a phone set to Hindi heard English commands as Hindi.
     */
    fun recognizerTag(speechLanguage: String, phone: Locale = Locale.getDefault()): String = when {
        speechLanguage == "hi" -> "hi-IN"
        speechLanguage == "ru" -> "ru-RU"
        else -> englishTag(phone)
    }

    /** English for the phone's region where that is a common variant (India, UK...), otherwise US English. */
    fun englishTag(phone: Locale = Locale.getDefault()): String = when {
        phone.language == "en" && phone.country.isNotEmpty() -> "en-${phone.country}"
        phone.country == "IN" -> "en-IN"
        else -> "en-US"
    }
}
