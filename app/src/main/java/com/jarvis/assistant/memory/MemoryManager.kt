package com.jarvis.assistant.memory

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.util.Log
import com.jarvis.assistant.SecureKeyStore

data class MemoryItem(
    val id: Long,
    val category: String,
    val key: String,
    val value: String,
    val confidence: Float,
    val createdAt: Long,
    val updatedAt: Long
)

data class AliasItem(
    val id: Long,
    val trigger: String,
    val target: String,
    val type: String
)

data class CorrectionItem(
    val id: Long,
    val phrase: String,
    val action: String,
    val usageCount: Int
)

/**
 * Manages persistent local memories, user preferences, aliases, and learned corrections
 * without requiring model weight modifications or network connectivity.
 */
class MemoryManager(context: Context) {

    private val appContext = context.applicationContext
    private val helper = JarvisDatabaseHelper(appContext)

    private fun encrypt(value: String) = SecureKeyStore.encrypt(appContext, value)
    private fun decrypt(value: String) = if (!value.startsWith("enc:v1:")) value else runCatching { SecureKeyStore.decrypt(appContext, value) }.getOrDefault("")

    // In-memory cache for ultra-fast lookup (<1ms) on the voice execution path
    @Volatile private var cachedAliases = mutableMapOf<String, String>()
    @Volatile private var cachedCorrections = mutableMapOf<String, String>()

    init {
        refreshCache()
    }

    private fun refreshCache() {
        try {
            val aliases = mutableMapOf<String, String>()
            val corrections = mutableMapOf<String, String>()
            val db = helper.readableDatabase

            db.rawQuery("SELECT trigger_phrase, target_name FROM aliases", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val trigger = decrypt(cursor.getString(0)).lowercase().trim()
                    val target = decrypt(cursor.getString(1)).trim()
                    aliases[trigger] = target
                }
            }

            db.rawQuery("SELECT original_phrase, corrected_action FROM command_corrections", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val orig = decrypt(cursor.getString(0)).lowercase().trim()
                    val action = decrypt(cursor.getString(1)).trim()
                    corrections[orig] = action
                }
            }

