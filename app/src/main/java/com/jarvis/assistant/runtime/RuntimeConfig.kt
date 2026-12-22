package com.jarvis.assistant.runtime

import java.security.SecureRandom

/** Fixed settings for the on-device model server. Pure, so the command line can be unit-tested. */
object RuntimeConfig {
    const val MODEL_FILE = "qwen2.5-1.5b-instruct-q4_k_m.gguf"
    const val MODEL_NAME = "qwen2.5-1.5b-instruct"
    const val BINARY = "libllama_server.so"
    const val BUILTIN_PROFILE_ID = "builtin-on-device-qwen"

    /**
     * Official model file at an immutable repository revision.
     * Size is pinned so the app can skip a fragile preliminary metadata request.
     * SHA-256 is checked over the complete file before it is installed.
     */
    val MODEL_URLS = listOf(
        "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/91cad51170dc346986eccefdc2dd33a9da36ead9/qwen2.5-1.5b-instruct-q4_k_m.gguf",
    )
    const val MODEL_SIZE_BYTES = 1_117_320_736L
    const val MODEL_SHA256 = "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e"

    /** Four threads on an 8-core phone: the big cores do the work, the small ones keep the rest of the phone responsive. */
    /** A preloaded APK can install its bundled model without a network request, even in Offline mode. */
    fun shouldPrepareMissingModelAutomatically(offlineMode: Boolean, bundledModel: Boolean): Boolean =
        !offlineMode || bundledModel

    fun threadsFor(cores: Int): Int = (cores / 2).coerceIn(2, 4)

    /**
     * The listener is a filesystem socket inside the application's private directory.
     */
    fun args(model: String, socketPath: String, apiKey: String, threads: Int, context: Int = 4096): List<String> = listOf(
        "-m", model,
        "--host", socketPath,
        "-c", context.toString(),
        "-t", threads.toString(),
        "-np", "1",
        "--cache-ram", "512",
        "--api-key", apiKey,
        "--no-webui",
    )

    fun newApiKey(): String {
        val bytes = ByteArray(24).also { SecureRandom().nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it) }
    }
}

/** What the runtime supervisor should do after a periodic check. */
object RuntimePolicy {
    enum class Action { NONE, RESTART, KILL_HUNG, STOP_IDLE }

    fun next(processAlive: Boolean, failedHealthChecks: Int, idleMs: Long, keepWarmMs: Long): Action = when {
        !processAlive -> if (keepWarmMs > 0 && idleMs > keepWarmMs) Action.STOP_IDLE else Action.RESTART
        failedHealthChecks >= 3 -> Action.KILL_HUNG
        keepWarmMs > 0 && idleMs > keepWarmMs -> Action.STOP_IDLE
        else -> Action.NONE
    }

    /** 2 s, 4 s, 8 s ... at most a minute. */
    fun restartDelayMs(consecutiveCrashes: Int): Long = (2000L shl (consecutiveCrashes - 1).coerceIn(0, 5)).coerceAtMost(60_000L)

    /** After this many crashes in a row the runtime stays down and says why, instead of restarting forever. */
    fun giveUp(consecutiveCrashes: Int) = consecutiveCrashes >= 5
}
