package com.jarvis.assistant.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WakePhraseTest {
    @Test
    fun recognizesRussianPronunciationAsJarvisWakePhrase() {
        assertEquals("Jarvis", WakePhrase.normalize("Джарвис"))
        assertEquals("Jarvis", WakePhrase.normalize("Эй, Джарвис"))
        assertTrue(WakePhrase.isValid(WakePhrase.normalize("Джарвис")))
    }

    @Test
    fun keepsCustomEnglishWakePhrases() {
        assertEquals("Hey Computer", WakePhrase.normalize("  Hey   Computer  "))
        assertTrue(WakePhrase.isValid(WakePhrase.normalize("Hey Computer")))
    }
}
