package com.keepnc.data.local

import android.content.ContentValues
import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppDatabaseMigrationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun migrateFromOriginalVersion() = verifyMigration(1)

    @Test
    fun migrateFromDesignPreviewVersion() = verifyMigration(2)

    /**
     * Open the exact old table schema with pending offline edits and deletes, then let
     * Room run and validate the real migration chain. No destructive fallback.
     */
    private fun verifyMigration(oldVersion: Int): Unit = runBlocking {
        val name = "migration-test-$oldVersion.db"
        context.deleteDatabase(name)
        val markdown = "<!-- ncnotes:metadata v1\ncolor=sky\n-->\n\nOffline text"
        val sqlite = context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null)
        sqlite.use { db ->
            val createdColumn = if (oldVersion == 2) ", created INTEGER" else ""
            db.execSQL("""
                CREATE TABLE notes (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, serverId INTEGER,
                    title TEXT NOT NULL, content TEXT NOT NULL, category TEXT NOT NULL,
                    favorite INTEGER NOT NULL, modified INTEGER NOT NULL, etag TEXT,
                    syncStatus TEXT NOT NULL$createdColumn
                )
            """.trimIndent())
            listOf("DIRTY", "PENDING_DELETE", "SYNCED").forEachIndexed { index, status ->
                db.insertOrThrow("notes", null, ContentValues().apply {
                    put("id", (index + 1).toLong())
                    put("serverId", (100 + index).toLong())
                    put("title", "Test $index")
                    put("content", markdown)
                    put("category", "Test")
                    put("favorite", 1)
                    put("modified", 42L)
                    put("etag", "old-etag")
                    put("syncStatus", status)
                    if (oldVersion == 2) put("created", 12L)
                })
            }
            db.version = oldVersion
        }
        try {
            val database: AppDatabase = Room.databaseBuilder(context, AppDatabase::class.java, name)
                .addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3)
                .build()
            try {
                val notes = database.noteDao().getSyncSnapshot()
                assertEquals(3, notes.size)
                assertEquals(listOf(SyncStatus.DIRTY, SyncStatus.PENDING_DELETE, SyncStatus.SYNCED),
                    notes.map { it.syncStatus })
                for (note in notes) {
                    assertEquals(markdown, note.content)
                    assertEquals("old-etag", note.etag)
                    assertEquals(42L, note.modified)
                    assertEquals(if (oldVersion == 2) 12L else null, note.created)
                    assertNull(note.editBaseRevision)
                    assertNull(note.editBaseFavorite)
                }
            } finally {
                database.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
