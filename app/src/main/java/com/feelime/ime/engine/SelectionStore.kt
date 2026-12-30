package com.feelime.ime.engine

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.util.concurrent.Executors

/** Loaded during engine warmup. Never read or write the database on a keystroke. */
internal object SelectionStore {
    private val writer = Executors.newSingleThreadExecutor()
    private var history: SelectionHistory? = null
    private var database: SQLiteDatabase? = null
    // Changed only on the writer thread, under the history monitor. Each
    // record/remove captures it under that same monitor when it queues a write.
    private var generation = 0L
    // Incremented inside the history monitor for each selection or deletion.
    private var changes = 0L

    @Synchronized
    fun open(context: Context): SelectionHistory {
        if (database != null) return checkNotNull(history)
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
            initial.clear()
            // An unavailable personal database must not disable text entry.
            null
        }
        history?.let { current ->
            if (db != null) synchronized(current) {
                database = db
                current.reconnect(initial)
            }
            return current
        }
        database = db
        return SelectionHistory(initial, { key, value, evicted ->
            val db = database
            changes++
            val queued = generation
            if (db != null) writer.execute {
                if (queued != generation) return@execute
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
        }, spellings = CustomPhraseStore.selectionSpellings(context)).also { history = it }
    }

    // Called by the backup worker, never by the editor. A database error
    // must not turn an unreadable user dictionary into an empty backup.
    fun snapshot(context: Context): Map<String, Long> {
        val current = open(context)
        checkNotNull(database) { "Selection database unavailable" }
        return current.snapshot()
    }

    fun restore(context: Context, entries: Map<String, Long>, merge: Boolean = false): Boolean {
        val current = open(context)
        val db = database ?: return false
        val task = writer.submit<Boolean> {
            try {
                // If typing changes the merge target, retry once from the
                // fresh history. Pending writes survive a rolled-back attempt.
                repeat(2) {
                    val (revision, target) = synchronized(current) {
                        changes to if (merge) (current.merged(entries) ?: return@submit false) else entries
                    }
                    db.beginTransaction()
                    var ended = false
                    try {
                        db.delete("selections", null, null)
                        db.compileStatement("INSERT INTO selections(entry,score) VALUES (?,?)").use { insert ->
                            for ((key, score) in target) {
                                insert.bindString(1, key)
                                insert.bindLong(2, score)
                                insert.executeInsert()
                            }
                        }
                        if (!merge) {
                            db.setTransactionSuccessful()
                            ended = true
                            db.endTransaction()
                        }
                        synchronized(current) {
                            if (merge) {
                                if (revision != changes) return@repeat
                                db.setTransactionSuccessful()
                                ended = true
                                db.endTransaction()
                            }
                            generation++
                            current.replace(target)
                        }
                        return@submit true
                    } finally {
                        if (!ended) db.endTransaction()
                    }
                }
                false
            } catch (_: android.database.SQLException) {
                false
            }
        }
        // The transaction may already be committed. Finish observing the
        // actual result before propagating an interrupt to the caller.
        var interrupted = false
        try {
            while (true) {
                try {
                    return task.get()
                } catch (_: InterruptedException) {
                    interrupted = true
                } catch (error: java.util.concurrent.ExecutionException) {
                    if (error.cause is Error) throw error.cause!!
                    return false
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }
}
