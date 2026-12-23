package com.keepnc.data.local

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * Data Access Object for notes.
 *
 * Functions returning [Flow] are observed by the UI via ViewModel —
 * Room automatically re-emits whenever the underlying data changes.
 *
 * Functions marked `suspend` are called from coroutines on Dispatchers.IO.
 */
@Dao
interface NoteDao {

    /** All non-deleted notes. BoardOrdering computes the display order. */
    @Query("SELECT * FROM notes WHERE syncStatus != 'PENDING_DELETE' ORDER BY favorite DESC, id DESC")
    fun getAllNotes(): Flow<List<NoteEntity>>

    /** Notes filtered by category. */
    @Query("SELECT * FROM notes WHERE syncStatus != 'PENDING_DELETE' AND category = :category ORDER BY favorite DESC, id DESC")
    fun getNotesByCategory(category: String): Flow<List<NoteEntity>>

    /** Only pinned (favorite) notes. */
    @Query("SELECT * FROM notes WHERE syncStatus != 'PENDING_DELETE' AND favorite = 1 ORDER BY id DESC")
    fun getFavorites(): Flow<List<NoteEntity>>

    /** Full-text search across title and content. */
    @Query("SELECT * FROM notes WHERE syncStatus != 'PENDING_DELETE' AND (title LIKE '%' || :query || '%' OR content LIKE '%' || :query || '%') ORDER BY id DESC")
    fun searchNotes(query: String): Flow<List<NoteEntity>>

    /** Distinct non-empty categories, sorted alphabetically — used to populate the drawer. */
    @Query("SELECT DISTINCT category FROM notes WHERE syncStatus != 'PENDING_DELETE' AND category != '' ORDER BY category")
    fun getCategories(): Flow<List<String>>

    /** One local inventory for sync, including pending deletes and unsent edits. */
    @Query("SELECT * FROM notes WHERE serverId IS NOT NULL ORDER BY id ASC")
    suspend fun getSyncSnapshot(): List<NoteEntity>

    /** Look up all local notes with a given server-side ID (used for deduplication during sync). */
    @Query("SELECT * FROM notes WHERE serverId = :serverId ORDER BY id ASC")
    suspend fun getNotesByServerId(serverId: Long): List<NoteEntity>

    /** Look up a note by its server-side ID (used during sync). */
    @Query("SELECT * FROM notes WHERE serverId = :serverId LIMIT 1")
    suspend fun getNoteByServerId(serverId: Long): NoteEntity?

    /** Look up a note by its local Room ID. */
    @Query("SELECT * FROM notes WHERE id = :id")
    suspend fun getNoteById(id: Long): NoteEntity?

    /** Notes that were edited locally and haven't been pushed yet. */
    @Query("SELECT * FROM notes WHERE syncStatus NOT IN ('SYNCED', 'PENDING_DELETE')")
    suspend fun getDirtyNotes(): List<NoteEntity>

    /** Notes marked for deletion that exist on the server. */
    @Query("SELECT * FROM notes WHERE syncStatus = 'PENDING_DELETE' AND serverId IS NOT NULL")
    suspend fun getPendingDeleteNotes(): List<NoteEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(note: NoteEntity): Long

    @Update
    suspend fun update(note: NoteEntity)

    /** Atomically apply a remote document only if no local edit/delete has been queued. */
    @Query("""
        UPDATE notes SET title = :title, content = :content, category = :category,
            favorite = :favorite, etag = :etag, modified = :modified, created = :created
        WHERE id = :id AND serverId = :serverId AND syncStatus = 'SYNCED'
    """)
    suspend fun updateSyncedFromServer(
        id: Long, serverId: Long, title: String, content: String, category: String,
        favorite: Boolean, etag: String?, modified: Long, created: Long?
    )

    /** Refresh a known file creation time independently of Markdown and sync status. */
    @Query("""
        UPDATE notes SET created = :created
        WHERE id = :id AND serverId IS NOT NULL AND (created IS NULL OR created != :created)
    """)
    suspend fun rememberCreationDate(id: Long, created: Long)

    /** Only delete synced cache rows; pending changes must survive a remote refresh. */
    @Query("DELETE FROM notes WHERE id IN (:ids) AND syncStatus = 'SYNCED'")
    suspend fun deleteSyncedByIds(ids: List<Long>)

    /** Apply a complete local reorder atomically. */
    @Update
    suspend fun updateAll(notes: List<NoteEntity>)

    @Delete
    suspend fun delete(note: NoteEntity)

    @Query("DELETE FROM notes WHERE id = :id")
    suspend fun deleteById(id: Long)

    /** Clean up notes that were created locally, never pushed, and are now marked for deletion. */
    @Query("DELETE FROM notes WHERE serverId IS NULL AND syncStatus = 'PENDING_DELETE'")
    suspend fun deletePureLocalPendingDeletes()

    /**
     * Deletes ALL notes from the database. Used when logging out or switching accounts.
     */
    @Query("DELETE FROM notes")
    suspend fun clearAll()
}
