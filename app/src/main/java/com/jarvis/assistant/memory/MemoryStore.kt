package com.jarvis.assistant.memory

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import com.jarvis.assistant.R
import com.jarvis.assistant.SecureKeyStore
import com.jarvis.assistant.router.AppMatcher

/**
 * Private SQLite storage for taught app names, notes and task history. Replay steps are read by the history
 * screen. Only eligible task titles can enter a model prompt. Call database methods from a worker thread.
 */
class MemoryStore private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    private val appContext = context.applicationContext

    enum class Kind { ALIAS, FACT, TASK }

    /** One row as shown in the Memories screen. */
    data class Item(val kind: Kind, val id: Long, val title: String, val detail: String)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE alias(id INTEGER PRIMARY KEY AUTOINCREMENT, phrase TEXT NOT NULL UNIQUE, target TEXT NOT NULL, " +
                "label TEXT NOT NULL, hits INTEGER NOT NULL DEFAULT 0, updated INTEGER NOT NULL)",
        )
        db.execSQL(
            "CREATE TABLE fact(id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT NOT NULL, style INTEGER NOT NULL DEFAULT 0, " +
                "updated INTEGER NOT NULL)",
        )
        createTaskTable(db)
        addReplaySchema(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createTaskTable(db)
        if (oldVersion < 3) addReplaySchema(db)
        if (oldVersion < 4) migrateLegacyText(db)
    }

    private fun createTaskTable(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS task(id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT NOT NULL, ok INTEGER NOT NULL, updated INTEGER NOT NULL)")
    }

    private fun addReplaySchema(db: SQLiteDatabase) {
        // Older entries have only their command and outcome. Keep them available in history.
        db.execSQL("ALTER TABLE task ADD COLUMN state TEXT")
        db.execSQL("ALTER TABLE task ADD COLUMN for_context INTEGER NOT NULL DEFAULT 1")
        db.execSQL("CREATE TABLE task_step(id INTEGER PRIMARY KEY, task_id INTEGER NOT NULL REFERENCES task(id) ON DELETE CASCADE, label TEXT NOT NULL)")
        db.execSQL("CREATE INDEX task_step_order ON task_step(task_id, id)")
    }

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onOpen(db: SQLiteDatabase) {
        // If Keystore access is temporarily unavailable, still recover task state without writing plaintext.
        val interrupted = runCatching { encryptText("Interrupted") }.getOrNull()
        db.transaction {
            if (interrupted != null) {
                execSQL(
                    "INSERT INTO task_step(task_id,label) SELECT id, ? FROM task WHERE state = 'Running'",
                    arrayOf(interrupted),
                )
            }
            execSQL("UPDATE task SET state = 'Interrupted' WHERE state = 'Running'")
        }
    }

    private fun encryptText(value: String): String = SecureKeyStore.encrypt(appContext, value)

    private fun decryptText(value: String): String = SecureKeyStore.decrypt(appContext, value)

    /**
     * Existing version-3 databases contain plaintext personal notes and replay history. Encrypt every
     * user-controlled text column in one transaction, then remove the plaintext FTS index. The row IDs,
     * timestamps and task states remain unchanged.
     */
    private fun migrateLegacyText(db: SQLiteDatabase) {
        // SQLiteOpenHelper already wraps onUpgrade in a transaction. Avoid starting a nested
        // transaction there, while keeping direct migration calls atomic in tests/tools.
        if (db.inTransaction()) {
            migrateLegacyTextRows(db)
        } else {
            db.transaction { migrateLegacyTextRows(db) }
        }
    }

    private fun migrateLegacyTextRows(db: SQLiteDatabase) {
        encryptLegacyColumn(db, "alias", "phrase")
        encryptLegacyColumn(db, "alias", "target")
        encryptLegacyColumn(db, "alias", "label")
        encryptLegacyColumn(db, "fact", "text")
        encryptLegacyColumn(db, "task", "text")
        encryptLegacyColumn(db, "task_step", "label")
        db.execSQL("DROP TABLE IF EXISTS fact_fts")
    }

    private fun encryptLegacyColumn(db: SQLiteDatabase, table: String, column: String) {
        val rows = db.rawQuery("SELECT id, $column FROM $table", null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getLong(0) to cursor.getString(1).orEmpty())
            }
        }
        // Close the read cursor before updating the same table.
        rows.forEach { (id, value) ->
            if (value.isNotEmpty() && !SecureKeyStore.isEncrypted(value)) {
                val updated = ContentValues().apply { put(column, encryptText(value)) }
                db.update(table, updated, "id = ?", arrayOf(id.toString()))
            }
        }
    }

    // ---- App names the user taught ----

    /** Remembers that saying [phrase] means the app with package [target]. Replaces an older meaning. */
    fun addAlias(phrase: String, target: String, label: String) {
        val key = AppMatcher.cleanQuery(phrase)
        if (key.isEmpty() || target.isBlank()) return
        upsertAlias(key, target, label)
    }

    private fun upsertAlias(phrase: String, target: String, label: String) {
        val db = writableDatabase
        // Randomized AES-GCM ciphertext cannot be used as a UNIQUE/search key. Compare the small
        // alias table after decrypting in memory, then update by its stable row ID.
        val existingId = db.rawQuery("SELECT id, phrase FROM alias", null).use { cursor ->
            var found: Long? = null
            while (cursor.moveToNext()) {
                if (decryptText(cursor.getString(1)) == phrase) {
                    found = cursor.getLong(0)
                    break
                }
            }
            found
        }
        val values = ContentValues().apply {
            put("phrase", encryptText(phrase))
            put("target", encryptText(target))
            put("label", encryptText(label.take(60)))
            put("hits", 0)
            put("updated", System.currentTimeMillis())
        }
        if (existingId != null) db.update("alias", values, "id = ?", arrayOf(existingId.toString()))
        else db.insert("alias", null, values)
    }

    /** Teaches that [phrase] (as the recognizer hears it) means [meaning]. Stored as an alias whose target starts with "text:". */
    fun addPhraseCorrection(phrase: String, meaning: String) {
        val key = AppMatcher.cleanQuery(phrase)
        if (key.isEmpty() || meaning.isBlank()) return
        upsertAlias(key, "text:" + meaning.trim().take(60), meaning.trim().take(60))
    }

    /** All taught phrase corrections: what the recognizer hears -> what the user means. */
    fun phraseCorrections(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        readableDatabase.rawQuery("SELECT phrase, target FROM alias", null).use { cursor ->
            while (cursor.moveToNext()) {
                val target = decryptText(cursor.getString(1))
                if (target.startsWith("text:")) out[decryptText(cursor.getString(0))] = target.removePrefix("text:")
            }
        }
        return out
    }

    /** Package name taught for [phrase], or null. Counts a use. */
    fun appAlias(phrase: String): String? {
        val db = writableDatabase
        var id: Long? = null
        var target: String? = null
        db.rawQuery("SELECT id, phrase, target FROM alias", null).use { cursor ->
            while (cursor.moveToNext()) {
                if (decryptText(cursor.getString(1)) == phrase) {
                    id = cursor.getLong(0)
                    target = decryptText(cursor.getString(2))
                    break
                }
            }
        }
        val rowId = id ?: return null
        val result = target.orEmpty()
        if (result.startsWith("text:")) return null // a phrase correction, not an app
        db.execSQL("UPDATE alias SET hits = hits + 1 WHERE id = ?", arrayOf(rowId))
        return result
    }

    // ---- Notes the user asked to keep ----

    /** Saves a note. Identical notes are not duplicated. Keeps at most [MAX_FACTS] notes (oldest plain ones go first). */
    fun addFact(text: String, style: Boolean): Long {
        val clean = MemoryPrompt.sanitize(text, 200)
        if (clean.length < 3) return -1
        val db = writableDatabase
        val existing = db.rawQuery("SELECT id, text FROM fact", null).use { cursor ->
            var found = -1L
            while (cursor.moveToNext()) {
                if (decryptText(cursor.getString(1)).equals(clean, ignoreCase = true)) {
                    found = cursor.getLong(0)
                    break
                }
            }
            found
        }
        if (existing >= 0) {
            db.execSQL("UPDATE fact SET updated = ?, style = ? WHERE id = ?", arrayOf(System.currentTimeMillis(), if (style) 1 else 0, existing))
            return existing
        }
        val v = ContentValues().apply {
            put("text", encryptText(clean))
            put("style", if (style) 1 else 0)
            put("updated", System.currentTimeMillis())
        }
        val id = db.insert("fact", null, v)
        prune(db)
        return id
    }

    fun updateFact(id: Long, text: String) {
        val clean = MemoryPrompt.sanitize(text, 200)
        if (clean.length < 3) return
        val db = writableDatabase
        db.execSQL("UPDATE fact SET text = ?, updated = ? WHERE id = ?", arrayOf(encryptText(clean), System.currentTimeMillis(), id))
    }

    /** Notes about how to answer (short answers, language), always sent along with a request. */
    fun styleFacts(limit: Int = 5): List<MemoryFact> =
        readFacts("SELECT id, text, style FROM fact WHERE style = 1 ORDER BY updated DESC LIMIT ?", arrayOf(limit.toString()))

    /** Notes related to [query]: full-text search when available, otherwise a plain word match. */
    fun search(query: String, limit: Int = 4): List<MemoryFact> {
        val terms = MemoryPrompt.searchTerms(query).map { it.lowercase() }
        if (terms.isEmpty()) return emptyList()
        // The text column is authenticated ciphertext, so matching happens only after decryption in memory.
        readableDatabase.rawQuery("SELECT id, text, style FROM fact ORDER BY updated DESC", null).use { cursor ->
            val out = ArrayList<MemoryFact>()
            while (cursor.moveToNext() && out.size < limit) {
                val text = decryptText(cursor.getString(1))
                if (text.isNotEmpty() && terms.any { text.lowercase().contains(it) }) {
                    out += MemoryFact(cursor.getLong(0), text, cursor.getInt(2) == 1)
                }
            }
            return out
        }
    }

    /**
     * The memory block for a prompt. Style notes always go in. Other notes go only to models running on the phone,
     * unless [shareWithCloud] is on.
     */
    fun promptContext(task: String, toLocal: Boolean, shareWithCloud: Boolean): String {
        val style = styleFacts()
        val shareable = toLocal || shareWithCloud
        val relevant = if (shareable) search(task) else emptyList()
        val tasks = if (shareable) relatedTasks(task) else emptyList()
        return MemoryPrompt.build(style, relevant, tasks)
    }

    // ---- Tasks that were done ----

    /** Remembers that a task was done (a short, cleaned line). Only the most recent [MAX_TASKS] are kept. */
    fun addTask(text: String, ok: Boolean) {
        if (MemoryPrompt.sanitize(text, 80).length >= 3) insertTask(text, ok, state = null, forContext = true)
    }

    fun startTask(text: String, forContext: Boolean): Long? =
        insertTask(text, ok = false, state = "Running", forContext = forContext)

    private fun insertTask(text: String, ok: Boolean, state: String?, forContext: Boolean): Long? {
        val clean = MemoryPrompt.sanitize(text, 80)
        if (clean.isEmpty() || SensitiveFilter.isSensitive(text) || SensitiveFilter.isSensitive(clean)) return null
        val values = ContentValues().apply {
            put("text", encryptText(clean))
            put("ok", ok)
            put("updated", System.currentTimeMillis())
            put("state", state)
            put("for_context", forContext)
        }
        return writableDatabase.transaction {
            val id = insertOrThrow("task", null, values)
            if (state == "Running") appendStep(id, "Received the command.")
            execSQL("DELETE FROM task WHERE id NOT IN (SELECT id FROM task ORDER BY id DESC LIMIT $MAX_TASKS)")
            id
        }
    }

    fun appendStep(id: Long, label: String) {
        val clean = MemoryPrompt.sanitize(label, 160)
        if (clean.isBlank() || SensitiveFilter.isSensitive(label)) return
        // A user can delete an entry while its task is still running.
        writableDatabase.execSQL("INSERT INTO task_step(task_id, label) SELECT id, ? FROM task WHERE id = ? AND state = 'Running'", arrayOf(encryptText(clean), id))
    }

    fun finishTask(id: Long, state: String) {
        writableDatabase.transaction {
            appendStep(id, state)
            execSQL("UPDATE task SET state = ?, ok = ? WHERE id = ? AND state = 'Running'",
                arrayOf(state, if (state == "Completed") 1 else 0, id))
        }
    }

    fun steps(id: Long): List<String> = readableDatabase.rawQuery(
        "SELECT label FROM task_step WHERE task_id = ? ORDER BY id", arrayOf(id.toString())
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(decryptText(cursor.getString(0))) } }

    fun history(limit: Int = MAX_TASKS): List<Item> = readableDatabase.rawQuery(
        "SELECT id, text, COALESCE(state, CASE ok WHEN 1 THEN 'Completed' ELSE 'Failed' END), updated FROM task ORDER BY id DESC LIMIT ?",
        arrayOf(limit.toString())
    ).use { cursor ->
        val date = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
        fun stateLabel(state: String): String = appContext.getString(when (state) {
            "Completed" -> R.string.state_completed
            "Failed" -> R.string.state_failed_task
            "Running" -> R.string.state_running
            "Interrupted" -> R.string.state_interrupted
            "Cancelled" -> R.string.state_cancelled
            else -> R.string.state_failed_task
        })
        buildList {
            while (cursor.moveToNext()) {
                val whenStarted = date.format(java.util.Date(cursor.getLong(3)))
                add(Item(Kind.TASK, cursor.getLong(0), decryptText(cursor.getString(1)), "${stateLabel(cursor.getString(2))} · $whenStarted"))
            }
        }
    }

    fun clearHistory() { writableDatabase.delete("task", null, null) }

    /** Earlier tasks that share words with [query], newest first. */
    fun relatedTasks(query: String, limit: Int = 3): List<String> {
        val terms = MemoryPrompt.searchTerms(query).map { it.lowercase() }
        if (terms.isEmpty()) return emptyList()
        return readableDatabase.rawQuery(
            "SELECT text, ok FROM task WHERE for_context = 1 AND (state IS NULL OR state IN ('Completed','Failed')) ORDER BY id DESC",
            null,
        ).use { cursor ->
            val out = ArrayList<String>()
            while (cursor.moveToNext() && out.size < limit) {
                val text = decryptText(cursor.getString(0))
                if (text.isNotEmpty() && terms.any { text.lowercase().contains(it) }) {
                    out += text + if (cursor.getInt(1) == 1) "" else " (did not work)"
                }
            }
            out
        }
    }

    // ---- Viewing, editing, deleting ----

    fun all(): List<Item> {
        val db = readableDatabase
        val items = ArrayList<Item>()
        db.rawQuery("SELECT id, phrase, label FROM alias ORDER BY updated DESC", null).use { cursor ->
            while (cursor.moveToNext()) {
                val phrase = decryptText(cursor.getString(1))
                val label = decryptText(cursor.getString(2))
                items += Item(Kind.ALIAS, cursor.getLong(0), appContext.getString(R.string.alias_opens, phrase, label), appContext.getString(R.string.detail_app_name))
            }
        }
        db.rawQuery("SELECT id, text, style FROM fact ORDER BY updated DESC", null).use { cursor ->
            while (cursor.moveToNext()) {
                val detail = if (cursor.getInt(2) == 1) R.string.detail_how_to_answer else R.string.detail_note
                items += Item(Kind.FACT, cursor.getLong(0), decryptText(cursor.getString(1)), appContext.getString(detail))
            }
        }
        items += history(30)
        return items
    }

    fun delete(kind: Kind, id: Long) {
        val db = writableDatabase
        when (kind) {
            Kind.ALIAS -> db.delete("alias", "id = ?", arrayOf(id.toString()))
            Kind.TASK -> db.delete("task", "id = ?", arrayOf(id.toString()))
            Kind.FACT -> db.delete("fact", "id = ?", arrayOf(id.toString()))
        }
    }

    /** Deletes notes that mention [what] and app names that match it. Returns how many were removed. */
    fun forget(what: String): Int {
        val w = what.trim().lowercase()
        if (w.isEmpty()) return 0

        val db = writableDatabase
        var removed = 0

        // Aliases can be short, so compare decrypted phrase/label values exactly.
        val phrase = AppMatcher.cleanQuery(what)
        val aliasIds = db.rawQuery("SELECT id, phrase, label FROM alias", null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    if (decryptText(cursor.getString(1)) == phrase || decryptText(cursor.getString(2)).lowercase() == w) {
                        add(cursor.getLong(0))
                    }
                }
            }
        }
        aliasIds.forEach { removed += db.delete("alias", "id = ?", arrayOf(it.toString())) }

        // Avoid deleting unrelated facts from very short search terms.
        if (w.length < 3) return removed

        val factIds = db.rawQuery("SELECT id, text FROM fact", null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    if (decryptText(cursor.getString(1)).lowercase().contains(w)) add(cursor.getLong(0))
                }
            }
        }
        factIds.forEach { delete(Kind.FACT, it); removed++ }
        return removed
    }

    fun clearAll() {
        val db = writableDatabase
        db.delete("alias", null, null)
        db.delete("fact", null, null)
        db.delete("task", null, null)

    }

    // ---- helpers ----

    private fun readFacts(sql: String, args: Array<String>): List<MemoryFact> =
        readableDatabase.rawQuery(sql, args).use { c: Cursor ->
            val out = ArrayList<MemoryFact>()
            while (c.moveToNext()) out += MemoryFact(c.getLong(0), decryptText(c.getString(1)), c.getInt(2) == 1)
            out
        }

    private fun prune(db: SQLiteDatabase) {
        val count = db.rawQuery("SELECT COUNT(*) FROM fact", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }
        if (count <= MAX_FACTS) return
        val victims = db.rawQuery(
            "SELECT id FROM fact WHERE style = 0 ORDER BY updated ASC LIMIT ?", arrayOf((count - MAX_FACTS).toString()),
        ).use {
            val l = ArrayList<Long>()
            while (it.moveToNext()) l += it.getLong(0)
            l
        }
        victims.forEach { id -> db.delete("fact", "id = ?", arrayOf(id.toString())) }
    }

    companion object {
        private const val DB_NAME = "jarvis_memory.db"
        private const val DB_VERSION = 4
        const val MAX_FACTS = 300
        const val MAX_TASKS = 100

        @Volatile private var instance: MemoryStore? = null

        fun get(context: Context): MemoryStore =
            instance ?: synchronized(this) { instance ?: MemoryStore(context).also { instance = it } }
    }
}