            cachedAliases = aliases
            cachedCorrections = corrections
        } catch (e: Exception) {
            Log.e(TAG, "failed to refresh memory cache", e)
        }
    }

    fun savePreference(key: String, value: String) {
        saveItem("preference", key.trim(), value.trim())
    }

    fun saveFact(key: String, value: String) {
        saveItem("fact", key.trim(), value.trim())
    }

    private fun saveItem(category: String, key: String, value: String) {
        try {
            val db = helper.writableDatabase
            val now = System.currentTimeMillis()
            val cv = ContentValues().apply {
                put("category", category)
                put("key_text", key)
                put("value_text", value)
                put("confidence", 1.0f)
                put("updated_at", now)
            }
            val existingId = db.rawQuery("SELECT id, category, key_text FROM memories", null).use { cursor ->
                var found: Long? = null
                while (cursor.moveToNext() && found == null) {
                    if (cursor.getString(1) == category && decrypt(cursor.getString(2)).equals(key, ignoreCase = true)) found = cursor.getLong(0)
                }
                found
            }
            cv.put("key_text", encrypt(key))
            cv.put("value_text", encrypt(value))
            if (existingId != null) {
                db.update("memories", cv, "id = ?", arrayOf(existingId.toString()))
            } else {
                cv.put("created_at", now)
                db.insert("memories", null, cv)
            }
        } catch (e: Exception) {
            Log.e(TAG, "saveItem failed", e)
        }
    }

    fun saveAlias(trigger: String, target: String, type: String = "app") {
        try {
            val cleanTrigger = trigger.lowercase().trim()
            val cleanTarget = target.trim()
            val db = helper.writableDatabase
            val cv = ContentValues().apply {
                put("trigger_phrase", encrypt(cleanTrigger))
                put("target_name", encrypt(cleanTarget))
                put("alias_type", type)
                put("created_at", System.currentTimeMillis())
            }
            val oldIds = db.rawQuery("SELECT id, trigger_phrase FROM aliases", null).use { cursor ->
                buildList { while (cursor.moveToNext()) if (decrypt(cursor.getString(1)).equals(cleanTrigger, true)) add(cursor.getLong(0)) }
            }
            oldIds.forEach { db.delete("aliases", "id = ?", arrayOf(it.toString())) }
            db.insert("aliases", null, cv)
            cachedAliases[cleanTrigger] = cleanTarget
        } catch (e: Exception) {
            Log.e(TAG, "saveAlias failed", e)
        }
    }

    fun saveCorrection(phrase: String, action: String) {
        try {
            val cleanPhrase = phrase.lowercase().trim()
            val cleanAction = action.trim()
            val db = helper.writableDatabase
            val now = System.currentTimeMillis()

            val existing = db.rawQuery("SELECT id, original_phrase, usage_count FROM command_corrections", null).use { cursor ->
                var found: Pair<Long, Int>? = null
                while (cursor.moveToNext() && found == null) {
                    if (decrypt(cursor.getString(1)).equals(cleanPhrase, true)) found = cursor.getLong(0) to cursor.getInt(2)
                }
                found
            }
            if (existing != null) {
                val cv = ContentValues().apply {
                    put("corrected_action", encrypt(cleanAction))
                    put("usage_count", existing.second + 1)
                    put("updated_at", now)
                }
                db.update("command_corrections", cv, "id = ?", arrayOf(existing.first.toString()))
            } else {
                val cv = ContentValues().apply {
                    put("original_phrase", encrypt(cleanPhrase))
                    put("corrected_action", encrypt(cleanAction))
                    put("usage_count", 1)
                    put("updated_at", now)
                }
                db.insert("command_corrections", null, cv)
            }
            cachedCorrections[cleanPhrase] = cleanAction
        } catch (e: Exception) {
            Log.e(TAG, "saveCorrection failed", e)
        }
    }

    fun findAlias(trigger: String): String? {
        val q = trigger.lowercase().trim()
        return cachedAliases[q]
    }

    fun resolveAppAlias(name: String): String {
        val q = name.lowercase().trim()
        return cachedAliases[q] ?: name
    }

    fun findCorrection(phrase: String): String? {
        val q = phrase.lowercase().trim()
        return cachedCorrections[q]
    }

    fun getAllMemories(): List<MemoryItem> {
        val list = mutableListOf<MemoryItem>()
        try {
            val db = helper.readableDatabase
            db.rawQuery("SELECT id, category, key_text, value_text, confidence, created_at, updated_at FROM memories ORDER BY updated_at DESC", null).use { cursor ->
                while (cursor.moveToNext()) {
                    list += MemoryItem(
                        id = cursor.getLong(0),
                        category = cursor.getString(1),
                        key = decrypt(cursor.getString(2)),
                        value = decrypt(cursor.getString(3)),
                        confidence = cursor.getFloat(4),
                        createdAt = cursor.getLong(5),
                        updatedAt = cursor.getLong(6)
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "getAllMemories failed", e)
        }
        return list
    }

    fun getAllAliases(): List<AliasItem> {
        val list = mutableListOf<AliasItem>()
        try {
            val db = helper.readableDatabase
            db.rawQuery("SELECT id, trigger_phrase, target_name, alias_type FROM aliases ORDER BY trigger_phrase ASC", null).use { cursor ->
                while (cursor.moveToNext()) {
                    list += AliasItem(
                        id = cursor.getLong(0),
                        trigger = decrypt(cursor.getString(1)),
                        target = decrypt(cursor.getString(2)),
                        type = cursor.getString(3)
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "getAllAliases failed", e)
        }
        return list
    }

    fun deleteMemory(id: Long): Boolean {
        return try {
            helper.writableDatabase.delete("memories", "id = ?", arrayOf(id.toString())) > 0
        } catch (e: Exception) {
            false
        }
    }

    fun deleteAlias(trigger: String): Boolean {
        return try {
            val q = trigger.lowercase().trim()
            cachedAliases.remove(q)
            val db = helper.writableDatabase
            val ids = db.rawQuery("SELECT id, trigger_phrase FROM aliases", null).use { cursor ->
                buildList { while (cursor.moveToNext()) if (decrypt(cursor.getString(1)).equals(q, true)) add(cursor.getLong(0)) }
            }
            ids.forEach { db.delete("aliases", "id = ?", arrayOf(it.toString())) }
            ids.isNotEmpty()
        } catch (e: Exception) {
            false
        }
    }

    fun clearAll() {
        try {
            val db = helper.writableDatabase
            db.execSQL("DELETE FROM memories")
            db.execSQL("DELETE FROM aliases")
            db.execSQL("DELETE FROM command_corrections")
            cachedAliases.clear()
            cachedCorrections.clear()
        } catch (e: Exception) {
            Log.e(TAG, "clearAll failed", e)
        }
    }

    /**
     * Builds a concise prompt context with stored preferences and facts
     * to inject into the LLM system prompt without overflowing the context.
     */
    fun getPromptContext(): String {
        val items = getAllMemories().take(10)
        if (items.isEmpty()) return ""
        val sb = StringBuilder("USER PREFERENCES & LEARNED FACTS:\n")
        items.forEach { item ->
            sb.append("- ").append(item.key).append(": ").append(item.value).append("\n")
        }
        return sb.toString().trim()
    }

    companion object {
        private const val TAG = "MemoryManager"

        @Volatile private var instance: MemoryManager? = null

        fun get(context: Context): MemoryManager =
            instance ?: synchronized(this) {
                instance ?: MemoryManager(context.applicationContext).also { instance = it }
            }
    }
}
