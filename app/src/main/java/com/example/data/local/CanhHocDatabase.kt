package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        StudySessionEntity::class,
        StudyEventEntity::class,
        ChildProfileEntity::class,
        StudyScheduleEntity::class,
        PermissionRequestEntity::class,
    ],
    version = 3,
    exportSchema = false,
)
abstract class CanhHocDatabase : RoomDatabase() {
    abstract fun studyDao(): StudyDao

    companion object {
        @Volatile
        private var INSTANCE: CanhHocDatabase? = null

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `permission_requests` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `sessionId` INTEGER NOT NULL,
                        `dateKey` TEXT NOT NULL,
                        `reason` TEXT NOT NULL,
                        `startedAtMs` INTEGER NOT NULL,
                        `returnedAtMs` INTEGER,
                        `allowedSec` INTEGER NOT NULL,
                        `actualSec` INTEGER NOT NULL,
                        `overtimeSec` INTEGER NOT NULL,
                        `exceededLimit` INTEGER NOT NULL,
                        FOREIGN KEY(`sessionId`) REFERENCES `study_sessions`(`id`) ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_permission_requests_sessionId` ON `permission_requests` (`sessionId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_permission_requests_dateKey` ON `permission_requests` (`dateKey`)"
                )
            }
        }

        fun getInstance(context: Context): CanhHocDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    CanhHocDatabase::class.java,
                    "canh_hoc.db"
                )
                    .addMigrations(MIGRATION_2_3)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
