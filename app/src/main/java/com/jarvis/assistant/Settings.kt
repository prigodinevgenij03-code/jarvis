package com.jarvis.assistant

import android.annotation.SuppressLint
import android.content.Context
import com.jarvis.assistant.ai.AiMode
import com.jarvis.assistant.ai.Endpoints
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** The kind of wire API a provider speaks. */
enum class ApiKind { ANTHROPIC, OPENAI_COMPATIBLE }

/** A built-in provider preset. Every field except [kind] can be overridden by the user. */
data class ProviderPreset(
    val id: String,
    val label: String,
    val kind: ApiKind,
    val defaultBaseUrl: String,
    val defaultModel: String,
    val needsKey: Boolean,
)

val PROVIDERS = listOf(
    ProviderPreset("anthropic", "Claude (Anthropic)", ApiKind.ANTHROPIC, "https://api.anthropic.com", "claude-opus-5-5", true),
    ProviderPreset("openai", "OpenAI", ApiKind.OPENAI_COMPATIBLE, "https://api.openai.com/v1", "gpt-5", true),
    ProviderPreset("lmstudio", "LM Studio (local)", ApiKind.OPENAI_COMPATIBLE, "https://192.168.1.100:1234/v1", "local-model", false),
    ProviderPreset("ollama", "Ollama (local)", ApiKind.OPENAI_COMPATIBLE, "https://192.168.1.100:11434/v1", "qwen2.5:14b", false),
    ProviderPreset("openrouter", "OpenRouter", ApiKind.OPENAI_COMPATIBLE, "https://openrouter.ai/api/v1", "anthropic/claude-opus-5-5", true),
    // "auto": Jarvis picks the newest supported Gemini model for the key (see GeminiModels); a model ID can still be typed.
    ProviderPreset("gemini", "Google Gemini", ApiKind.OPENAI_COMPATIBLE, "https://generativelanguage.googleapis.com/v1beta/openai", "auto", true),
    ProviderPreset("groq", "Groq", ApiKind.OPENAI_COMPATIBLE, "https://api.groq.com/openai/v1", "llama-3.3-70b-versatile", true),
    ProviderPreset("custom", "Custom (OpenAI-compatible)", ApiKind.OPENAI_COMPATIBLE, "https://localhost:8080/v1", "", false),
)

/** A model the user has saved. Several can exist; one is primary, the rest are fallbacks in order. */
data class ModelProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val providerId: String,
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val effort: String = "medium",
    internal val runtimeClient: OkHttpClient? = null,
) {
    val preset get() = PROVIDERS.firstOrNull { it.id == providerId } ?: PROVIDERS.last()
    fun toConfig(): ProviderConfig {
        val fixed = preset.needsKey
        val url = if (fixed) preset.defaultBaseUrl else baseUrl
        val key = when {
            fixed && !Endpoints.sameOrigin(baseUrl, url) -> ""
            !fixed && providerId != "custom" -> ""
            else -> apiKey
        }
        return ProviderConfig(preset, url, key, model, if (preset.kind == ApiKind.ANTHROPIC) effort else "", runtimeClient)
    }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("provider", providerId).put("base", baseUrl)
        .put("key", apiKey).put("keyProvider", providerId).put("keyOrigin", Endpoints.credentialOrigin(baseUrl))
        .put("model", model).put("effort", effort)

    companion object {
        fun fromJson(o: JSONObject) = ModelProfile(
            o.getString("id"), o.optString("name"), o.optString("provider", "custom"), o.optString("base"),
            o.optString("key").takeIf {
                // Models saved before keys were tied to their provider and address have neither field; their key was
                // saved with this provider and address, so it is kept (it was silently dropped, which made a working
                // Gemini model report "no API key" after updating).
                !o.has("keyProvider") || (o.optString("keyProvider") == o.optString("provider") &&
                    o.optString("keyOrigin") == Endpoints.credentialOrigin(o.optString("base")))
            }.orEmpty(), o.optString("model"), o.optString("effort", "medium"),
        )
    }
}

