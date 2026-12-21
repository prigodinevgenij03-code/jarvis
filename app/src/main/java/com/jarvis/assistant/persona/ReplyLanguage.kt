package com.jarvis.assistant.persona

import java.util.Locale

/**
 * The language Jarvis answers and speaks in. The model receives an explicit language instruction with every request,
 * because a request, a remembered note or the screen can otherwise make it switch languages.
 */
object ReplyLanguage {

    /** One instruction for the model, given with every request. */
    fun instruction(speechLanguage: String): String = when (speechLanguage) {
        "ru" -> "The assistant must always communicate with the user in natural Russian using Cyrillic: every spoken reply, on-screen status, confirmation, question, explanation and task summary. " +
            "Never switch the assistant's response language, even if a screen, app, earlier message, tool result or retrieved document is in another language. " +
            "Do not use English acknowledgements or filler. When the user explicitly asks to create or type content in another language, preserve only that requested content verbatim; keep all explanations and speech in Russian."
        "hi" -> "The user may speak Hindi or Hinglish. Understand it, but answer in English, in Latin letters."
        "en" -> "Always answer in English, even when the request, screen or earlier messages contain another language."
        else -> "The user prefers Russian. Write every user-facing answer, voice sentence, question and task summary in natural Russian using Cyrillic. Avoid English filler or preambles. Keep product names and exact quotations unchanged only when necessary."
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
