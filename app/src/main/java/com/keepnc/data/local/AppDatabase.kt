package com.keepnc.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

/**
 * The single Room database for the app.
 *
 * exportSchema = false is fine for a learning project; set to true in production
 * and commit the schema JSON to version control so you can track migrations.
 *
 * BEGINNER NOTE: Every time you change the database schema (add/remove columns,
 * rename tables) you MUST increment `version` and provide a Migration or use
 * fallbackToDestructiveMigration() (destroys all data — OK only in development).
 */
@Database(
    entities = [NoteEntity::class],
    version = 2,
    exportSchema = false
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun noteDao(): NoteDao

    companion object {
        const val DATABASE_NAME = "keepnc_db"

        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE notes ADD COLUMN created INTEGER")
                // Preserve pending color/favorite edits while dropping obsolete local order-only work.
                db.execSQL("""
                    UPDATE notes SET syncStatus = CASE syncStatus
                        WHEN 'ORDER_DIRTY' THEN 'SYNCED'
                        WHEN 'COLOR_ORDER_DIRTY' THEN 'COLOR_DIRTY'
                        WHEN 'ORDER_FAVORITE_DIRTY' THEN 'FAVORITE_DIRTY'
                        WHEN 'COLOR_ORDER_FAVORITE_DIRTY' THEN 'COLOR_FAVORITE_DIRTY'
                        ELSE syncStatus END
                """.trimIndent())
            }
        }
    }
}
