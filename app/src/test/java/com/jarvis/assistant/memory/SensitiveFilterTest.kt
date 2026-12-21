package com.jarvis.assistant.memory

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SensitiveFilterTest {
    @Test fun englishSecretsAreRejected() {
        for (text in listOf("remember my password", "my one time code", "verification code 123456", "security code 4821", "one-time code", "card number is 1234", "secret key")) {
            assertTrue(text, SensitiveFilter.isSensitive(text))
        }
    }

    @Test fun russianSecretsAreRejected() {
        for (text in listOf(
            "запомни мой пароль", "код из смс 123456", "мой пин-код", "номер банковской карты",
            "номер счёта", "секретный ключ", "токен доступа", "паспорт", "СНИЛС", "ИНН",
        )) assertTrue(text, SensitiveFilter.isSensitive(text))
    }

    @Test fun ordinaryNotesAreAllowed() {
        for (text in listOf("I like coffee", "завтра встреча в 10", "мой любимый цвет синий")) {
            assertFalse(text, SensitiveFilter.isSensitive(text))
        }
    }

    @Test fun secretInputRequiresManualEntry() {
        for (text in listOf("123456", " 4821 ", "my password is abc", "код из смс 123456", "1234 5678 9012")) {
            assertTrue(text, SensitiveFilter.isSensitiveInput(text))
        }
        for (text in listOf("hello world", "meeting room 123", "hello123", "123")) {
            assertFalse(text, SensitiveFilter.isSensitiveInput(text))
        }
    }

    @Test fun longNumbersAreRejected() {
        assertTrue(SensitiveFilter.isSensitive("1234 5678 9012"))
        assertFalse(SensitiveFilter.isSensitive("meeting room 123"))
    }
}
