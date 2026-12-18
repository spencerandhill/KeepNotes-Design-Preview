package com.keepnc.data.repository

import android.util.Log
import com.keepnc.data.local.NoteDao
import com.keepnc.data.local.NoteEntity
import com.keepnc.data.local.SyncStatus
import com.keepnc.data.remote.NotesApi
import com.keepnc.data.remote.ServerUrlUtils
import com.keepnc.data.remote.dto.NoteCreateRequest
import com.keepnc.data.remote.dto.NoteContentUpdateRequest
import com.keepnc.data.settings.NoteColorMetadata
import com.keepnc.data.settings.CardAccent
import kotlinx.coroutines.CancellationException
import com.keepnc.data.remote.dto.NoteDto
import com.keepnc.data.remote.dto.NoteUpdateRequest
import com.keepnc.data.auth.TokenStorage
import com.keepnc.data.settings.SettingsStorage
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import retrofit2.HttpException
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The single source of truth for note data.
 *
 * ARCHITECTURE RULE: The UI layer NEVER calls Retrofit directly.
 * It always goes through this repository, which:
 * 1. Returns local (Room) data immediately as a [Flow] — UI is always responsive
 * 2. Syncs with the Nextcloud server in the background via [syncWithServer]
 * 3. Writes to Room immediately on local edits (optimistic updates)
 *
 * This is the "offline-first" pattern: the app works without internet;
 * changes queue up and sync when the network is available.
 */
