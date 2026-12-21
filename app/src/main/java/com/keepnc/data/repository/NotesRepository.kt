package com.keepnc.data.repository

import android.util.Log
import com.keepnc.data.local.MetadataField
import com.keepnc.data.local.NoteDao
import com.keepnc.data.local.NoteEntity
import com.keepnc.data.local.SyncStatus
import com.keepnc.data.remote.NotesApi
import com.keepnc.data.remote.ServerUrlUtils
import com.keepnc.data.remote.dto.NoteCreateRequest
import com.keepnc.data.remote.dto.NoteContentUpdateRequest
import com.keepnc.data.settings.NoteColorMetadata
import com.keepnc.data.settings.NoteMetadataEdits
import com.keepnc.data.settings.MetadataTime
import com.keepnc.data.settings.CardAccent
import com.keepnc.data.settings.BoardOrdering
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import com.keepnc.data.remote.dto.NoteDto
import com.keepnc.data.remote.dto.NoteSummaryDto
import com.keepnc.data.remote.dto.NoteUpdateRequest
import com.keepnc.data.auth.TokenStorage
import com.keepnc.data.settings.SettingsStorage
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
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

    private val _favoriteErrors = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val favoriteErrors = _favoriteErrors.asSharedFlow()
    private val favoriteQueue = FavoriteToggleQueue(
        scope = { backgroundScope ?: defaultBackgroundScope },
        commit = { id, target, begin -> setNoteFavorite(id, target, begin) },
        onSaved = { triggerBackgroundSync() },
        onFailure = { _favoriteErrors.tryEmit(it) }
    )
    val pendingFavorites = favoriteQueue.pending

    fun toggleNoteFavorite(id: Long, actual: Boolean) = favoriteQueue.toggle(id, actual)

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
        favorite: Boolean,
        accent: CardAccent = CardAccent.DEFAULT
    ): Long = withContext(ioDispatcher) {
        val now = System.currentTimeMillis()
        val entity = NoteEntity(
            title = title,
            content = NoteColorMetadata.create(content, now, "android", accent),
            category = category,
            favorite = favorite,
            modified = now / 1000,
            created = now / 1000,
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
        val now = System.currentTimeMillis()
        noteDao.update(
            existing.copy(
                title = title,
                content = NoteColorMetadata.preserveForEdit(existing.content, content, now, MetadataTime.fromSeconds(existing.modified), MetadataTime.fromSeconds(existing.created)),
                category = category,
                favorite = favorite,
                modified = now / 1000,
                syncStatus = SyncStatus.DIRTY
            )
        )
    }

    /** Commit just the fields changed during an editor session, in one local write. */
    suspend fun saveEditorChanges(
        id: Long,
        title: String?,
        content: String?,
        category: String?,
        favorite: Boolean?,
        accent: CardAccent?
    ) = withContext(ioDispatcher) {
        val existing = checkNotNull(noteDao.getNoteById(id)) { "Note no longer exists" }
        check(existing.syncStatus != SyncStatus.PENDING_DELETE) { "Note is being deleted" }
        var updated = existing
        if (title != null || content != null || category != null) {
            val now = System.currentTimeMillis()
            val currentBody = NoteColorMetadata.split(existing.content).body
            val body = content ?: if (title != null && existing.title.isNotBlank() &&
                currentBody.substringBefore('\n').trim() == existing.title.trim()) {
                currentBody.substringAfter('\n', missingDelimiterValue = "").trimStart('\r', '\n')
            } else currentBody
            updated = existing.copy(
                title = title ?: existing.title,
                content = NoteColorMetadata.preserveForEdit(existing.content, body, now,
                    MetadataTime.fromSeconds(existing.modified), MetadataTime.fromSeconds(existing.created)),
                category = category ?: existing.category,
                modified = now / 1000,
                syncStatus = SyncStatus.DIRTY
            )
        }
        if (accent != null) updated = checkNotNull(NoteMetadataEdits.withAccent(updated, accent)) {
            "Cannot safely change the note color"
        }
        if (favorite != null) updated = NoteMetadataEdits.withFavorite(updated, favorite)
        if (updated != existing) noteDao.update(updated)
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
            val updated = NoteMetadataEdits.withAccent(local, accent) ?: return@withLock false
            if (updated != local) noteDao.update(updated)
            true
        }
    }

    /** Change the native Nextcloud favorite field, without editing the text or its timestamp. */
    suspend fun setNoteFavorite(
        id: Long, favorite: Boolean, beginCommit: () -> Boolean = { true }
    ): Boolean = withContext(ioDispatcher) {
        syncMutex.withLock {
            if (!beginCommit()) return@withLock false
            val local = noteDao.getNoteById(id) ?: return@withLock false
            if (local.syncStatus == SyncStatus.PENDING_DELETE) return@withLock false
            val updated = NoteMetadataEdits.withFavorite(local, favorite)
            if (updated != local) noteDao.update(updated)
            true
        }
    }

    /** Moves only the selected card; other reservations are rebased without changing their positions. */
    suspend fun moveBoardNote(from: Long, to: Long, after: Boolean): BoardOrderResult =
        applyBoardPlan { BoardOrdering.planDrop(it, from, to, after) }

    suspend fun setBoardPosition(id: Long, slot: Int): BoardOrderResult =
        applyBoardPlan { BoardOrdering.planPosition(it, id, slot) }

    /** A drag commits the exact snapshot shown by the UI, or does nothing if it changed. */
    suspend fun commitBoardPreview(expectedGroup: List<NoteEntity>, id: Long, slot: Int, now: Long = System.currentTimeMillis()): BoardOrderResult =
        applyBoardPlan { notes ->
            val favorite = expectedGroup.firstOrNull { it.id == id }?.favorite
                ?: return@applyBoardPlan BoardOrdering.MovePlan.Rejected
            val group = BoardOrdering.sort(notes.filter { it.favorite == favorite })
            if (group != expectedGroup) BoardOrdering.MovePlan.Rejected
            else BoardOrdering.planPosition(group, id, slot, now)
        }

    private suspend fun applyBoardPlan(
        createPlan: (List<NoteEntity>) -> BoardOrdering.MovePlan
    ): BoardOrderResult = withContext(ioDispatcher) {
        syncMutex.withLock {
            val notes = noteDao.getAllNotes().first()
            val plan = when (val result = createPlan(notes)) {
                BoardOrdering.MovePlan.NeedsSync -> return@withLock BoardOrderResult.NEEDS_SYNC
                BoardOrdering.MovePlan.Rejected -> return@withLock BoardOrderResult.UNCHANGED
                is BoardOrdering.MovePlan.Changes -> result
            }
            val changed = mutableListOf<NoteEntity>()
            for ((id, placement) in plan.placements) {
                val local = noteDao.getNoteById(id) ?: return@withLock BoardOrderResult.UNCHANGED
                val updated = NoteMetadataEdits.withPlacement(local, placement.favorite, placement, id == plan.movedId)
                    ?: return@withLock BoardOrderResult.INVALID_CONTENT
                if (updated != local) changed.add(updated)
            }
            if (changed.isEmpty()) return@withLock BoardOrderResult.UNCHANGED
            noteDao.updateAll(changed)
            BoardOrderResult.SAVED
        }
    }

    suspend fun resetBoardPosition(id: Long): BoardOrderResult = withContext(ioDispatcher) {
        syncMutex.withLock {
            val local = noteDao.getNoteById(id) ?: return@withLock BoardOrderResult.UNCHANGED
            if (local.syncStatus == SyncStatus.PENDING_DELETE) return@withLock BoardOrderResult.UNCHANGED
            val updated = NoteMetadataEdits.withPlacement(local, local.favorite, null)
                ?: return@withLock BoardOrderResult.INVALID_CONTENT
            if (updated == local) return@withLock BoardOrderResult.UNCHANGED
            noteDao.update(updated)
            BoardOrderResult.SAVED
        }
    }

    /** Merge only locally changed metadata fields into the full latest remote Markdown. */
    private suspend fun pushMetadataChange(local: NoteEntity) {
        val serverId = local.serverId ?: error("Missing server ID for queued metadata change")
        val remote = notesApi.getNote(serverId)
        checkRemoteDocument(remote, serverId)
        val etag = remote.etag?.takeIf { it.isNotBlank() } ?: error("Missing ETag")
        val remoteContent = remote.content ?: error("Server omitted note content")
        check(!remote.readonly) { "Cannot update a read-only note" }
        val fields = local.syncStatus.pendingFields
        val updated = NoteColorMetadata.mergeForSync(
            local.content, remoteContent, MetadataTime.fromSeconds(remote.modified),
            metadataOnly = true, preferLocalColor = MetadataField.COLOR in fields,
            remoteCreated = MetadataTime.fromSeconds(remote.created),
            mergeColor = MetadataField.COLOR in fields, mergeOrder = MetadataField.ORDER in fields
        ) ?: error("Cannot safely merge the Markdown metadata")
        val favorite = local.favorite.takeIf { MetadataField.FAVORITE in local.syncStatus.pendingFields }
        val result = if (updated == remoteContent && (favorite == null || favorite == remote.favorite)) remote else {
            // Always send the full Markdown, including comments. A metadata/favorite change
            // should not turn an otherwise untouched automatic card into a recent note.
            notesApi.updateNoteContent(serverId, httpEtag(etag), NoteContentUpdateRequest(updated, remote.modified, favorite))
        }
        check(favorite == null || result.favorite == favorite) { "Server did not preserve the favorite status" }
        checkRemoteDocument(result, serverId)
        val savedContent = result.content ?: error("Server omitted note content")
        check(NoteColorMetadata.split(savedContent) == NoteColorMetadata.split(updated)) {
            "Server did not preserve the Markdown document"
        }
        val latest = noteDao.getNoteById(local.id) ?: return
        if (latest != local) {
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
        favoriteQueue.cancel(id)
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
     * 3. Fetch the server index and download only new/changed notes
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

                    val metadataSyncFailed = pushDirtyNotes()
                    pushPendingDeletes()
                    refreshLocalNotes()
                    refreshNotesPath()

                    check(!metadataSyncFailed) { "One or more note metadata changes are still queued" }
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

    /** Returns true if any metadata-only push is still queued after an error. */
    private suspend fun pushDirtyNotes(): Boolean {
        val dirtyNotes = noteDao.getDirtyNotes()
        Log.d(tag, "Pushing ${dirtyNotes.size} dirty notes...")
        var metadataSyncFailed = false
        for (note in dirtyNotes) {
            try {
                if (note.syncStatus.metadataDirty) {
                    pushMetadataChange(note)
                    continue
                }
                if (note.serverId == null) {
                    // New note: create on server
                    createOnServer(note)
                } else {
                    updateOnServer(note)
                }
            } catch (e: HttpException) {
                if (note.syncStatus.metadataDirty) {
                    metadataSyncFailed = true
                    Log.w(tag, "Metadata change remains queued for note ${note.id}: ${e.message}")
                } else if (e.code() == 404 && note.serverId != null) {
                    // Note was deleted on server while we had local edits. Re-create on server
                    createOnServer(note)
                } else {
                    Log.e(tag, "Failed to push note ${note.id}: ${e.message}")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (note.syncStatus.metadataDirty) metadataSyncFailed = true
                Log.e(tag, "Failed to push note ${note.id}: ${e.message}")
            }
        }
        return metadataSyncFailed
    }

    private suspend fun createOnServer(note: NoteEntity) {
        val dto = notesApi.createNote(
            NoteCreateRequest(note.title, note.content, note.category, note.favorite, note.modified.takeIf { it > 0 })
        )
        reconcilePushedNote(pushedSnapshot = note, dto = dto, wasCreatedOnServer = true, sentContent = note.content)
    }

    /** Preserve metadata from concurrent clients even when sending a full local text edit. */
    private suspend fun updateOnServer(note: NoteEntity) {
        val serverId = checkNotNull(note.serverId)
        val remote = notesApi.getNote(serverId)
        checkRemoteDocument(remote, serverId)
        check(!remote.readonly) { "Cannot update a read-only note" }
        val etag = remote.etag?.takeIf { it.isNotBlank() } ?: error("Missing ETag")
        val content = NoteColorMetadata.mergeForSync(
            note.content, remote.content ?: error("Server omitted note content"),
            MetadataTime.fromSeconds(remote.modified), metadataOnly = false,
            remoteCreated = MetadataTime.fromSeconds(remote.created)
        ) ?: error("Unsupported Markdown metadata")
        val dto = notesApi.updateNote(serverId,
            NoteUpdateRequest(note.title, content, note.category, note.favorite, note.modified.takeIf { it > 0 }), httpEtag(etag))
        reconcilePushedNote(note, dto, false, sentContent = content)
    }

    private suspend fun pushPendingDeletes() {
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
    }

    /** Normal sync reads only the server inventory. A fresh device fetches all bodies in one call. */
    private suspend fun refreshLocalNotes() {
        val local = noteDao.getSyncSnapshot().groupBy { checkNotNull(it.serverId) }
        if (local.isEmpty()) {
            val documents = notesApi.getNotes()
            validateInventory(documents.map { it.id })
            for (document in documents) applyRemoteDocument(document)
            return
        }

        val index = notesApi.getNoteIndex()
        val serverIds = index.map { it.id }
        validateInventory(serverIds)
        val changed = mutableListOf<NoteSummaryDto>()
        for (summary in index) {
            val candidates = local[summary.id].orEmpty()
            // Deduplicate even when the document itself has not changed. Never delete
            // an unsent local edit solely because another cache entry has the same ID.
            val primary = if (candidates.size > 1) primaryNote(summary.id) else candidates.firstOrNull()
            if (primary == null || (primary.syncStatus == SyncStatus.SYNCED && needsDownload(summary, primary))) {
                changed.add(summary)
            } else if (primary.created == null && summary.created != null) {
                noteDao.rememberCreationDate(primary.id, summary.created)
            }
        }
        Log.d(tag, "Server index: ${index.size} notes, ${changed.size} bodies to download")

        // Bound concurrency for large external changes; do not download unchanged notes.
        for (batch in changed.chunked(6)) {
            val documents = coroutineScope {
                batch.map { summary ->
                    async {
                        val document = notesApi.getNote(summary.id)
                        checkRemoteDocument(document, summary.id)
                        document.copy(created = document.created ?: summary.created)
                    }
                }.awaitAll()
            }
            for (document in documents) applyRemoteDocument(document)
        }
        removeDeletedNotes(serverIds, local.values.flatten())
    }

    private fun validateInventory(ids: List<Long>) {
        check(ids.all { it > 0 } && ids.toSet().size == ids.size) { "Invalid server note inventory" }
    }

    private fun needsDownload(summary: NoteSummaryDto, local: NoteEntity): Boolean {
        // A missing ETag is not a reliable proof of equality: metadata-only edits can
        // change the file without changing its mtime. Fetch that note conservatively.
        if (summary.etag.isNullOrBlank() || local.etag.isNullOrBlank() || summary.etag != local.etag) return true
        if (summary.favorite != null && summary.favorite != local.favorite) return true
        if (summary.modified != null && summary.modified != local.modified) return true
        if (summary.title != null && summary.title != local.title) return true
        if (summary.category != null && summary.category != local.category) return true
        return false
    }

    private suspend fun primaryNote(serverId: Long): NoteEntity? {
        val candidates = noteDao.getNotesByServerId(serverId)
        val primary = candidates.firstOrNull { it.syncStatus != SyncStatus.SYNCED } ?: candidates.firstOrNull()
        for (duplicate in candidates) {
            if (duplicate.id != primary?.id && duplicate.syncStatus == SyncStatus.SYNCED) {
                noteDao.deleteSyncedByIds(listOf(duplicate.id))
            }
        }
        return primary
    }

    private fun checkRemoteDocument(dto: NoteDto, expectedId: Long) {
        check(dto.id == expectedId && !dto.error && dto.content != null) {
            "Server did not return a readable complete note for ID $expectedId"
        }
    }

    private suspend fun applyRemoteDocument(dto: NoteDto) {
        checkRemoteDocument(dto, dto.id)
        // Re-read after the network request: a local edit/delete may have happened in the meantime.
        val primary = primaryNote(dto.id)
        if (primary == null) {
            noteDao.insert(dto.toEntity())
        } else if (primary.syncStatus == SyncStatus.SYNCED) {
            val updated = primary.copy(
                title = dto.title.orEmpty(), content = checkNotNull(dto.content),
                category = dto.category.orEmpty(), favorite = dto.favorite,
                etag = dto.etag, modified = dto.modified, created = primary.created ?: dto.created
            )
            if (updated != primary) noteDao.updateSyncedFromServer(
                primary.id, dto.id, updated.title, updated.content, updated.category,
                updated.favorite, updated.etag, updated.modified, updated.created
            )
        }
    }

    private suspend fun removeDeletedNotes(serverIds: List<Long>, local: List<NoteEntity>) {
        // Compare a complete, validated inventory. Batch local IDs, not the potentially
        // huge remote ID list, and delete only rows still SYNCED at execution time.
        val present = serverIds.toHashSet()
        val removed = local.filter {
            it.syncStatus == SyncStatus.SYNCED && it.serverId !in present
        }.map { it.id }
        for (batch in removed.chunked(500)) noteDao.deleteSyncedByIds(batch)
    }

    // Notes returns a bare ETag in JSON, but HTTP If-Match uses the quoted entity-tag.
    private fun httpEtag(etag: String): String = '"' + etag.trim('"') + '"'

    private suspend fun refreshNotesPath() {
        runCatching {
            val remoteNotesPath = notesApi.getSettings().notesPath
            if (remoteNotesPath != null) {
                settingsStorage.setNotesPath(remoteNotesPath)
            }
        }.onFailure { e ->
            Log.w(tag, "Failed to refresh Nextcloud Notes settings: ${e.message}")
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
        favoriteQueue.cancelAll()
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
        wasCreatedOnServer: Boolean,
        sentContent: String = pushedSnapshot.content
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
            dto.error || dto.content == null || metadataDiffers(sentContent, dto.content) || pushedSnapshot.favorite != dto.favorite -> {
                // Keep the full local document queued if the server fails to preserve its markers.
                noteDao.update(latest.copy(serverId = dto.id, etag = dto.etag, syncStatus = SyncStatus.DIRTY))
                Log.w(tag, "Markdown metadata or favorite was not preserved by the server")
            }
            else -> {
                noteDao.update(
                    latest.copy(
                        serverId = dto.id,
                        etag = dto.etag,
                        modified = dto.modified,
                        created = latest.created ?: dto.created,
                        content = dto.content ?: latest.content,
                        syncStatus = SyncStatus.SYNCED
                    )
                )
            }
        }
    }

    private fun metadataDiffers(a: String, b: String): Boolean {
        val x = NoteColorMetadata.split(a)
        val y = NoteColorMetadata.split(b)
        return x.metadata != y.metadata || x.unsupported != y.unsupported
    }

    private fun hasLocalEditsSince(latest: NoteEntity, snapshot: NoteEntity): Boolean =
        latest.title != snapshot.title ||
            latest.content != snapshot.content ||
            latest.category != snapshot.category ||
            latest.favorite != snapshot.favorite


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
    created = created,
    etag = etag,
    syncStatus = SyncStatus.SYNCED
)

/** Outcome of a local board reorder. Successful changes are queued for synchronization. */
enum class BoardOrderResult { SAVED, UNCHANGED, NEEDS_SYNC, INVALID_CONTENT }
