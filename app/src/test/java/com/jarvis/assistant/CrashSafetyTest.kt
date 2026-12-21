package com.jarvis.assistant

import android.Manifest
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.service.JarvisService
import com.jarvis.assistant.voice.Kokoro
import com.jarvis.assistant.voice.Speaker
import com.jarvis.assistant.voice.ModelDownloader
import com.jarvis.assistant.voice.SpeechModel
import com.jarvis.assistant.voice.WakeModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowTextToSpeech
import android.speech.tts.TextToSpeech
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration

/**
 * The native speech libraries can fail to load on some phones (e.g. 16 KB memory pages). These
 * tests run where they *can't* load at all, and check Jarvis keeps running instead of crashing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CrashSafetyTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @After
    fun clearTestCredentialKey() {
        SecureKeyStore.setKeyProviderForTests(null)
    }

    @Before
    fun setUp() {
        TestCredentialKey.install()
        ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE).edit().clear().commit()
        shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>()).grantPermissions(Manifest.permission.RECORD_AUDIO)
    }

    private fun fakeInstall(dir: File, names: Collection<String>) {
        dir.mkdirs(); names.forEach { File(dir, it).writeText("not a real model") }
    }

    private fun markVerified(dir: File, expectedSha256: String) {
        File(dir, ModelDownloader.VERIFIED_MARKER).writeText(expectedSha256)
    }

    private fun waitFor(timeoutMs: Long = 8000, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            if (cond()) return true
            Thread.sleep(50)
        }
        return false
    }

    @Test
    fun activateSurvivesWakeWordEngineFailing() {
        fakeInstall(WakeModel.dir(ctx), WakeModel.KEEP_FILES)
        markVerified(WakeModel.dir(ctx), ModelDownloader.WAKE_SHA256)
        fakeInstall(SpeechModel.dir(ctx), SpeechModel.KEEP_FILES)
        markVerified(SpeechModel.dir(ctx), ModelDownloader.SPEECH_SHA256)
        Settings(ctx).switchedOn = true
        assertTrue(WakeModel.isInstalled(ctx) && SpeechModel.isInstalled(ctx))
        val controller = Robolectric.buildService(JarvisService::class.java).create().startCommand(0, 1)
        assertTrue(JarvisService.running)
        assertTrue("reports the problem instead of crashing: ${JarvisService.status}",
            waitFor { JarvisService.status.contains("couldn't start") })
        controller.destroy()
        assertFalse(JarvisService.running)
    }

    @Test
    fun kokoroFailingFallsBackAndStillFinishesSpeaking() {
        fakeInstall(Kokoro.modelDir(ctx), listOf("voices.bin", "model.int8.onnx", "tokens.txt"))
        markVerified(Kokoro.modelDir(ctx), ModelDownloader.KOKORO_SHA256)
        val speaker = Speaker(ctx)
        assertTrue(speaker.usingKokoro)
        var done = false
        speaker.speak("Hello there.") { done = true }
        assertTrue(waitFor { Kokoro.failed })
        assertFalse("switches to the system voice", speaker.usingKokoro)
        // The sentence Kokoro could not say is spoken by Android's voice instead of being skipped.
        assertTrue(waitFor { ShadowTextToSpeech.getLastTextToSpeechInstance() != null })
        val tts = ShadowTextToSpeech.getLastTextToSpeechInstance()
        shadowOf(tts).onInitListener.onInit(TextToSpeech.SUCCESS)
        assertTrue(waitFor { shadowOf(tts).lastSpokenText == "Hello there." })
        assertTrue("onDone still fires so the conversation can continue", waitFor { done })
    }

    @Test
    fun crashReportIsKeptAndCanBeDismissed() {
        CrashReporter.dismiss(ctx)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        try {
            Thread.setDefaultUncaughtExceptionHandler { _, _ -> } // stand-in for the system handler
            CrashReporter.install(ApplicationProvider.getApplicationContext())
            Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), IllegalStateException("boom"))
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previous)
        }
        val report = CrashReporter.pending(ctx)
        assertNotNull(report)
        assertTrue(report!!.contains("IllegalStateException: boom"))
        assertTrue("the report file is encrypted at rest", File(ctx.filesDir, "last_crash.txt").readText().startsWith("enc:v1:"))
        CrashReporter.dismiss(ctx)
        assertNull(CrashReporter.pending(ctx))
    }

    @Test
    fun crashReportsRedactCredentialsBeforeSharing() {
        val secret = "sk-12345678901234567890"
        val report = """authorization: Bearer $secret
api_key=$secret
URL https://user:password@example.com/path
?access_token=$secret"""
        val safe = CrashReporter.redact(report)
        assertFalse(safe.contains(secret))
        assertFalse(safe.contains("user:password@"))
        assertTrue(safe.contains("[REDACTED]"))
    }

    @Test
    fun tamperedEncryptedValuesFailClosed() {
        val value = SecureKeyStore.encrypt(ctx, "api-key-secret")
        val changed = value.dropLast(2) + if (value.last() == 'A') "B" else "A"
        assertEquals("", SecureKeyStore.decrypt(ctx, changed))
        assertTrue(SecureKeyStore.lastDecryptFailed)
    }

    @Test
    fun encryptedCrashReportCannotBeOpenedAsPlaintext() {
        val value = "api_key=private-test-value"
        val stored = SecureKeyStore.encrypt(ctx, value)
        assertTrue(stored.startsWith("enc:v1:"))
        assertFalse(stored.contains("private-test-value"))
        assertEquals(value, SecureKeyStore.decrypt(ctx, stored))
    }

    @Test
    fun wakeWordDownloadKeepsOnlySmallFiles() {
        val dir = WakeModel.dir(ctx)
        fakeInstall(dir, WakeModel.KEEP_FILES + listOf("encoder-epoch-12-avg-2-chunk-16-left-64.onnx", "bpe.model"))
        File(dir, "test_wavs").mkdirs(); File(dir, "test_wavs/0.wav").writeText("x")
        ModelDownloader.prune(dir, WakeModel.KEEP_FILES)
        assertEquals(WakeModel.KEEP_FILES, dir.list()!!.toSet())
    }
}
