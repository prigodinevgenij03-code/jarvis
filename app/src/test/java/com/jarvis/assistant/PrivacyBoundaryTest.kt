package com.jarvis.assistant

import android.Manifest
import android.app.Application
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.accessibility.ScreenReader
import com.jarvis.assistant.agent.SensitiveActions
import com.jarvis.assistant.ai.AiMode
import com.jarvis.assistant.ai.AiRouter
import com.jarvis.assistant.ai.LocalServerManager
import com.jarvis.assistant.ai.TaskKind
import com.jarvis.assistant.memory.MemoryStore
import com.jarvis.assistant.runtime.EmbeddedRuntime
import com.jarvis.assistant.runtime.RuntimeSocketFactory
import com.jarvis.assistant.service.JarvisService
import com.jarvis.assistant.tasks.TaskControl
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.InetSocketAddress
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PrivacyBoundaryTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val settings = Settings(app)
    private val memory = MemoryStore.get(app)

    @Before fun reset() {
        TestCredentialKey.install()
        app.getSharedPreferences("jarvis", Context.MODE_PRIVATE).edit().clear().commit()
        memory.clearAll()
        JarvisService.resetForTest()
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        settings.embeddedRuntimeEnabled = false
    }

    private fun request(service: JarvisService, task: String) = service.onStartCommand(
        Intent().setAction(JarvisService.ACTION_RUN).putExtra(JarvisService.EXTRA_TASK, task), 0, 1)

    @Test fun freshInstallDefaultsToRussianAndKeepsExternalSharingOff() {
        assertEquals("ru", settings.speechLanguage)
        assertFalse(settings.allowGoogleSpeechRecognition)
        assertFalse(settings.wakeWordEnabled)
        assertFalse(settings.followUp)
        assertFalse(settings.rememberTasks)
        assertFalse(settings.shareMemoryWithCloud)
    }

    @Test fun forgettingUsesTheLocalDeletionPath() {
        val controller = Robolectric.buildService(JarvisService::class.java).create()
        try {
            memory.addFact("my wifi name is test", false)
            request(controller.get(), "forget my wifi name")
            val end = System.nanoTime() + Duration.ofSeconds(3).toNanos()
            while (memory.search("wifi").isNotEmpty() && System.nanoTime() < end) Thread.sleep(10)
            assertTrue(memory.search("wifi").isEmpty())
            assertTrue(memory.history().isEmpty())
            assertEquals("forget my wifi name", JarvisService.lastTask)
            assertEquals(TaskControl.Cancel(null), TaskControl.parse("forget it"))
        } finally { controller.destroy() }
    }

    @Test fun cancelledLockedRequestNeverDeletesTheFactAfterUnlock() {
        val lock = shadowOf(app.getSystemService(KeyguardManager::class.java))
        lock.setKeyguardLocked(true)
        val controller = Robolectric.buildService(JarvisService::class.java).create()
        try {
            memory.addFact("my wifi name is test", false)
            request(controller.get(), "forget my wifi name")
            controller.get().onStartCommand(Intent().setAction(JarvisService.ACTION_STOP_TASK), 0, 2)
            lock.setKeyguardLocked(false)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
            assertTrue(memory.search("wifi").isNotEmpty())
        } finally { controller.destroy() }
    }

    @Test fun offlineExcludesAllSavedServersEvenOnLoopback() {
        for (url in listOf("https://localhost/v1", "https://192.168.1.6/v1", "https://model.example/v1")) {
            settings.saveProfile(ModelProfile(name = url, providerId = "custom", baseUrl = url, apiKey = "", model = "test"))
        }
        settings.aiMode = AiMode.OFFLINE
        val router = AiRouter(app, settings, LocalServerManager(app, settings), { memory })
        for (kind in TaskKind.entries) assertTrue(router.plan("hello", kind).isEmpty())
    }

    @Test fun savedCredentialsRequireMatchingProviderAndOrigin() {
        val profile = ModelProfile(name = "Mine", providerId = "custom", baseUrl = "https://one.example/v1", apiKey = "dummy", model = "m")
        assertEquals("dummy", ModelProfile.fromJson(profile.toJson()).toConfig().apiKey)
        assertEquals("", ModelProfile.fromJson(profile.toJson().put("base", "https://two.example/v1")).toConfig().apiKey)
        assertEquals("", ModelProfile.fromJson(profile.toJson().put("provider", "openai")).toConfig().apiKey)
        assertEquals("", ModelProfile.fromJson(profile.toJson().also { it.remove("keyOrigin") }).toConfig().apiKey)
    }

    @Test fun screenInspectionWithholdsSensitiveTrees() {
        val root = AccessibilityNodeInfo.obtain()
        root.isPassword = true
        assertTrue(ScreenReader.containsSensitiveContent(root))
        root.isPassword = false
        root.inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        assertTrue(ScreenReader.containsSensitiveContent(root))
    }

    @Test fun screenValuesAreRedactedBeforeTheyReachTheModel() {
        assertEquals("[field contents hidden]", ScreenReader.redactValue("draft message", editable = true))
        assertEquals("[private text hidden]", ScreenReader.redactValue("verification code 123456", editable = false))
        assertEquals("[private text hidden]", ScreenReader.redactValue("1234 5678 9012", editable = false))
        assertEquals("[private text hidden]", ScreenReader.redactValue("user@example.com", editable = false))
        assertEquals("[private text hidden]", ScreenReader.redactValue("+1 (415) 555-0132", editable = false))
        assertEquals("[private text hidden]", ScreenReader.redactValue("DE89 3704 0044 0532 0130 00", editable = false))
        assertEquals("Search the web", ScreenReader.redactValue("Search the web", editable = false))
    }

    @Test fun screenLabelsCannotEchoEditableMessageOrSearchContents() {
        val privateDraft = setOf("Meet me at 19:30")
        assertEquals(
            "[field contents hidden]",
            ScreenReader.redactValue("Message draft: Meet me at 19:30", editable = false, hiddenValues = privateDraft),
        )
        assertEquals(
            "Message",
            ScreenReader.redactValue("Message", editable = false, hiddenValues = privateDraft),
        )
    }

    @Test fun screenshotsWithNonEmptyEditableFieldsAreBlocked() {
        val root = AccessibilityNodeInfo.obtain()
        root.isEditable = true
        root.text = "Private message draft"
        assertTrue(ScreenReader.containsSensitiveContent(root, blockNonEmptyEditable = true))
        assertFalse(ScreenReader.containsSensitiveContent(root, blockNonEmptyEditable = false))
    }

    @Test fun privateNumbersAndVerificationCodesWithholdTheWholeWindow() {
        val root = AccessibilityNodeInfo.obtain()
        root.text = "Verification code 123456"
        assertTrue(ScreenReader.containsSensitiveContent(root))
        root.text = "Welcome back"
        assertFalse(ScreenReader.containsSensitiveContent(root))
    }

    @Test fun sensitiveAndUnidentifiedControlsRequireThePersonAtTheScreen() {
        assertTrue(SensitiveActions.canNavigate("Search", false))
        for (label in listOf("Send", "Pay now", "भेजें", "")) assertFalse(SensitiveActions.canNavigate(label, false))
        assertFalse(SensitiveActions.isYes("okay but change the number first"))
    }

    @Test fun recentConversationIsNotSharedWithRemoteModelsByDefault() {
        val history = listOf(
            "Open my bank app" to "Opened the bank app.",
            "The verification code is 123456" to "I won't store that.",
        )
        assertEquals("", com.jarvis.assistant.agent.PhoneAgent.conversationContext(history, allowRemoteSharing = false))
        val shared = com.jarvis.assistant.agent.PhoneAgent.conversationContext(history, allowRemoteSharing = true)
        assertTrue(shared.contains("Open my bank app"))
        assertTrue(shared.contains("123456"))
        assertEquals("", com.jarvis.assistant.agent.PhoneAgent.conversationContext(emptyList(), allowRemoteSharing = true))
    }

    @Test fun phoneAgentDoesNotExposeRawGestureToolsToCloudModels() {
        val names = com.jarvis.assistant.agent.PhoneAgent.toolSpecs(onPhone = false, screenshots = true).map { it.name }
        assertTrue("tap" in names)
        assertTrue("scroll" in names)
        assertFalse("tap_point" in names)
        assertFalse("long_press" in names)
        assertFalse("swipe" in names)
        val pressKey = com.jarvis.assistant.agent.PhoneAgent.toolSpecs(onPhone = false, screenshots = true)
            .single { it.name == "press_key" }
        val allowedKeys = pressKey.parameters.getJSONObject("properties").getJSONObject("key").getJSONArray("enum")
        assertEquals(listOf("back", "home", "recents"), (0 until allowedKeys.length()).map { allowedKeys.getString(it) })
    }

    @Test fun runtimeWithoutOwnedChildCannotConnect() {
        assertEquals(com.jarvis.assistant.ai.ServerHealth.State.DOWN, EmbeddedRuntime.get(app).health())
        val factory = RuntimeSocketFactory { null }
        assertThrows(IOException::class.java) {
            factory.createSocket().connect(InetSocketAddress.createUnresolved("localhost", 80), 500)
        }
    }

    @After fun tearDown() {
        SecureKeyStore.setKeyProviderForTests(null)
    }
}
