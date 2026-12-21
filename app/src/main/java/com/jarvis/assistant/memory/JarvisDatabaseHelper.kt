package com.jarvis.assistant.memory

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.jarvis.assistant.SecureKeyStore
import android.database.sqlite.SQLiteOpenHelper

/**
 * SQLite database helper for persistent JARVIS memory, user preferences,
 * app aliases, and learned command corrections.
 */
class JarvisDatabaseHelper(context: Context) : SQLiteOpenHelper(context.applicationContext, DATABASE_NAME, null, DATABASE_VERSION) {

    private val appContext = context.applicationContext

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS memories (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                category TEXT NOT NULL,
                key_text TEXT NOT NULL,
                value_text TEXT NOT NULL,
                confidence REAL DEFAULT 1.0,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            );
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS aliases (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                trigger_phrase TEXT UNIQUE NOT NULL,
                target_name TEXT NOT NULL,
                alias_type TEXT NOT NULL DEFAULT 'app',
                created_at INTEGER NOT NULL
            );
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS command_corrections (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                original_phrase TEXT UNIQUE NOT NULL,
                corrected_action TEXT NOT NULL,
                usage_count INTEGER DEFAULT 1,
                updated_at INTEGER NOT NULL
            );
            """.trimIndent()
        )

        // Store built-in aliases encrypted at rest, just like aliases learned later.
        listOf(
            "yt" to "YouTube",
            "insta" to "Instagram",
            "fb" to "Facebook",
            "wp" to "WhatsApp",
        ).forEach { (trigger, target) ->
            val values = ContentValues().apply {
                put("trigger_phrase", SecureKeyStore.encrypt(appContext, trigger))
                put("target_name", SecureKeyStore.encrypt(appContext, target))
                put("alias_type", "app")
                put("created_at", System.currentTimeMillis())
            }
            db.insertWithOnConflict("aliases", null, values, SQLiteDatabase.CONFLICT_IGNORE)
        }
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.rawQuery("PRAGMA secure_delete = ON", null).use { cursor -> cursor.moveToFirst() }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2 && newVersion >= 2) {
            encryptColumn(db, "memories", "key_text")
            encryptColumn(db, "memories", "value_text")
            encryptColumn(db, "aliases", "trigger_phrase")
            encryptColumn(db, "aliases", "target_name")
            encryptColumn(db, "command_corrections", "original_phrase")
            encryptColumn(db, "command_corrections", "corrected_action")
        }
    }

    private fun encryptColumn(db: SQLiteDatabase, table: String, column: String) {
        val rows = db.rawQuery("SELECT id, $column FROM $table", null).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getLong(0) to cursor.getString(1)) }
        }
        rows.forEach { (id, value) ->
            if (!value.startsWith("enc:v1:")) {
                db.execSQL("UPDATE $table SET $column = ? WHERE id = ?", arrayOf(SecureKeyStore.encrypt(appContext, value), id))
            }
        }
    }

    companion object {
        const val DATABASE_NAME = "jarvis_legacy_memory.db"
        const val DATABASE_VERSION = 2
    }
}
