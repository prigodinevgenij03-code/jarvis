package com.jarvis.assistant

import android.content.Context
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import javax.crypto.AEADBadTagException

@RunWith(RobolectricTestRunner::class)
class SecureKeyStoreTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val preferences get() = context.getSharedPreferences("jarvis", Context.MODE_PRIVATE)

    @Before
    fun setUp() {
        preferences.edit().clear().commit()
        TestCredentialKey.install()
    }

    @After
    fun tearDown() {
        SecureKeyStore.setKeyProviderForTests(null)
        preferences.edit().clear().commit()
    }

    @Test
    fun encryptsAndDecryptsProviderCredentials() {
        val secret = "test-provider-secret-123"
        val encrypted = SecureKeyStore.encrypt(context, secret)
        assertTrue(encrypted.startsWith("enc:v1:"))
        assertNotEquals(secret, encrypted)
        assertEquals(secret, SecureKeyStore.decrypt(context, encrypted))
    }

    @Test
    fun encryptsCredentialsThatResembleTheStoragePrefix() {
        val secret = "enc:v1:this-is-a-user-supplied-secret"
        val encrypted = SecureKeyStore.encrypt(context, secret)
        assertTrue(encrypted.startsWith("enc:v1:"))
        assertNotEquals(secret, encrypted)
        assertEquals(secret, SecureKeyStore.decrypt(context, encrypted))
    }

    @Test
    fun usesANewNonceForEachEncryption() {
        val first = SecureKeyStore.encrypt(context, "same-secret")
        val second = SecureKeyStore.encrypt(context, "same-secret")
        assertNotEquals(first, second)
        assertEquals("same-secret", SecureKeyStore.decrypt(context, first))
        assertEquals("same-secret", SecureKeyStore.decrypt(context, second))
    }

    @Test
    fun rejectsModifiedCiphertext() {
        val encrypted = SecureKeyStore.encrypt(context, "secret-to-protect")
        val packed = Base64.decode(encrypted.removePrefix("enc:v1:"), Base64.NO_WRAP)
        packed[packed.lastIndex] = (packed.last().toInt() xor 0x01).toByte()
        val tampered = "enc:v1:" + Base64.encodeToString(packed, Base64.NO_WRAP)
        assertThrows(AEADBadTagException::class.java) {
            SecureKeyStore.decrypt(context, tampered)
        }
    }

    @Test
    fun migratesLegacyProviderKeysBeforeRemovingPlaintext() {
        preferences.edit()
            .putString("p.openai.key", "legacy-openai-secret")
            .putString("p.openai.model", "gpt-5")
            .putString("provider", "openai")
            .commit()

        val migrated = Settings(context).profiles()
        assertEquals("legacy-openai-secret", migrated.single { it.providerId == "openai" }.apiKey)

        val stored = preferences.getString("profiles", "[]").orEmpty()
        assertTrue(stored.contains("enc:v1:"))
        assertFalse(stored.contains("legacy-openai-secret"))
        assertEquals(null, preferences.getString("p.openai.key", null))
    }

    @Test
    fun storesProfileCloudVoiceAndRuntimeKeysEncryptedAtRest() {
        val settings = Settings(context)
        settings.saveProfile(
            ModelProfile(
                name = "Test",
                providerId = "openai",
                baseUrl = "https://api.openai.com/v1",
                apiKey = "profile-secret",
                model = "gpt-5",
            )
        )
        settings.saveCloudVoice(
            CloudVoiceConfig(
                id = "openai",
                apiKey = "voice-secret",
                model = "gpt-4o-mini-tts",
                voice = "onyx",
                baseUrl = "https://api.openai.com/v1",
            )
        )
        settings.runtimeApiKey = "runtime-secret"
        settings.appTips = "WhatsApp: do not show personal details on shared screens"

        val storedProfiles = preferences.getString("profiles", "[]").orEmpty()
        val storedVoice = preferences.getString("tts_openai_key", "").orEmpty()
        val storedRuntime = preferences.getString("runtime_key", "").orEmpty()
        val storedTips = preferences.getString("app_tips", "").orEmpty()

        for (secret in listOf("profile-secret", "voice-secret", "runtime-secret", "personal details")) {
            assertFalse(storedProfiles.contains(secret))
            assertFalse(storedVoice.contains(secret))
            assertFalse(storedRuntime.contains(secret))
            assertFalse(storedTips.contains(secret))
        }
        assertTrue(storedProfiles.contains("enc:v1:"))
        assertTrue(storedVoice.startsWith("enc:v1:"))
        assertTrue(storedRuntime.startsWith("enc:v1:"))
        assertTrue(storedTips.startsWith("enc:v1:"))
        assertEquals("profile-secret", settings.profiles().single().apiKey)
        assertEquals("voice-secret", settings.cloudVoice("openai").apiKey)
        assertEquals("runtime-secret", settings.runtimeApiKey)
        assertEquals("WhatsApp: do not show personal details on shared screens", settings.appTips)
    }

    @Test
    fun corruptedCiphertextDoesNotCrashSettingsOrBecomeAUsableKey() {
        val settings = Settings(context)
        val profile = ModelProfile(
            name = "Corrupt",
            providerId = "openai",
            baseUrl = "https://api.openai.com/v1",
            apiKey = "temporary-secret",
            model = "gpt-5",
        )
        settings.saveProfile(profile)
        val stored = JSONArray(preferences.getString("profiles", "[]"))
        stored.getJSONObject(0).put("key", "enc:v1:not-valid-ciphertext")
        preferences.edit().putString("profiles", stored.toString())
            .putString("tts_openai_key", "enc:v1:not-valid-ciphertext")
            .putString("runtime_key", "enc:v1:not-valid-ciphertext")
            .putString("notes", "enc:v1:not-valid-ciphertext")
            .commit()

        assertEquals("", settings.profiles().single().apiKey)
        assertEquals("", settings.cloudVoice("openai").apiKey)
        assertEquals("", settings.runtimeApiKey)
        assertEquals("", settings.personalNotes)
        assertEquals("enc:v1:not-valid-ciphertext", preferences.getString("runtime_key", null))
        assertEquals("enc:v1:not-valid-ciphertext", preferences.getString("notes", null))
    }

    @Test
    fun encryptsPersonalNotesAndMigratesLegacyPlaintext() {
        val settings = Settings(context)
        settings.personalNotes = "My family contact is saved under a private nickname"
        val encrypted = preferences.getString("notes", "").orEmpty()
        assertTrue(encrypted.startsWith("enc:v1:"))
        assertFalse(encrypted.contains("private nickname"))
        assertEquals("My family contact is saved under a private nickname", settings.personalNotes)

        preferences.edit().putString("notes", "legacy personal note").commit()
        assertEquals("legacy personal note", settings.personalNotes)
        val migrated = preferences.getString("notes", "").orEmpty()
        assertTrue(migrated.startsWith("enc:v1:"))
        assertFalse(migrated.contains("legacy personal note"))
    }

    @Test
    fun oldPlaintextProfileKeyIsRewrittenWhenRead() {
        val legacy = ModelProfile(
            name = "Old",
            providerId = "openai",
            baseUrl = "https://api.openai.com/v1",
            apiKey = "old-profile-secret",
            model = "gpt-5",
        )
        preferences.edit()
            .putString("profiles", JSONArray().put(legacy.toJson()).toString())
            .commit()

        assertEquals("old-profile-secret", Settings(context).profiles().single().apiKey)
        val rewritten = preferences.getString("profiles", "[]").orEmpty()
        assertTrue(rewritten.contains("enc:v1:"))
        assertFalse(rewritten.contains("old-profile-secret"))
    }
}
