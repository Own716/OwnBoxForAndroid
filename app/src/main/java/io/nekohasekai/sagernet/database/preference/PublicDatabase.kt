package io.nekohasekai.sagernet.database.preference

import io.nekohasekai.sagernet.database.PreservingOpenHelper
import io.nekohasekai.sagernet.database.openUserDatabase
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import dev.matrix.roomigrant.GenerateRoomMigrations
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.SagerNet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

@Database(entities = [KeyValuePair::class], version = 1)
@GenerateRoomMigrations
abstract class PublicDatabase : RoomDatabase() {
    companion object {
        val instance by lazy {
            val app = SagerNet.application
            app.getDatabasePath(Key.DB_PUBLIC).parentFile?.mkdirs()
            fun buildDatabase(): PublicDatabase {
                return Room.databaseBuilder(app, PublicDatabase::class.java, Key.DB_PUBLIC)
                    .openHelperFactory(PreservingOpenHelper)
                    .setJournalMode(JournalMode.AUTOMATIC)
                    .allowMainThreadQueries()
                    .enableMultiInstanceInvalidation()
                    .setQueryExecutor(Dispatchers.IO.asExecutor())
                    .build()
            }
            openUserDatabase(app.getDatabasePath(Key.DB_PUBLIC), ::buildDatabase)
        }

        val kvPairDao get() = instance.keyValuePairDao()
    }

    abstract fun keyValuePairDao(): KeyValuePair.Dao

}
