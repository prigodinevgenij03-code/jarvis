package com.jarvis.assistant

import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/**
 * Explicit software-key fixture for Robolectric tests only.
 * Production code continues to use the AndroidKeyStore backend by default.
 */
internal object TestCredentialKey {
    private val key: SecretKey = SecretKeySpec(ByteArray(32) { index -> (index * 7 + 11).toByte() }, "AES")

    fun install() {
        SecureKeyStore.setKeyProviderForTests { key }
    }
}
