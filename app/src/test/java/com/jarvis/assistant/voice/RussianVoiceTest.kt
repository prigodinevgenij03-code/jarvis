package com.jarvis.assistant.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RussianVoiceTest {

    @Test
    fun russianWakePhraseIsTheDefaultAndIsValid() {
        assertEquals("Привет, Джарвис", WakePhrase.DEFAULT)
        assertEquals(WakePhrase.DEFAULT, WakePhrase.normalize("Привет, Джарвис"))
        assertEquals(WakePhrase.DEFAULT, WakePhrase.normalize("Эй, Джарвис"))
        assertTrue(WakePhrase.isValid(WakePhrase.DEFAULT))
        assertTrue(WakePhrase.isRussianPhrase(WakePhrase.DEFAULT))
        assertTrue(WakePhrase.isRussianPhrase("Привет, Джарвис"))
    }

    @Test
    fun englishCustomWakePhraseCanStillBeAdded() {
        assertEquals("Hey Computer", WakePhrase.normalize("  Hey   Computer  "))
        assertTrue(WakePhrase.isValid("Hey Computer"))
        assertFalse(WakePhrase.isValid("фраза активации"))
    }

    @Test
    fun russianWakePhraseIsDetectedByTheLocalSpeechTranscript() {
        assertTrue(VoiceInput.isRussianWakeTranscript("Привет, Джарвис"))
        assertTrue(VoiceInput.isRussianWakeTranscript("привет джарвис открой настройки"))
        assertTrue(VoiceInput.isRussianWakeTranscript("Эй, Джарвис"))
        assertFalse(VoiceInput.isRussianWakeTranscript("Привет, как дела"))
        assertFalse(VoiceInput.isRussianWakeTranscript("Открой настройки"))
        assertTrue(VoiceInput.isStopCommand("Стоп"))
        assertTrue(VoiceInput.isStopCommand("Остановись"))
        assertTrue(VoiceInput.isBargeIn("стоп", setOf("я", "говорю")))
    }

    @Test
    fun russianWakeWordsAreRemovedFromCommandTranscript() {
        assertEquals("Открой настройки", VoiceInput.clean("Привет, Джарвис, открой настройки"))
        assertEquals("Поставь таймер на десять минут", VoiceInput.clean("Джарвис поставь таймер на десять минут"))
    }
}
