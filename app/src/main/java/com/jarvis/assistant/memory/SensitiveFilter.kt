package com.jarvis.assistant.memory

/**
 * Keeps secrets out of Jarvis's memory. Passwords, one-time codes, card and ID numbers are never saved, even if the
 * user says "remember". Pure logic.
 */
object SensitiveFilter {
    private val WORDS = Regex(
        """(?<![\p{L}\p{N}_])(password|passcode|pass word|pin|otp|verification code|security code|access code|locker code|door code|gate code|entry code|safe code|alarm code|combination code|one[- ]time (?:password|code)|cvv|cvc|card number|credit card|debit card|aadhaar|aadhar|pan card|ssn|social security|bank account|account number|ifsc|upi pin|secret key|private key|api key|access token|login code|recovery code|парол(?:ь|я|и|ей)|пин(?:код|-код)?|одноразов(?:ый|ого) код|проверочн(?:ый|ого) код|код безопасност(?:и|ь)|код из смс|смс-код|код от двери|код от сейфа|код от замка|код домофона|код доступа|код подтверждения|номер карт(?:а|ы|е|у|ой|ою)|банковск(?:ая|ой|ую) карт(?:а|ы|е|у|ой|ою)|сч[её]т(?:а|у|е|ом|ы|ов)?|номер сч[её]т(?:а|у|е|ом|ы|ов)?|секретн(?:ый|ого) ключ|приватн(?:ый|ого) ключ|ключ доступа|токен доступа|api[- ]ключ|логин|код восстановления|паспорт|снилс|инн|भुगतान पिन|पासवर्ड|पिन कोड|ओटीपी|गुप्त कुंजी|एक्सेस टोकन)(?![\p{L}\p{N}_])""",
        RegexOption.IGNORE_CASE,
    )
    private val LONG_NUMBER = Regex("""(?:\d[ -]?){12,}""")
    private val EMAIL = Regex("""(?i)[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}""")
    private val PHONE_OR_ID = Regex("""(?<![\p{L}\d])(?:\+?\d{1,3}[\s().-]*)?(?:\d[\s().-]*){9,14}(?!\d)""")
    private val IBAN = Regex("""(?i)\b[A-Z]{2}\d{2}(?:[\s-]*[A-Z0-9]){11,30}\b""")
    private val API_SECRET = Regex("""(?i)\b(?:sk-[A-Za-z0-9_-]{12,}|AIza[A-Za-z0-9_-]{20,}|gh[pousr]_[A-Za-z0-9]{20,}|eyJ[A-Za-z0-9_-]{20,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,})\b""")

    fun isSensitive(text: String): Boolean = WORDS.containsMatchIn(text) || LONG_NUMBER.containsMatchIn(text)

    /** Screen text is subject to stronger privacy filtering than data the user asks Jarvis to type. */
    fun isSensitiveScreenText(text: String): Boolean =
        isSensitiveInput(text) || EMAIL.containsMatchIn(text) || PHONE_OR_ID.containsMatchIn(text) || IBAN.containsMatchIn(text)

    /** Secrets and bare short numeric codes must be entered by the person, not typed by the agent into an app. */
    fun isSensitiveInput(text: String): Boolean =
        isSensitive(text) || API_SECRET.containsMatchIn(text) || Regex("""^\s*\d{4,8}\s*$""").matches(text)

    const val REFUSAL = "I won't store that, because it looks like a password or a private number."
}
