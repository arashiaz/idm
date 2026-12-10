package ir.idm.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [DownloadEntity::class, ChunkEntity::class],
    version = 4,
    exportSchema = false,
)
abstract class IdmDatabase : RoomDatabase() {
    abstract fun downloads(): DownloadDao

    companion object {
        @Volatile
        private var instance: IdmDatabase? = null

        /** v3 -> v4: the stopwatch and the live speed readout. */
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE downloads ADD COLUMN startedAt INTEGER")
                db.execSQL("ALTER TABLE downloads ADD COLUMN runningSince INTEGER")
                db.execSQL("ALTER TABLE downloads ADD COLUMN elapsedMillis INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE downloads ADD COLUMN liveBps REAL NOT NULL DEFAULT 0")
            }
        }

        fun get(context: Context): IdmDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                IdmDatabase::class.java,
                "idm.db",
            )
                // Additive columns keep the user's history; only an unknown jump is destructive.
                .addMigrations(MIGRATION_3_4)
                .fallbackToDestructiveMigration()
                .build()
                .also { instance = it }
        }
    }
}