@Singleton
class NotesRepository @Inject constructor(
    private val noteDao: NoteDao,
    private val notesApi: NotesApi,
    private val tokenStorage: TokenStorage,
    private val settingsStorage: SettingsStorage
) {
    constructor(
        noteDao: NoteDao,
        notesApi: NotesApi,
        tokenStorage: TokenStorage
    ) : this(noteDao, notesApi, tokenStorage, SettingsStorage())
    var ioDispatcher: CoroutineDispatcher = Dispatchers.IO

    private val syncMutex = Mutex()
    private val tag = "NotesRepository"

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    private val defaultBackgroundScope by lazy {
        CoroutineScope(SupervisorJob() + ioDispatcher)
    }
    var backgroundScope: CoroutineScope? = null

    private val backgroundSyncActive = AtomicBoolean(false)
    private val resyncRequested = AtomicBoolean(false)

    // -----------------------------------------------------------------------
    // Read operations — return Flows that Room updates automatically
    // -----------------------------------------------------------------------

    fun getAllNotes(): Flow<List<NoteEntity>> = noteDao.getAllNotes()

    fun getNotesByCategory(category: String): Flow<List<NoteEntity>> =
        noteDao.getNotesByCategory(category)

    fun getFavorites(): Flow<List<NoteEntity>> = noteDao.getFavorites()

    fun searchNotes(query: String): Flow<List<NoteEntity>> = noteDao.searchNotes(query)

    fun getCategories(): Flow<List<String>> = noteDao.getCategories()

    suspend fun getNoteById(id: Long): NoteEntity? = withContext(ioDispatcher) {
        noteDao.getNoteById(id)
    }

    // -----------------------------------------------------------------------
    // Write operations — write to Room first (optimistic), sync later
    // -----------------------------------------------------------------------

    /**
     * Creates a note locally. The note is saved immediately with [SyncStatus.DIRTY]
     * so [SyncWorker] will push it to the server in the background.
     * Returns the new local database ID.
     */
    suspend fun createNote(
        title: String,
        content: String,
        category: String,
        favorite: Boolean
    ): Long = withContext(ioDispatcher) {
        val entity = NoteEntity(
            title = title,
            content = content,
            category = category,
            favorite = favorite,
            modified = System.currentTimeMillis() / 1000,
            syncStatus = SyncStatus.DIRTY
        )
        noteDao.insert(entity)
    }

    /**
     * Updates a note locally and marks it as [SyncStatus.DIRTY].
     */
    suspend fun updateNote(
        id: Long,
        title: String,
        content: String,
        category: String,
        favorite: Boolean
    ) = withContext(ioDispatcher) {
        val existing = noteDao.getNoteById(id) ?: return@withContext
        noteDao.update(
            existing.copy(
                title = title,
                content = NoteColorMetadata.preserveForEdit(existing.content, content),
                category = category,
                favorite = favorite,
                modified = System.currentTimeMillis() / 1000,
                syncStatus = SyncStatus.DIRTY
            )
        )
    }

    /**
     * Store the entire Markdown document in Room immediately, including its color marker.
     * A color-only change has its own persistent queue state so a later server sync merges
     * the marker with the latest remote body rather than overwriting text changed elsewhere.
     * Existing unsynced text edits remain DIRTY and are uploaded in their entirety.
     */
    suspend fun setCardAccent(id: Long, accent: CardAccent): Boolean = withContext(ioDispatcher) {
        syncMutex.withLock {
            val local = noteDao.getNoteById(id) ?: return@withLock false
            if (local.syncStatus == SyncStatus.PENDING_DELETE) return@withLock false
            val updated = NoteColorMetadata.withAccent(local.content, accent) ?: return@withLock false
            if (updated == local.content) return@withLock true
            val status = if (local.serverId == null || local.syncStatus == SyncStatus.DIRTY)
                SyncStatus.DIRTY else SyncStatus.COLOR_DIRTY
            noteDao.update(local.copy(content = updated, syncStatus = status))
            true
        }
    }

    /** Push the entire latest Markdown content with only the color marker changed. */
    private suspend fun pushColorChange(local: NoteEntity) {
        val serverId = local.serverId ?: error("Missing server ID for queued color change")
        val accent = NoteColorMetadata.accent(local.content)
        // /settings was introduced in Notes API 1.2, as was If-Match.
        notesApi.getSettings()
        val remote = notesApi.getNote(serverId)
        val etag = remote.etag?.takeIf { it.isNotBlank() } ?: error("Missing ETag")
        val remoteContent = remote.content ?: error("Server omitted note content")
        check(!remote.readonly) { "Cannot update a read-only note" }
        val updated = NoteColorMetadata.withAccent(remoteContent, accent)
            ?: error("Cannot safely append the color marker")
        val result = if (updated == remoteContent) remote else {
            notesApi.updateNoteContent(serverId, etag, NoteContentUpdateRequest(updated))
        }
        val savedContent = result.content ?: error("Server omitted note content")
        val savedParts = NoteColorMetadata.split(savedContent)
        val expectedKey = if (accent == CardAccent.DEFAULT) null else accent.key
        check(savedParts.key == expectedKey && savedParts.body == NoteColorMetadata.split(updated).body) {
            "Server did not preserve the Markdown document"
        }
        val latest = noteDao.getNoteById(local.id) ?: return
        if (latest != local) {
            // An ordinary editor save or deletion happened while the request was in flight.
            resyncRequested.set(true)
            return
        }
        noteDao.update(local.copy(
            title = result.title ?: local.title,
            content = savedContent,
            category = result.category ?: local.category,
            favorite = result.favorite,
            etag = result.etag ?: local.etag,
            modified = result.modified,
            syncStatus = SyncStatus.SYNCED
        ))
    }

    /**
     * Marks a note for deletion.
     * - If the note was never synced (no serverId), delete it immediately.
     * - Otherwise, mark as [SyncStatus.PENDING_DELETE] so the worker can call DELETE on the API.
     */
    suspend fun deleteNote(id: Long) = withContext(ioDispatcher) {
        val existing = noteDao.getNoteById(id) ?: return@withContext
        if (existing.serverId == null) {
            noteDao.deleteById(id)
        } else {
            noteDao.update(existing.copy(syncStatus = SyncStatus.PENDING_DELETE))
        }
    }

    // -----------------------------------------------------------------------
    // Sync — called by ViewModel and SyncWorker
    // -----------------------------------------------------------------------

    /**
     * Full sync cycle:
     * 1. Push dirty (locally edited) notes to the server
     * 2. Push pending deletes
     * 3. Fetch all notes from the server and update local cache
     * 4. Delete local notes that were removed on the server
     *
     * Returns [Result.success] on completion, [Result.failure] on any error.
     */
    suspend fun syncWithServer(): Result<Unit> = withContext(ioDispatcher) {
        syncMutex.withLock {
            _isSyncing.value = true
            try {
                runCatching {
                    Log.d(tag, "Starting syncWithServer...")

                    // Step 1: Push dirty notes
                    val dirtyNotes = noteDao.getDirtyNotes()
                    Log.d(tag, "Pushing ${dirtyNotes.size} dirty notes...")
                    var colorSyncFailed = false
                    for (note in dirtyNotes) {
                        try {
                            if (note.syncStatus == SyncStatus.COLOR_DIRTY) {
                                pushColorChange(note)
                                continue
                            }
                            if (note.serverId == null) {
                                // New note: create on server
                                val dto = notesApi.createNote(
                                    NoteCreateRequest(note.title, note.content, note.category, note.favorite)
                                )
                                reconcilePushedNote(pushedSnapshot = note, dto = dto, wasCreatedOnServer = true)
                            } else {
                                // Existing note: update on server
                                val dto = notesApi.updateNote(
                                    note.serverId,
                                    NoteUpdateRequest(note.title, note.content, note.category, note.favorite)
                                )
                                reconcilePushedNote(pushedSnapshot = note, dto = dto, wasCreatedOnServer = false)
                            }
                        } catch (e: HttpException) {
                            if (note.syncStatus == SyncStatus.COLOR_DIRTY) {
                                colorSyncFailed = true
                                Log.w(tag, "Color change remains queued for note ${note.id}: ${e.message}")
                            } else if (e.code() == 404 && note.serverId != null) {
                                // Note was deleted on server while we had local edits. Re-create on server
                                val dto = notesApi.createNote(
                                    NoteCreateRequest(note.title, note.content, note.category, note.favorite)
                                )
                                reconcilePushedNote(pushedSnapshot = note, dto = dto, wasCreatedOnServer = true)
                            } else {
                                Log.e(tag, "Failed to push note ${note.id}: ${e.message}")
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (note.syncStatus == SyncStatus.COLOR_DIRTY) colorSyncFailed = true
                            Log.e(tag, "Failed to push note ${note.id}: ${e.message}")
                        }
                    }

                    // Step 2: Push pending deletes
                    val pendingDeletes = noteDao.getPendingDeleteNotes()
                    Log.d(tag, "Pushing ${pendingDeletes.size} pending deletes...")
                    for (note in pendingDeletes) {
                        try {
                            if (note.serverId != null) {
                                notesApi.deleteNote(note.serverId)
                            }
                            noteDao.delete(note)
                        } catch (e: HttpException) {
                            if (e.code() == 404) {
                                // Already gone from server; remove local row
                                noteDao.delete(note)
                            } else {
                                Log.e(tag, "Failed to delete note ${note.id} on server: ${e.message}")
                            }
                        } catch (e: Exception) {
                            Log.e(tag, "Failed to delete note ${note.id} on server: ${e.message}")
                        }
                    }
                    // Clean up purely local notes marked for deletion that were never pushed to server
                    noteDao.deletePureLocalPendingDeletes()

                    // Step 3: Fetch all notes from server
                    Log.d(tag, "Fetching all notes from server...")
                    val serverNotes = notesApi.getNotes()
                    Log.d(tag, "Received ${serverNotes.size} notes from server.")

                    for (dto in serverNotes) {
                        val matchingNotes = noteDao.getNotesByServerId(dto.id)
                        if (matchingNotes.isNotEmpty()) {
                            // Local deduplication: keep the first note as primary, delete any duplicates
                            val primary = matchingNotes.first()
                            for (duplicate in matchingNotes.drop(1)) {
                                Log.w(tag, "Removing duplicate local note id=${duplicate.id} for serverId=${dto.id}")
                                noteDao.deleteById(duplicate.id)
                            }

                            if (primary.syncStatus == SyncStatus.SYNCED) {
                                // Server wins if newer
                                if (serverIsNewer(dto, primary)) {
                                    noteDao.update(
                                        primary.copy(
                                            title = dto.title ?: "",
                                            content = dto.content ?: "",
                                            category = dto.category ?: "",
                                            favorite = dto.favorite,
                                            etag = dto.etag,
                                            modified = dto.modified
                                        )
                                    )
                                }
                            }
                            // If local is DIRTY, we already pushed it in Step 1 or will push next time
                        } else {
                            // Note doesn't exist locally: insert it
                            noteDao.insert(
                                NoteEntity(
                                    serverId = dto.id,
                                    title = dto.title ?: "",
                                    content = dto.content ?: "",
                                    category = dto.category ?: "",
                                    favorite = dto.favorite,
                                    etag = dto.etag,
                                    modified = dto.modified,
                                    syncStatus = SyncStatus.SYNCED
                                )
                            )
                        }
                    }

                    // Step 4: Server-side deletions
                    // Delete local SYNCED notes that no longer exist on the server
                    val serverIds = serverNotes.map { it.id }
                    if (serverIds.isEmpty()) {
                        // Server is completely empty — remove all synced notes
                        noteDao.deleteAllSynced()
                    } else {
                        noteDao.deleteSyncedNotesNotIn(serverIds)
                    }

                    // Step 5: Best-effort refresh of Nextcloud Notes settings (notesPath)
                    runCatching {
                        val remoteNotesPath = notesApi.getSettings().notesPath
                        if (remoteNotesPath != null) {
                            settingsStorage.setNotesPath(remoteNotesPath)
                        }
                    }.onFailure { e ->
                        Log.w(tag, "Failed to refresh Nextcloud Notes settings: ${e.message}")
                    }

                    check(!colorSyncFailed) { "One or more note color changes are still queued" }
                    Log.d(tag, "Sync completed successfully.")
                    Unit
                }.onFailure { e ->
                    Log.e(tag, "Sync failed: ${e.message}", e)
                }
            } finally {
                _isSyncing.value = false
            }
        }
    }

    /**
     * Triggers [syncWithServer] asynchronously in a repository-owned background scope
     * so the sync survives UI navigation (e.g. closing the editor immediately after saving).
     *
     * Multiple calls while a sync is already in progress are coalesced into a single
     * follow-up sync once the current cycle finishes.
     */
    fun triggerBackgroundSync(): Job? {
        if (!backgroundSyncActive.compareAndSet(false, true)) {
            resyncRequested.set(true)
            return null
        }
        val scope = backgroundScope ?: defaultBackgroundScope
        return scope.launch(ioDispatcher) {
            try {
                do {
                    resyncRequested.set(false)
                    syncWithServer()
                } while (resyncRequested.get())
            } finally {
                backgroundSyncActive.set(false)
                if (resyncRequested.compareAndSet(true, false)) {
                    triggerBackgroundSync()
                }
            }
        }
    }

    /**
     * Clears all local notes from the Room database.
     * Used on logout or account switch.
     */
    suspend fun clearAllLocalNotes() = withContext(ioDispatcher) {
        syncMutex.withLock {
            noteDao.clearAll()
            settingsStorage.setNotesPath(null)
        }
    }

    /**
     * Resolves the Nextcloud Files sharing/details browser URL for a synced note,
     * or returns `null` if the note is not synced yet or server URL is unavailable.
     */
    suspend fun getNoteShareUrl(localNoteId: Long): String? = withContext(ioDispatcher) {
        val note = noteDao.getNoteById(localNoteId) ?: return@withContext null
        val serverId = note.serverId ?: return@withContext null
        val serverUrl = tokenStorage.getServerUrl()?.takeIf { it.isNotBlank() } ?: return@withContext null

        var notesPath = settingsStorage.getNotesPath()
        if (notesPath == null) {
            val fetchedPath = withTimeoutOrNull(3_000L) {
                runCatching { notesApi.getSettings().notesPath }.getOrNull()
            }
            if (fetchedPath != null) {
                settingsStorage.setNotesPath(fetchedPath)
                notesPath = fetchedPath
            } else {
                notesPath = ServerUrlUtils.DEFAULT_NOTES_PATH
            }
        }

        ServerUrlUtils.buildNoteShareUrl(
            serverUrl = serverUrl,
            serverId = serverId,
            notesPath = notesPath,
            category = note.category
        )
    }

    /**
     * Reconciles a pushed note with the latest Room row in case the user edited or deleted
     * it locally while the network request was in flight.
     */
    private suspend fun reconcilePushedNote(
        pushedSnapshot: NoteEntity,
        dto: NoteDto,
        wasCreatedOnServer: Boolean
    ) {
        val latest = noteDao.getNoteById(pushedSnapshot.id)
        if (latest == null) {
            if (wasCreatedOnServer) {
                runCatching { notesApi.deleteNote(dto.id) }
            }
            return
        }

        when {
            latest.syncStatus == SyncStatus.PENDING_DELETE -> {
                noteDao.update(
                    latest.copy(
                        serverId = dto.id,
                        etag = dto.etag,
                        modified = dto.modified
                    )
                )
            }
            hasLocalEditsSince(latest, pushedSnapshot) -> {
                noteDao.update(
                    latest.copy(
                        serverId = dto.id,
                        etag = dto.etag,
                        syncStatus = SyncStatus.DIRTY
                    )
                )
                resyncRequested.set(true)
            }
            NoteColorMetadata.split(pushedSnapshot.content).key != null &&
                NoteColorMetadata.split(pushedSnapshot.content).key != NoteColorMetadata.split(dto.content.orEmpty()).key -> {
                // Keep the full local document queued if the server fails to preserve its marker.
                noteDao.update(latest.copy(serverId = dto.id, etag = dto.etag, syncStatus = SyncStatus.DIRTY))
                Log.w(tag, "Markdown color metadata was not preserved by the server")
            }
            else -> {
                noteDao.update(
                    latest.copy(
                        serverId = dto.id,
                        etag = dto.etag,
                        modified = dto.modified,
                        syncStatus = SyncStatus.SYNCED
                    )
                )
            }
        }
    }

    private fun hasLocalEditsSince(latest: NoteEntity, snapshot: NoteEntity): Boolean =
        latest.title != snapshot.title ||
            latest.content != snapshot.content ||
            latest.category != snapshot.category ||
            latest.favorite != snapshot.favorite

    /**
     * Returns `true` when the server version of a note differs from the local copy.
     *
     * Priority:
     * 1. Both sides have an etag → compare etags (changes for any field edit)
     * 2. Otherwise → fall back to `modified` timestamp
     */
    private fun serverIsNewer(dto: NoteDto, local: NoteEntity): Boolean =
        if (dto.etag != null && local.etag != null) {
            dto.etag != local.etag
        } else {
            dto.modified > local.modified
        }
}

// ---------------------------------------------------------------------------
// Extension function (defined at file level for clarity)
// ---------------------------------------------------------------------------

/** Converts a server [NoteDto] to a local [NoteEntity] with SYNCED status. */
fun NoteDto.toEntity() = NoteEntity(
    serverId = id,
    title = title ?: "",
    content = content ?: "",
    category = category ?: "",
    favorite = favorite,
    modified = modified,
    etag = etag,
    syncStatus = SyncStatus.SYNCED
)