/** Resolved settings for the provider the agent should talk to. */
data class ProviderConfig(
    val preset: ProviderPreset,
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    /** Claude only: "low" | "medium" | "high" | "xhigh" | "max" | "" (omit). */
    val effort: String,
    internal val runtimeClient: OkHttpClient? = null,
)

// These synchronous commits are intentional: encrypted migrations and legacy-key deletion must finish before return.
@SuppressLint("ApplySharedPref")
class Settings(context: Context) {
    private val prefsContext = context.applicationContext
    private val prefs = prefsContext.getSharedPreferences("jarvis", Context.MODE_PRIVATE)

    var maxSteps: Int
        get() = prefs.getInt("max_steps", 40)
        set(v) = prefs.edit().putInt("max_steps", v).apply()

    /** Whether the model may request screenshots (needs a vision-capable model and Android 11+). */
    var allowScreenshots: Boolean
        get() = prefs.getBoolean("screenshots", false) // opt in: screen images may contain private information
        set(v) = prefs.edit().putBoolean("screenshots", v).apply()

    var customWakePhrase: String
        get() = prefs.getString("custom_wake_phrase", "").orEmpty()
        set(v) = prefs.edit().putString("custom_wake_phrase", v).apply()

    val wakePromptPhrase get() = customWakePhrase.ifEmpty { com.jarvis.assistant.voice.WakePhrase.DEFAULT }

    var wakeWordEnabled: Boolean
        get() = prefs.getBoolean("wake_enabled", false)
        set(v) = prefs.edit().putBoolean("wake_enabled", v).apply()

    /** Whether the user has Jarvis switched on. Only the user changes this, so "Turn off" sticks. */
    var switchedOn: Boolean
        get() = prefs.getBoolean("switched_on", false)
        set(v) = prefs.edit().putBoolean("switched_on", v).apply()

    var startOnBoot: Boolean
        get() = prefs.getBoolean("boot", false)
        set(v) = prefs.edit().putBoolean("boot", v).apply()

    /** Free-form facts the agent should know, e.g. "My wife is saved as 'Amaka' in WhatsApp". */
    var personalNotes: String
        get() {
            val stored = prefs.getString("notes", "") ?: ""
            val value = runCatching { SecureKeyStore.decrypt(prefsContext, stored) }.getOrDefault("")
            if (value.isNotEmpty() && !stored.startsWith("enc:v1:")) {
                prefs.edit().putString("notes", SecureKeyStore.encrypt(prefsContext, value)).commit()
            }
            return value
        }
        set(v) = prefs.edit().putString("notes", SecureKeyStore.encrypt(prefsContext, v)).apply()

    /** The user's own app tips, one per line as "App name: tip". See [com.jarvis.assistant.agent.AppTips]. */
    var appTips: String
        get() {
            val stored = prefs.getString("app_tips", "") ?: ""
            val value = runCatching { SecureKeyStore.decrypt(prefsContext, stored) }.getOrDefault("")
            if (value.isNotEmpty() && !stored.startsWith("enc:v1:")) {
                prefs.edit().putString("app_tips", SecureKeyStore.encrypt(prefsContext, value)).commit()
            }
            return value
        }
        set(v) = prefs.edit().putString("app_tips", SecureKeyStore.encrypt(prefsContext, v)).apply()

    /** Show the task island at the top of the screen while Jarvis works. */
    var showIsland: Boolean
        get() = prefs.getBoolean("island", true)
        set(v) = prefs.edit().putBoolean("island", v).apply()

    /** Show the floating bubble over other apps (tap to talk). */
    var showBubble: Boolean
        get() = prefs.getBoolean("bubble", false)
        set(v) = prefs.edit().putBoolean("bubble", v).apply()

    /** Where the bubble was left: which side, and how far down the screen (0 top, 1 bottom). */
    var bubbleOnLeft: Boolean
        get() = prefs.getBoolean("bubble_left", false)
        set(v) = prefs.edit().putBoolean("bubble_left", v).apply()

