// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.database

import android.util.AtomicFile
import androidx.sqlite.db.SupportSQLiteDatabase
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.preference.PublicDatabase
import java.io.File
import java.io.RandomAccessFile
import java.io.FileOutputStream
import java.util.UUID

/**
 * Recover a combined settings/profile restore if the process exits between
 * independent Room commits. The private marker contains a random ID only.
 * The undo image stays inside the settings database. Never roll it forward
 * over a later settings transaction once that restore has been finalized.
 */
internal object RestoreGuard {
    private val app get() = SagerNet.application
    private val directory get() = app.noBackupFilesDir
    private val marker get() = File(directory, "ownbox-restore.pending")
    private const val TOKEN = "ownbox_restore_token"
    private const val UNDO = "ownbox_settings_undo"

    private fun locked(action: () -> Unit) {
        RandomAccessFile(File(directory, "ownbox-restore.lock"), "rw").use { f ->
            f.channel.lock().use { action() }
        }
    }

    @Synchronized
    fun recoverIfNeeded() {
        if (marker.exists()) locked { recoverLocked() }
    }

    private fun saveToken(db: SupportSQLiteDatabase, batch: String) {
        db.execSQL("CREATE TABLE IF NOT EXISTS $TOKEN (batch TEXT NOT NULL)")
        db.execSQL("DELETE FROM $TOKEN")
        db.execSQL("INSERT INTO $TOKEN(batch) VALUES (?)", arrayOf(batch))
    }

    private fun token(db: SupportSQLiteDatabase): String? {
        db.query("SELECT 1 FROM sqlite_master WHERE type='table' AND name='$TOKEN'").use {
            if (!it.moveToFirst()) return null
        }
        return db.query("SELECT batch FROM $TOKEN").use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }

    private fun recoverLocked() {
        if (!marker.exists()) return
        val batch = UUID.fromString(String(AtomicFile(marker).readFully(), Charsets.UTF_8)).toString()
        check(app.getDatabasePath(Key.DB_PROFILE).isFile && app.getDatabasePath(Key.DB_PUBLIC).isFile) {
            "Restore interrupted. Both databases are required for recovery."
        }
        val p = SagerDatabase.instance
        val q = PublicDatabase.instance
        p.runInTransaction {
            val profilesApplied = token(p.openHelper.writableDatabase) == batch
            q.runInTransaction {
                val db = q.openHelper.writableDatabase
                val applied = token(db)
                if (applied != null) {
                    check(applied == batch) { "Restore batch mismatch" }
                    if (!profilesApplied) {
                        // DDL and both data writes are one transaction. If the
                        // undo table is missing the original store remains intact.
                        db.execSQL("DELETE FROM KeyValuePair")
                        db.execSQL("INSERT INTO KeyValuePair SELECT * FROM $UNDO")
                    }
                    db.execSQL("DROP TABLE $UNDO")
                    db.execSQL("DELETE FROM $TOKEN")
                }
            }
        }
        AtomicFile(marker).delete()
        check(!marker.exists()) { "Cannot finalize restore" }
    }

    @Synchronized
    fun restore(profiles: () -> Unit, settings: () -> Unit) = locked {
        recoverLocked()
        val p = SagerDatabase.instance
        val q = PublicDatabase.instance
        val batch = UUID.randomUUID().toString()
        val file = AtomicFile(marker)
        // AtomicFile on older Android versions writes the marker in place.
        // A kill during the first write must not leave a truncated UUID at boot.
        val pending = File(directory, "ownbox-restore.staging")
        try {
            FileOutputStream(pending).use {
                it.write(batch.toByteArray(Charsets.UTF_8))
                it.fd.sync()
            }
            check(!marker.exists() && pending.renameTo(marker)) { "Cannot stage restore" }
        } finally {
            pending.delete()
        }
        check(String(file.readFully(), Charsets.UTF_8) == batch)
        try {
            p.runInTransaction {
                profiles()
                q.runInTransaction {
                    val db = q.openHelper.writableDatabase
                    db.execSQL("CREATE TABLE $UNDO AS SELECT * FROM KeyValuePair")
                    settings()
                    saveToken(db, batch)
                }
                saveToken(p.openHelper.writableDatabase, batch)
            }
        } finally {
            recoverLocked()
        }
    }
}
