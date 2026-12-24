package io.nekohasekai.sagernet.database

import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import dev.matrix.roomigrant.GenerateRoomMigrations
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.fmt.KryoConverters
import io.nekohasekai.sagernet.fmt.gson.GsonConverters
import kotlinx.coroutines.asExecutor

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [ProxyGroup::class, ProxyEntity::class, RuleEntity::class],
    version = 10,
    autoMigrations = [
        AutoMigration(from = 3, to = 4),
        AutoMigration(from = 4, to = 5),
        AutoMigration(from = 5, to = 6),
        AutoMigration(from = 6, to = 7),
        AutoMigration(from = 7, to = 8),
        AutoMigration(from = 8, to = 9),
        AutoMigration(from = 9, to = 10),
    ]
)
@TypeConverters(value = [KryoConverters::class, GsonConverters::class])
@GenerateRoomMigrations
abstract class SagerDatabase : RoomDatabase() {

    companion object {
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(database: SupportSQLiteDatabase) {
                val hasColumn = database.query("PRAGMA table_info(proxy_entities)").use { cursor ->
                    val name = cursor.getColumnIndexOrThrow("name")
                    var found = false
                    while (cursor.moveToNext()) {
                        if (cursor.getString(name) == "balancerBean") {
                            found = true
                            break
                        }
                    }
                    found
                }
                if (!hasColumn) {
                    database.execSQL("ALTER TABLE proxy_entities ADD COLUMN balancerBean BLOB DEFAULT NULL")
                }
            }
        }

        val instance by lazy {
            val app = SagerNet.application
            app.getDatabasePath(Key.DB_PROFILE).parentFile?.mkdirs()
            fun buildDatabase(): SagerDatabase {
                return Room.databaseBuilder(app, SagerDatabase::class.java, Key.DB_PROFILE)
                    .openHelperFactory(PreservingOpenHelper)
                    .setJournalMode(JournalMode.AUTOMATIC)
                    .allowMainThreadQueries()
                    .enableMultiInstanceInvalidation()
                    .addMigrations(MIGRATION_9_10)
                    .setQueryExecutor(kotlinx.coroutines.Dispatchers.IO.asExecutor())
                    .build()
            }
            openUserDatabase(app.getDatabasePath(Key.DB_PROFILE), ::buildDatabase)
        }

        val groupDao get() = instance.groupDao()
        val proxyDao get() = instance.proxyDao()
        val rulesDao get() = instance.rulesDao()

    }

    abstract fun groupDao(): ProxyGroup.Dao
    abstract fun proxyDao(): ProxyEntity.Dao
    abstract fun rulesDao(): RuleEntity.Dao

}
