package com.jarvis.assistant

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts provider credentials at rest with a non-exportable Android Keystore AES key.
 * The encrypted value is safe to keep in app-private SharedPreferences.
 */
internal object SecureKeyStore {
    private const val alias = "jarvis.credentials.aes.v1"
    private const val prefix = "enc:v1:"

    /*
     * Robolectric does not provide the AndroidKeyStore security provider. Unit tests may
     * explicitly inject a software test key; the production default always uses Android
     * Keystore and never falls back to software storage on a device.
     */
    @Volatile
    private var testKeyProvider: (() -> SecretKey)? = null

    internal fun setKeyProviderForTests(provider: (() -> SecretKey)?) {
        testKeyProvider = provider
    }

    fun encrypt(context: Context, value: String): String {
        if (value.isEmpty() || value.startsWith(prefix)) return value
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val packed = byteArrayOf(cipher.iv.size.toByte()) + cipher.iv + encrypted
        return prefix + Base64.encodeToString(packed, Base64.NO_WRAP)
    }

    fun decrypt(context: Context, value: String): String {
        if (value.isEmpty() || !value.startsWith(prefix)) return value
        val packed = Base64.decode(value.removePrefix(prefix), Base64.NO_WRAP)
        require(packed.isNotEmpty()) { "Stored credential is malformed." }
        val ivLength = packed[0].toInt() and 0xff
        require(ivLength in 12..16 && packed.size > 1 + ivLength) { "Stored credential is malformed." }
        val iv = packed.copyOfRange(1, 1 + ivLength)
        val ciphertext = packed.copyOfRange(1 + ivLength, packed.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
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