    var bubbleY: Float
        get() = prefs.getFloat("bubble_y", 0.4f)
        set(v) = prefs.edit().putFloat("bubble_y", v).apply()

    var onboarded: Boolean
        get() = prefs.getBoolean("onboarded", false)
        set(v) = prefs.edit().putBoolean("onboarded", v).apply()

    // ---- Models ----

    /** Try the next saved model if the primary one fails mid-task. */
    var fallbackEnabled: Boolean
        get() = prefs.getBoolean("fallback", true)
        set(v) = prefs.edit().putBoolean("fallback", v).apply()

    fun profiles(): List<ModelProfile> {
        migrateLegacyProvider()
        val arr = JSONArray(prefs.getString("profiles", "[]"))
        var migrated = false
        val result = (0 until arr.length()).map { index ->
            val stored = arr.getJSONObject(index)
            val rawKey = stored.optString("key")
            // A corrupted or temporarily unavailable Keystore entry must not crash the whole app.
            // Keep the ciphertext intact and fail closed by presenting an empty credential.
            val plainKey = runCatching { SecureKeyStore.decrypt(prefsContext, rawKey) }.getOrDefault("")
            if (rawKey.isNotEmpty() && !rawKey.startsWith("enc:v1:")) {
                stored.put("key", SecureKeyStore.encrypt(prefsContext, plainKey))
                migrated = true
            }
            ModelProfile.fromJson(JSONObject(stored.toString()).put("key", plainKey))
        }
        if (migrated) prefs.edit().putString("profiles", arr.toString()).commit()
        return result
    }

    var primaryId: String?
        get() = prefs.getString("primary", null)?.takeIf { id -> profiles().any { it.id == id } } ?: profiles().firstOrNull()?.id
        set(v) = prefs.edit().putString("primary", v).apply()

    fun primary(): ModelProfile? = profiles().let { all -> all.firstOrNull { it.id == primaryId } ?: all.firstOrNull() }

    /** Primary first, then the others in the order they were added. */
    fun modelsInOrder(): List<ModelProfile> {
        val all = profiles()
        val p = primary() ?: return all
        return listOf(p) + all.filter { it.id != p.id }
    }

    fun saveProfile(profile: ModelProfile) {
        val all = profiles().toMutableList()
        val i = all.indexOfFirst { it.id == profile.id }
        if (i >= 0) all[i] = profile else all += profile
        writeProfiles(all)
        if (all.size == 1) primaryId = profile.id
    }

    fun deleteProfile(id: String) {
        writeProfiles(profiles().filter { it.id != id })
        if (prefs.getString("primary", null) == id) primaryId = profiles().firstOrNull()?.id
    }

    private fun writeProfiles(list: List<ModelProfile>) {
        val stored = JSONArray()
        list.forEach { profile ->
            stored.put(profile.toJson().put("key", SecureKeyStore.encrypt(prefsContext, profile.apiKey)))
        }
        prefs.edit().putString("profiles", stored.toString()).apply()
    }

    /** Earlier versions stored one setting per provider; turn any that were filled in into profiles. */
    private fun migrateLegacyProvider() {
        val existingProfiles = runCatching {
            JSONArray(prefs.getString("profiles", "[]")).length()
        }.getOrDefault(0)
        if (existingProfiles > 0) {
            // Previous releases could leave the old per-provider plaintext keys behind after
            // creating the profiles array. The profile entries are now the source of truth.
            val cleanup = prefs.edit()
            PROVIDERS.forEach { cleanup.remove("p.${it.id}.key") }
            cleanup.commit()
            return
        }
        val migrated = PROVIDERS.mapNotNull { p ->
            val key = prefs.getString("p.${p.id}.key", "")!!
            val model = prefs.getString("p.${p.id}.model", null)
            if (key.isBlank() && (p.needsKey || model == null)) return@mapNotNull null
            ModelProfile(
                name = p.label.substringBefore(" ("), providerId = p.id,
                baseUrl = prefs.getString("p.${p.id}.base", null) ?: p.defaultBaseUrl, apiKey = key,
                model = model ?: p.defaultModel, effort = prefs.getString("p.${p.id}.effort", "medium")!!.ifEmpty { "medium" },
            )
        }
        val legacyPrimary = prefs.getString("provider", null)
        writeProfiles(migrated)
        val cleanup = prefs.edit()
            .putString("primary", migrated.firstOrNull { it.providerId == legacyPrimary }?.id ?: migrated.firstOrNull()?.id)
        PROVIDERS.forEach { cleanup.remove("p.${it.id}.key") }
        cleanup.commit()
    }

