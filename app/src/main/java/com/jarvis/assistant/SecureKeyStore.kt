package com.jarvis.assistant

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts credentials and private text at rest with a non-exportable Android Keystore AES key.
 * Production never falls back to software storage. Robolectric tests may explicitly inject a test key.
 */
internal object SecureKeyStore {
    private const val alias = "jarvis.credentials.aes.v1"
    private const val prefix = "enc:v1:"

    @Volatile
    private var testKeyProvider: (() -> SecretKey)? = null

    /** True after a value failed authentication or could not be decoded; callers must ask for re-entry. */
    @Volatile
    var lastDecryptFailed: Boolean = false
        private set

    internal fun setKeyProviderForTests(provider: (() -> SecretKey)?) {
        testKeyProvider = provider
    }

    fun isEncrypted(value: String): Boolean = value.startsWith(prefix)

    fun encrypt(context: Context, value: String): String {
        if (value.isEmpty()) return value
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        require(iv.size in 12..16) { "Android Keystore returned an invalid AES-GCM IV." }
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val packed = byteArrayOf(iv.size.toByte()) + iv + encrypted
        return prefix + Base64.encodeToString(packed, Base64.NO_WRAP)
    }

    /**
     * Legacy plaintext values are returned for one-time migration by Settings/MemoryStore.
     * Encrypted values that are malformed, modified or tied to a lost Keystore key fail closed:
     * they return an empty value and never crash app startup or leak ciphertext as plaintext.
     */
    fun decrypt(context: Context, value: String): String {
        if (value.isEmpty()) return value
        if (!isEncrypted(value)) return value
        return try {
            val packed = Base64.decode(value.removePrefix(prefix), Base64.NO_WRAP)
            require(packed.size > 1) { "Stored credential is malformed." }
            val ivLength = packed[0].toInt() and 0xff
            require(ivLength in 12..16 && packed.size > 1 + ivLength + 16) {
                "Stored credential is malformed."
            }
            val iv = packed.copyOfRange(1, 1 + ivLength)
            val ciphertext = packed.copyOfRange(1 + ivLength, packed.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8).also { lastDecryptFailed = false }
        } catch (_: Exception) {
            // Do not log the value or provider error: either could contain credential material.
            lastDecryptFailed = true
            ""
        }
    }

    private fun getOrCreateKey(): SecretKey {
        testKeyProvider?.let { return it() }

        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }
}
