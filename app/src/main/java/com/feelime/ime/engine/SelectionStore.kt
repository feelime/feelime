package com.feelime.ime.engine

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.util.concurrent.Executors

/** Loaded during engine warmup. Never read or write the database on a keystroke. */
internal object SelectionStore {
    private val writer = Executors.newSingleThreadExecutor()
    private var history: SelectionHistory? = null

    @Synchronized
    fun open(context: Context): SelectionHistory {
        history?.let { return it }
        val initial = linkedMapOf<String, Long>()
        val db = try {
            val file = File(context.noBackupFilesDir, "feelime-selections.db")
            val connection = SQLiteDatabase.openOrCreateDatabase(file, null)
            try {
                connection.execSQL("CREATE TABLE IF NOT EXISTS selections (entry TEXT UNIQUE, score INTEGER)")
                connection.rawQuery("SELECT entry,score FROM selections ORDER BY rowid", null).use { rows ->
                    while (rows.moveToNext()) initial[rows.getString(0)] = rows.getLong(1)
                }
                connection
            } catch (error: Exception) {
                connection.close()
                throw error
            }
        } catch (_: android.database.SQLException) {
            // An unavailable personal database must not disable text entry.
            null
        }
        return SelectionHistory(initial, { key, value, evicted ->
            if (db != null) writer.execute {
                try {
                    db.beginTransaction()
                    try {
                        if (evicted != null) db.delete("selections", "entry=?", arrayOf(evicted))
                        if (value == null) db.delete("selections", "entry=?", arrayOf(key))
                        else db.execSQL("INSERT OR REPLACE INTO selections(entry,score) VALUES (?,?)", arrayOf(key, value))
                        db.setTransactionSuccessful()
                    } finally {
                        db.endTransaction()
                    }
                } catch (_: android.database.SQLException) {
                    // No input text in diagnostics. Keep the in-memory ranking.
                    android.util.Log.w("FeelimeEngine", "Could not persist a selection")
                }
            }
        }).also { history = it }
    }
}
