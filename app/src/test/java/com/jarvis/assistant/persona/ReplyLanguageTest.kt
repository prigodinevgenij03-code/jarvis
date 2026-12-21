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
        assertTrue(instruction.contains("entirely in natural Russian using Cyrillic"))
        assertTrue(instruction.contains("Never begin with an English acknowledgement"))
        assertTrue(instruction.contains("Let me check"))
    }

    @Test
    fun chatPromptAsksForEnglishInBothModes() {
        val en = JarvisService.chatPrompt("en")
        val hi = JarvisService.chatPrompt("hi")
        assertTrue(en.contains("Always answer in English"))
        assertTrue(hi.contains("always answer in English"))
        assertFalse(en.contains("Hindi or Hinglish."))
    }
}
