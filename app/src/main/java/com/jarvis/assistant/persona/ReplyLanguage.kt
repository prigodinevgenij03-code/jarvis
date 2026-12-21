package com.jarvis.assistant.persona

import java.util.Locale

/**
 * Keeps spoken-command recognition and assistant replies in the selected language. English recognition can run
 * offline; Hindi and Russian use Android's online recognizer. The selected reply language is sent to every model.
 */
object ReplyLanguage {

    /** One line for the model, given with every request. */
    fun instruction(speechLanguage: String): String = when (speechLanguage) {
        "ru" -> "Пользователь говорит по-русски. Отвечай естественно и кратко на русском языке, кириллицей. " +
            "Сохраняй исходный язык названий приложений, контактов и элементов интерфейса."
        "hi" -> "The user may speak Hindi or Hinglish. Understand it, but answer in English, in Latin letters, because this voice configuration replies in English."
        else -> "Always answer in English, even when the request, the screen or earlier messages contain another language."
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
