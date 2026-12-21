package com.jarvis.assistant.persona

import com.jarvis.assistant.service.JarvisService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class ReplyLanguageTest {

    @Test
    fun englishIsAskedForByNameWhateverThePhoneLanguage() {
        assertEquals("en-IN", ReplyLanguage.recognizerTag("en", Locale("hi", "IN")))
        assertEquals("en-GB", ReplyLanguage.recognizerTag("en", Locale.UK))
        assertEquals("en-US", ReplyLanguage.recognizerTag("en", Locale("de", "DE")))
        assertEquals("en-US", ReplyLanguage.recognizerTag("en", Locale("en")))
    }

    @Test
    fun hindiModeListensInHindi() {
        assertEquals("hi-IN", ReplyLanguage.recognizerTag("hi", Locale.US))
    }

    @Test
    fun russianModeListensAndRepliesInRussian() {
        assertEquals("ru-RU", ReplyLanguage.recognizerTag("ru", Locale.US))
        val instruction = ReplyLanguage.instruction("ru")
        assertTrue(instruction.contains("always communicate with the user in natural Russian using Cyrillic"))
        assertTrue(instruction.contains("Do not use English acknowledgements"))
        assertFalse(instruction.contains("Let me check"))
    }

    @Test
    fun chatPromptStaysRussianRegardlessOfLegacyLanguageArguments() {
        val en = JarvisService.chatPrompt("en")
        val hi = JarvisService.chatPrompt("hi")
        assertTrue(en.contains("always communicate with the user in natural Russian using Cyrillic"))
        assertTrue(hi.contains("always communicate with the user in natural Russian using Cyrillic"))
        assertFalse(en.contains("Always answer in English"))
        assertFalse(hi.contains("Hindi or Hinglish."))
    }
}