    // ---- Voice ----

    /**
     * "kokoro" (natural on-device neural voice), "system" (Android text-to-speech), or the id of a
     * cloud voice in [CLOUD_VOICES] ("openai", "gemini", "elevenlabs", "fish", "custom").
     */
    var voiceEngine: String
        get() {
            val saved = prefs.getString("voice_engine", "system") ?: "system"
            // Kokoro's bundled model is English-only; Russian replies must use Android's ru-RU TTS
            // or an explicitly configured cloud voice, never the English Kokoro voice.
            return if (speechLanguage == "ru" && saved == "kokoro") "system" else saved
        }
        set(v) = prefs.edit().putString("voice_engine", v).apply()

    var kokoroSpeaker: Int
        get() = prefs.getInt("kokoro_sid", KOKORO_VOICES.first().sid)
        set(v) = prefs.edit().putInt("kokoro_sid", v).apply()

    var voiceSpeed: Float
        get() = prefs.getFloat("voice_speed", 1.0f)
        set(v) = prefs.edit().putFloat("voice_speed", v).apply()

    // ---- Cloud voices ----

    fun cloudVoice(id: String): CloudVoiceConfig {
        val preset = CLOUD_VOICES.first { it.id == id }
        val storedKey = prefs.getString("tts_${id}_key", "")!!
        val voiceKey = runCatching { SecureKeyStore.decrypt(prefsContext, storedKey) }.getOrDefault("")
        if (voiceKey.isNotEmpty() && !storedKey.startsWith("enc:v1:")) {
            prefs.edit().putString("tts_${id}_key", SecureKeyStore.encrypt(prefsContext, voiceKey)).commit()
        }
        return CloudVoiceConfig(
            id = id,
            apiKey = voiceKey.ifEmpty {
                when (id) {
                    "openai" -> keyFromModels("openai")
                    "gemini" -> keyFromModels("gemini")
                    else -> ""
                }
            },
            model = prefs.getString("tts_${id}_model", "")!!.ifEmpty { preset.defaultModel },
            voice = prefs.getString("tts_${id}_voice", null) ?: preset.defaultVoice,
            baseUrl = if (preset.editableUrl) prefs.getString("tts_${id}_url", "")!!.ifEmpty { preset.defaultBaseUrl } else preset.defaultBaseUrl,
        )
    }

    fun saveCloudVoice(c: CloudVoiceConfig) {
        prefs.edit()
            .putString("tts_${c.id}_key", SecureKeyStore.encrypt(prefsContext, c.apiKey.trim()))
            .putString("tts_${c.id}_model", c.model.trim())
            .putString("tts_${c.id}_voice", c.voice.trim())
            .putString("tts_${c.id}_url", c.baseUrl.trim().trimEnd('/'))
            .apply()
    }

    /** Re-use the key of an OpenAI or Gemini model the user already added, so they don't have to paste it twice. */
    private fun keyFromModels(provider: String): String =
        modelsInOrder().filter { it.providerId == provider }.firstNotNullOfOrNull { it.toConfig().apiKey.ifBlank { null } }.orEmpty()

    // ---- Conversation ----

    /** Let the user talk over Jarvis to interrupt it (the microphone stays on while it speaks). */
    var interruptByTalking: Boolean
        get() = prefs.getBoolean("barge_in", false)
        set(v) = prefs.edit().putBoolean("barge_in", v).apply()

