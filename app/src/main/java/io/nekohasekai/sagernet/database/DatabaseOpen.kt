// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.database

import android.database.sqlite.SQLiteDatabaseCorruptException
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import java.io.File

/** A transient I/O error is never permission to destroy a user's database. */
internal object PreservingOpenHelper : SupportSQLiteOpenHelper.Factory {
    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
        val delegate = configuration.callback
        val safe = object : SupportSQLiteOpenHelper.Callback(delegate.version) {
            override fun onConfigure(db: SupportSQLiteDatabase) = delegate.onConfigure(db)
            override fun onCreate(db: SupportSQLiteDatabase) = delegate.onCreate(db)
            override fun onOpen(db: SupportSQLiteDatabase) = delegate.onOpen(db)
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
                delegate.onUpgrade(db, oldVersion, newVersion)
            override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
                delegate.onDowngrade(db, oldVersion, newVersion)
            override fun onCorruption(db: SupportSQLiteDatabase) {
                // The default callback deletes the database and attached files.
                throw SQLiteDatabaseCorruptException("Database needs recovery")
            }
        }
        return FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(configuration.context)
                .name(configuration.name)
                .noBackupDirectory(configuration.useNoBackupDirectory)
                .allowDataLossOnRecovery(false)
                .callback(safe).build()
        )
    }
}

internal fun <T> retryDatabaseOpen(open: () -> T, diagnostic: () -> Unit): T {
    try {
        return open()
    } catch (first: Exception) {
        try {
            diagnostic()
        } catch (copyError: Exception) {
            first.addSuppressed(copyError)
        }
        try {
            return open()
        } catch (last: Exception) {
            throw IllegalStateException(
                "Database unavailable. Original files retained. Check storage and retry.", last
            ).apply { addSuppressed(first) }
        }
    }
}

internal fun <T : RoomDatabase> openUserDatabase(file: File, build: () -> T): T =
    retryDatabaseOpen({
        val database = build()
        try {
            database.openHelper.writableDatabase
            database
        } catch (failure: Exception) {
            runCatching { database.close() }
            throw failure
        }
    }, {
        // For diagnostics only. A live copy is never promoted to a recovery snapshot.
        if (file.isFile) {
            val base = File(file.parentFile, file.name + ".diagnostic")
            if (base.mkdir()) {
                for (suffix in listOf("", "-wal", "-shm", "-journal")) {
                    val source = File(file.parentFile, file.name + suffix)
                    if (source.isFile) source.copyTo(File(base, source.name))
                }
            }
        }
    })
