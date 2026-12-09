package ir.idm.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [DownloadEntity::class, ChunkEntity::class],
    version = 3,
    exportSchema = false,
)
abstract class IdmDatabase : RoomDatabase() {
    abstract fun downloads(): DownloadDao

    companion object {
        @Volatile
        private var instance: IdmDatabase? = null

        fun get(context: Context): IdmDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                IdmDatabase::class.java,
                "idm.db",
            )
                // Pre-1.0: schema changes are allowed to drop local state.
                .fallbackToDestructiveMigration()
                .build()
                .also { instance = it }
        }
    }
}