    /** After answering, keep listening for a few seconds so a follow-up needs no wake word. */
    var followUp: Boolean
        get() = prefs.getBoolean("follow_up", false)
        set(v) = prefs.edit().putBoolean("follow_up", v).apply()

    // ---- Assistant behaviour ----

    /** AUTO, ONLINE or OFFLINE. Controls which model answers; simple phone actions never use a model. */
    var aiMode: AiMode
        get() = AiMode.parse(prefs.getString("ai_mode", null))
        set(v) = prefs.edit().putString("ai_mode", v.name).apply()

    /** Jarvis is Russian-first: command recognition, model prompts and speech stay in Russian. */
    var speechLanguage: String
        get() = "ru"
        set(@Suppress("UNUSED_PARAMETER") value) { prefs.edit().putString("speech_lang", "ru").apply() }

    /** Allow the Android speech service (often Google's online recognizer) to receive microphone audio. Off by default. */
    var allowGoogleSpeechRecognition: Boolean
        get() = prefs.getBoolean("allow_google_speech", false)
        set(v) = prefs.edit().putBoolean("allow_google_speech", v).apply()

    /** Ask before placing calls or sending messages. */
    var confirmSensitive: Boolean
        get() = prefs.getBoolean("confirm_sensitive", true)
        set(v) = prefs.edit().putBoolean("confirm_sensitive", v).apply()

    /** Let cloud models see memories you asked Jarvis to keep. Off by default: memories stay on the phone. */
    var shareMemoryWithCloud: Boolean
        get() = prefs.getBoolean("share_memory_cloud", false)
        set(v) = prefs.edit().putBoolean("share_memory_cloud", v).apply()

    // ---- Local model server (llama-server in Termux) ----

    /** Start the local server through Termux when it is needed and not running. */
    var localServerAutoStart: Boolean
        get() = prefs.getBoolean("local_autostart", false)
        set(v) = prefs.edit().putBoolean("local_autostart", v).apply()

    /** Script installed by termux/install-termux.sh. Resolve Termux's private data directory at runtime. */
    var termuxScriptPath: String
        get() = prefs.getString("termux_script", null) ?: defaultTermuxScript()
        set(v) = prefs.edit().putString("termux_script", v.ifBlank { defaultTermuxScript() }).apply()

    private fun defaultTermuxScript(): String = runCatching {
        val info = prefsContext.packageManager.getApplicationInfo("com.termux", 0)
        java.io.File(info.dataDir, "files/home/.jarvis/start-llama.sh").absolutePath
    }.getOrDefault("")

    /** Local date (yyyy-MM-dd) of the last daily greeting. Kept across restarts so Jarvis greets once per day. */
    var lastGreetingDate: String?
        get() = prefs.getString("last_greeting_date", null)
        set(v) = prefs.edit().putString("last_greeting_date", v).apply()

    /** Speak a chat answer sentence by sentence as it is written, instead of waiting for the whole answer. */
    var streamReplies: Boolean
        get() = prefs.getBoolean("stream_replies", true)
        set(v) = prefs.edit().putBoolean("stream_replies", v).apply()

    /** Save the latest 100 eligible tasks and their replay steps on this device. */
    var rememberTasks: Boolean
        get() = prefs.getBoolean("remember_tasks", false)
        set(v) = prefs.edit().putBoolean("remember_tasks", v).apply()

    // ---- On-device model runtime (llama-server shipped inside the app) ----

    /** Use the model server that ships inside the app. Turn off to rely on Termux or cloud models only. */
    var embeddedRuntimeEnabled: Boolean
        get() = prefs.getBoolean("embedded_runtime", true)
        set(v) = prefs.edit().putBoolean("embedded_runtime", v).apply()

    /** Random key the app uses to talk to its own model server; no other app knows it. */
    var runtimeApiKey: String
        get() {
            val stored = prefs.getString("runtime_key", "") ?: ""
            val value = runCatching { SecureKeyStore.decrypt(prefsContext, stored) }.getOrDefault("")
            if (value.isNotEmpty() && !stored.startsWith("enc:v1:")) {
                prefs.edit().putString("runtime_key", SecureKeyStore.encrypt(prefsContext, value)).commit()
            }
            return value
        }
        set(v) = prefs.edit().putString("runtime_key", SecureKeyStore.encrypt(prefsContext, v)).apply()

    /** Minutes without a request before the model is unloaded to free about 1 GB of memory. 0 = keep it loaded. */
    var runtimeKeepWarmMinutes: Int
        get() = prefs.getInt("runtime_keep_warm_min", 20)
        set(v) = prefs.edit().putInt("runtime_keep_warm_min", v.coerceAtLeast(0)).apply()

    /** Allow the 1 GB model download on mobile data. Off by default: it waits for Wi-Fi. */
    var downloadModelOnMobile: Boolean
        get() = prefs.getBoolean("model_download_mobile", false)
        set(v) = prefs.edit().putBoolean("model_download_mobile", v).apply()

    companion object {
        // Termux paths are resolved through PackageManager instead of assuming a fixed Android data directory.
    }
}

data class CloudVoiceConfig(val id: String, val apiKey: String, val model: String, val voice: String, val baseUrl: String)

data class CloudVoicePreset(
    val id: String,
    val name: String,
    val defaultModel: String,
    val defaultVoice: String,
    val defaultBaseUrl: String,
    /** Where to get a key. */
    @androidx.annotation.StringRes val keyHint: Int,
    /** What to put in the voice field. */
    @androidx.annotation.StringRes val voiceHint: Int,
    val needsKey: Boolean = true,
    val editableUrl: Boolean = false,
)

/** Voices that run in the cloud. Audio streams back as it's generated, so speech starts quickly. */
val CLOUD_VOICES = listOf(
    CloudVoicePreset(
        "openai", "OpenAI", "gpt-4o-mini-tts", "onyx", "https://api.openai.com/v1",
        keyHint = R.string.openai_key_hint,
        voiceHint = R.string.openai_voice_hint,
    ),
    CloudVoicePreset(
        // Gemini's own voices. "auto" picks the newest speech model for the key; the key of a Gemini model is reused.
        "gemini", "Google Gemini", "auto", "Charon", "https://generativelanguage.googleapis.com/v1beta",
        keyHint = R.string.gemini_voice_key_hint,
        voiceHint = R.string.gemini_voice_voice_hint,
    ),
    CloudVoicePreset(
        "elevenlabs", "ElevenLabs", "eleven_flash_v2_5", "JBFqnCBsd6RMkjVDRZzb", "https://api.elevenlabs.io/v1",
        keyHint = R.string.elevenlabs_key_hint,
        voiceHint = R.string.elevenlabs_voice_hint,
    ),
    CloudVoicePreset(
        "fish", "Fish Audio", "s2.1-pro", "", "https://api.fish.audio/v1",
        keyHint = R.string.fish_key_hint,
        voiceHint = R.string.fish_voice_hint,
    ),
    CloudVoicePreset(
        "custom", "Custom", "tts-1", "alloy", "https://192.168.1.10:8880/v1",
        keyHint = R.string.custom_voice_key_hint,
        voiceHint = R.string.custom_voice_voice_hint,
        needsKey = false, editableUrl = true,
    ),
)

data class KokoroVoice(val sid: Int, val name: String, val accent: String)

/** Speakers in the kokoro-en-v0_19 model; sid is the model's speaker id. British male first: it suits Jarvis. */
val KOKORO_VOICES = listOf(
    KokoroVoice(9, "George", "British male"),
    KokoroVoice(10, "Lewis", "British male"),
    KokoroVoice(7, "Emma", "British female"),
    KokoroVoice(8, "Isabella", "British female"),
    KokoroVoice(5, "Adam", "American male"),
    KokoroVoice(6, "Michael", "American male"),
    KokoroVoice(1, "Bella", "American female"),
    KokoroVoice(2, "Nicole", "American female"),
    KokoroVoice(3, "Sarah", "American female"),
    KokoroVoice(4, "Sky", "American female"),
    KokoroVoice(0, "Default", "American female"),
)
