package com.keepnc.data.repository

import com.keepnc.data.auth.TokenStorage
import com.keepnc.data.local.NoteDao
import com.keepnc.data.local.NoteEntity
import com.keepnc.data.local.SyncStatus
import com.keepnc.data.remote.NotesApi
import com.keepnc.data.remote.dto.NoteCreateRequest
import com.keepnc.data.remote.dto.NoteDto
import com.keepnc.data.remote.dto.NoteSummaryDto
import com.keepnc.data.remote.dto.NotesSettingsDto
import com.keepnc.data.remote.dto.NoteUpdateRequest
import com.keepnc.data.settings.SettingsStorage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NotesRepositoryTest {

    private lateinit var repository: NotesRepository
    private lateinit var fakeDao: FakeNoteDao
    private lateinit var fakeApi: FakeNotesApi
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setup() {
        fakeDao = FakeNoteDao()
        fakeApi = FakeNotesApi()

        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafeField = unsafeClass.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafe = unsafeField.get(null)
        val allocateMethod = unsafeClass.getMethod("allocateInstance", Class::class.java)
        val dummyTokenStorage = allocateMethod.invoke(unsafe, TokenStorage::class.java) as TokenStorage

        repository = NotesRepository(
            noteDao = fakeDao,
            notesApi = fakeApi,
            tokenStorage = dummyTokenStorage
        ).apply {
            ioDispatcher = testDispatcher
        }
    }

    @Test
    fun `syncWithServer pulls new notes from server into empty database`() = runTest(testDispatcher) {
        fakeApi.remoteNotes.add(NoteDto(id = 101L, title = "Server Note 1", content = "Content 1"))
        fakeApi.remoteNotes.add(NoteDto(id = 102L, title = "Server Note 2", content = "Content 2"))

        val result = repository.syncWithServer()

        assertTrue(result.isSuccess)
        assertEquals(2, fakeDao.notes.size)
        val note1 = fakeDao.notes.values.find { it.serverId == 101L }
        val note2 = fakeDao.notes.values.find { it.serverId == 102L }
        assertEquals("Server Note 1", note1?.title)
        assertEquals("Server Note 2", note2?.title)
    }

    @Test
    fun `syncWithServer cleans up local duplicate notes for same serverId`() = runTest(testDispatcher) {
        // Prepare database with 2 duplicate entries having the same serverId
        fakeDao.notes[1L] = NoteEntity(id = 1L, serverId = 100L, title = "Duplicate 1", content = "Body", syncStatus = SyncStatus.SYNCED)
        fakeDao.notes[2L] = NoteEntity(id = 2L, serverId = 100L, title = "Duplicate 2", content = "Body", syncStatus = SyncStatus.SYNCED)
        fakeDao.notes[3L] = NoteEntity(id = 3L, serverId = 200L, title = "Other Note", content = "Body", syncStatus = SyncStatus.SYNCED)

        // Server returns the note with serverId 100 and serverId 200
        fakeApi.remoteNotes.add(NoteDto(id = 100L, title = "Updated Server Title", content = "Body", modified = 100L))
        fakeApi.remoteNotes.add(NoteDto(id = 200L, title = "Other Note", content = "Body"))

        val result = repository.syncWithServer()

        assertTrue(result.isSuccess)
        // Check that only 1 note exists for serverId 100
        val notes100 = fakeDao.notes.values.filter { it.serverId == 100L }
        assertEquals(1, notes100.size)
        assertEquals("Updated Server Title", notes100.first().title)
        assertEquals(2, fakeDao.notes.size)
    }

    @Test
    fun `clearAllLocalNotes wipes all notes from local database`() = runTest(testDispatcher) {
        fakeDao.notes[1L] = NoteEntity(id = 1L, serverId = 100L, title = "Note 1", content = "Body")
        fakeDao.notes[2L] = NoteEntity(id = 2L, serverId = 101L, title = "Note 2", content = "Body")

        repository.clearAllLocalNotes()

        assertEquals(0, fakeDao.notes.size)
    }

    @Test
    fun `triggerBackgroundSync coalesces concurrent sync triggers`() = runTest(testDispatcher) {
        val firstSyncGate = CompletableDeferred<Unit>()
        fakeApi.firstGetNotesGate = firstSyncGate

        repository.triggerBackgroundSync()
        runCurrent()

        // Multiple triggers while first sync is still in progress should coalesce into one follow-up sync
        repository.triggerBackgroundSync()
        repository.triggerBackgroundSync()
        repository.triggerBackgroundSync()

        assertEquals(1, fakeApi.getNotesCalls)

        firstSyncGate.complete(Unit)
        advanceUntilIdle()

        assertEquals(2, fakeApi.getNotesCalls)
    }

    @Test
    fun `local edit while PUT is in flight preserves newer content and keeps DIRTY status`() = runTest(testDispatcher) {
        fakeDao.notes[1L] = NoteEntity(
            id = 1L,
            serverId = 100L,
            title = "Shopping",
            content = "- [ ] Milk",
            etag = "etag-1",
            modified = 10L,
            syncStatus = SyncStatus.DIRTY
        )
        val updateGate = CompletableDeferred<Unit>()
        fakeApi.updateNoteGate = updateGate

        val syncJob = launch { repository.syncWithServer() }
        runCurrent()

        // User checks another item while PUT /notes/100 is still in flight
        repository.updateNote(1L, "Shopping", "- [x] Milk\n- [ ] Bread", "", false)
        fakeApi.remoteNotes.add(
            NoteDto(id = 100L, title = "Shopping", content = "- [ ] Milk", etag = "etag-2", modified = 20L)
        )
        updateGate.complete(Unit)
        syncJob.join()

        val local = fakeDao.notes[1L]!!
        assertEquals("- [x] Milk\n- [ ] Bread", local.content)
        assertEquals(SyncStatus.DIRTY, local.syncStatus)
        assertEquals("etag-2", local.etag)
    }

    @Test
    fun `deleting unsynced note while POST is in flight deletes remote note and does not resurrect locally`() = runTest(testDispatcher) {
        fakeDao.notes[1L] = NoteEntity(
            id = 1L,
            serverId = null,
            title = "Temp",
            content = "- [ ] A",
            syncStatus = SyncStatus.DIRTY
        )
        val createGate = CompletableDeferred<Unit>()
        fakeApi.createNoteGate = createGate

        val syncJob = launch { repository.syncWithServer() }
        runCurrent()

        // User deletes unsynced note before POST completes
        repository.deleteNote(1L)
        createGate.complete(Unit)
        syncJob.join()

        assertFalse(fakeDao.notes.containsKey(1L))
        assertTrue(999L in fakeApi.deletedNoteIds)
    }

    @Test
    fun `syncWithServer caches notesPath and clearAllLocalNotes resets it`() = runTest(testDispatcher) {
        val settingsStorage = SettingsStorage()
        val repoWithSettings = NotesRepository(
            noteDao = fakeDao,
            notesApi = fakeApi,
            tokenStorage = FakeTokenStorage("https://cloud.example.com"),
            settingsStorage = settingsStorage
        ).apply { ioDispatcher = testDispatcher }

        fakeApi.settingsResponse = NotesSettingsDto(notesPath = "CustomNotes")

        val result = repoWithSettings.syncWithServer()
        assertTrue(result.isSuccess)
        assertEquals("CustomNotes", settingsStorage.getNotesPath())

        repoWithSettings.clearAllLocalNotes()
        assertNull(settingsStorage.getNotesPath())
    }

    @Test
    fun `syncWithServer still succeeds when getSettings fails`() = runTest(testDispatcher) {
        fakeApi.settingsError = RuntimeException("404 Not Found")
        fakeApi.remoteNotes.add(NoteDto(id = 55L, title = "Note", content = "Body"))

        val result = repository.syncWithServer()

        assertTrue(result.isSuccess)
        assertEquals(1, fakeDao.notes.size)
    }

    @Test
    fun `getNoteShareUrl uses cached notesPath, fetches on demand when uncached, falls back on error, and returns null for unsynced`() = runTest(testDispatcher) {
        val settingsStorage = SettingsStorage()
        val repoWithSettings = NotesRepository(
            noteDao = fakeDao,
            notesApi = fakeApi,
            tokenStorage = FakeTokenStorage("https://cloud.example.com/nc"),
            settingsStorage = settingsStorage
        ).apply { ioDispatcher = testDispatcher }

        fakeDao.notes[1L] = NoteEntity(id = 1L, serverId = 321L, title = "Plan", category = "Work", syncStatus = SyncStatus.SYNCED)
        fakeDao.notes[2L] = NoteEntity(id = 2L, serverId = null, title = "Local Draft", syncStatus = SyncStatus.DIRTY)

        // Unsynced note returns null
        assertNull(repoWithSettings.getNoteShareUrl(2L))

        // Uncached notesPath fetches from settings endpoint once and caches it
        fakeApi.settingsResponse = NotesSettingsDto(notesPath = "MyNotes")
        val fetchedUrl = repoWithSettings.getNoteShareUrl(1L)
        assertEquals(
            "https://cloud.example.com/nc/apps/files/files/321?dir=%2FMyNotes%2FWork&editing=false&opendetails=true",
            fetchedUrl
        )
        assertEquals(1, fakeApi.getSettingsCalls)
        assertEquals("MyNotes", settingsStorage.getNotesPath())

        // Cached notesPath does not hit network again
        val cachedUrl = repoWithSettings.getNoteShareUrl(1L)
        assertEquals(fetchedUrl, cachedUrl)
        assertEquals(1, fakeApi.getSettingsCalls)

        // When uncached and getSettings fails, falls back to default "Notes"
        settingsStorage.setNotesPath(null)
        fakeApi.settingsError = RuntimeException("network error")
        val fallbackUrl = repoWithSettings.getNoteShareUrl(1L)
        assertEquals(
            "https://cloud.example.com/nc/apps/files/files/321?dir=%2FNotes%2FWork&editing=false&opendetails=true",
            fallbackUrl
        )
    }

    @Test
    fun `buildDuplicateTitle appends suffix or falls back when blank`() {
        assertEquals(
            "Shopping (copy)",
            NotesRepository.buildDuplicateTitle("  Shopping  ", "copy", "Note (copy)")
        )
        assertEquals(
            "Note (copy)",
            NotesRepository.buildDuplicateTitle("   ", "copy", "Note (copy)")
        )
        assertEquals(
            "Заметка (копия)",
            NotesRepository.buildDuplicateTitle("", "копия", "Заметка (копия)")
        )
    }

    @Test
    fun `duplicateNote copies content and category, resets favorite, and marks dirty`() = runTest(testDispatcher) {
        fakeDao.notes[1L] = NoteEntity(
            id = 1L,
            serverId = 42L,
            title = "Shopping",
            content = "- [ ] Milk\n- [ ] Bread",
            category = "Personal",
            favorite = true,
            etag = "etag-1",
            modified = 100L,
            syncStatus = SyncStatus.SYNCED
        )

        val duplicateId = repository.duplicateNote(1L, "copy", "Note (copy)")
        assertTrue(duplicateId != null && duplicateId != 1L)

        val copy = fakeDao.notes[duplicateId]!!
        assertEquals("Shopping (copy)", copy.title)
        assertEquals("- [ ] Milk\n- [ ] Bread", copy.content)
        assertEquals("Personal", copy.category)
        assertFalse(copy.favorite)
        assertNull(copy.serverId)
        assertNull(copy.etag)
        assertEquals(SyncStatus.DIRTY, copy.syncStatus)

        // Original remains unchanged
        val original = fakeDao.notes[1L]!!
        assertEquals("Shopping", original.title)
        assertTrue(original.favorite)
        assertEquals(42L, original.serverId)
    }

    @Test
    fun `duplicateNote returns null for missing or completely blank notes`() = runTest(testDispatcher) {
        assertNull(repository.duplicateNote(999L, "copy", "Note (copy)"))

        fakeDao.notes[2L] = NoteEntity(
            id = 2L,
            serverId = 55L,
            title = "   ",
            content = "\n  ",
            category = "Work",
            favorite = false,
            syncStatus = SyncStatus.SYNCED
        )
        assertNull(repository.duplicateNote(2L, "copy", "Note (copy)"))
        assertEquals(1, fakeDao.notes.size)
    }

    private class FakeTokenStorage(private val serverUrl: String?) : TokenStorage() {
        override fun getServerUrl(): String? = serverUrl
    }

    @Test
    fun `unchanged inventory requests no Markdown bodies after initial sync`() = runTest(testDispatcher) {
        repeat(5) { i ->
            fakeApi.remoteNotes.add(NoteDto(id = 100L + i, title = "Note $i", content = "Body $i", etag = "tag-$i"))
        }
        assertTrue(repository.syncWithServer().isSuccess)
        assertTrue(repository.syncWithServer().isSuccess)
        assertEquals(1, fakeApi.getNotesCalls)
        assertEquals(1, fakeApi.indexCalls)
        assertTrue(fakeApi.downloadedIds.isEmpty())
        assertEquals(5, fakeDao.notes.size)
    }

    @Test
    fun `only new and changed documents are downloaded and deleted cache rows disappear`() = runTest(testDispatcher) {
        fakeApi.remoteNotes.add(NoteDto(id = 100L, content = "Old", etag = "old", modified = 10))
        fakeApi.remoteNotes.add(NoteDto(id = 101L, content = "Unchanged", etag = "same", modified = 10))
        fakeApi.remoteNotes.add(NoteDto(id = 102L, content = "Removed", etag = "remove"))
        assertTrue(repository.syncWithServer().isSuccess)
        fakeApi.remoteNotes[0] = fakeApi.remoteNotes[0].copy(content = "New body", etag = "new")
        fakeApi.remoteNotes.removeAll { it.id == 102L }
        fakeApi.remoteNotes.add(NoteDto(id = 103L, content = "New note", etag = "new-note"))
        assertTrue(repository.syncWithServer().isSuccess)
        assertEquals(setOf(100L, 103L), fakeApi.downloadedIds.toSet())
        assertEquals(setOf(100L, 101L, 103L), fakeDao.notes.values.map { it.serverId }.toSet())
        assertEquals("New body", fakeDao.notes.values.single { it.serverId == 100L }.content)
    }

    @Test
    fun `failed changed document download leaves existing cache intact`() = runTest(testDispatcher) {
        fakeApi.remoteNotes.add(NoteDto(id = 100L, content = "Safe", etag = "old"))
        assertTrue(repository.syncWithServer().isSuccess)
        fakeApi.remoteNotes[0] = fakeApi.remoteNotes[0].copy(content = "New", etag = "new")
        fakeApi.failDownloadId = 100L
        assertTrue(repository.syncWithServer().isFailure)
        assertEquals("Safe", fakeDao.notes.values.single().content)
        fakeApi.failDownloadId = null
        assertTrue(repository.syncWithServer().isSuccess)
        assertEquals("New", fakeDao.notes.values.single().content)
    }

    @Test
    fun `failed push and deletion report failure and remain queued`() = runTest(testDispatcher) {
        fakeApi.remoteNotes.add(NoteDto(id = 100L, title = "Title", content = "Original", etag = "base"))
        fakeApi.remoteNotes.add(NoteDto(id = 101L, title = "Delete", content = "Other", etag = "base"))
        assertTrue(repository.syncWithServer().isSuccess)
        val edited = fakeDao.notes.values.single { it.serverId == 100L }
        val deleted = fakeDao.notes.values.single { it.serverId == 101L }
        repository.updateNote(edited.id, "Title", "Local", "", false)
        repository.deleteNote(deleted.id)
        fakeApi.failUpdate = true
        fakeApi.failDelete = true
        assertTrue(repository.syncWithServer().isFailure)
        assertEquals(SyncStatus.DIRTY, fakeDao.notes[edited.id]?.syncStatus)
        assertEquals(SyncStatus.PENDING_DELETE, fakeDao.notes[deleted.id]?.syncStatus)
    }

    private class FakeNoteDao : NoteDao {
        val notes = mutableMapOf<Long, NoteEntity>()

        override fun getAllNotes(): Flow<List<NoteEntity>> = flowOf(notes.values.toList())
        override fun getNotesByCategory(category: String): Flow<List<NoteEntity>> = flowOf(notes.values.filter { it.category == category })
        override fun getFavorites(): Flow<List<NoteEntity>> = flowOf(notes.values.filter { it.favorite })
        override fun searchNotes(query: String): Flow<List<NoteEntity>> = flowOf(notes.values.filter { it.title.contains(query) || it.content.contains(query) })
        override fun getCategories(): Flow<List<String>> = flowOf(notes.values.map { it.category }.distinct())
        override suspend fun getSyncSnapshot(): List<NoteEntity> =
            notes.values.filter { it.serverId != null }.sortedBy { it.id }

        override suspend fun updateSyncedFromServer(id: Long, serverId: Long, title: String, content: String,
            category: String, favorite: Boolean, etag: String?, modified: Long) {
            val current = notes[id] ?: return
            if (current.serverId == serverId && current.syncStatus == SyncStatus.SYNCED) {
                notes[id] = current.copy(title = title, content = content, category = category,
                    favorite = favorite, etag = etag, modified = modified)
            }
        }

        override suspend fun deleteSyncedByIds(ids: List<Long>) {
            for (id in ids) if (notes[id]?.syncStatus == SyncStatus.SYNCED) notes.remove(id)
        }

        override suspend fun getNotesByServerId(serverId: Long): List<NoteEntity> = notes.values.filter { it.serverId == serverId }
        override suspend fun getNoteByServerId(serverId: Long): NoteEntity? = notes.values.find { it.serverId == serverId }
        override suspend fun getNoteById(id: Long): NoteEntity? = notes[id]
        override suspend fun getDirtyNotes(): List<NoteEntity> = notes.values.filter { it.syncStatus == SyncStatus.DIRTY }
        override suspend fun getPendingDeleteNotes(): List<NoteEntity> = notes.values.filter { it.syncStatus == SyncStatus.PENDING_DELETE }
        override suspend fun insert(note: NoteEntity): Long {
            val newId = (notes.keys.maxOrNull() ?: 0L) + 1L
            val created = note.copy(id = newId)
            notes[newId] = created
            return newId
        }
        override suspend fun update(note: NoteEntity) {
            notes[note.id] = note
        }
        override suspend fun delete(note: NoteEntity) { notes.remove(note.id) }
        override suspend fun deleteById(id: Long) { notes.remove(id) }
        override suspend fun deletePureLocalPendingDeletes() {}
        override suspend fun clearAll() { notes.clear() }
    }

    private class FakeNotesApi : NotesApi {
        val remoteNotes = mutableListOf<NoteDto>()
        val deletedNoteIds = mutableListOf<Long>()
        var getNotesCalls = 0
        var getSettingsCalls = 0
        var settingsResponse = NotesSettingsDto(notesPath = "Notes")
        var settingsError: Throwable? = null
        var firstGetNotesGate: CompletableDeferred<Unit>? = null
        var createNoteGate: CompletableDeferred<Unit>? = null
        var updateNoteGate: CompletableDeferred<Unit>? = null

        override suspend fun getNoteIndex(): List<NoteSummaryDto> {
            indexCalls++
            return remoteNotes.map { NoteSummaryDto(it.id, it.etag, it.modified, it.title, it.category, it.favorite) }
        }
        override suspend fun getNotes(): List<NoteDto> {
            getNotesCalls++
            val gate = firstGetNotesGate
            if (gate != null && getNotesCalls == 1) {
                gate.await()
            }
            return remoteNotes
        }
        var indexCalls = 0
        val downloadedIds = mutableListOf<Long>()
        var failDownloadId: Long? = null
        var failUpdate = false
        var failDelete = false
        override suspend fun getNote(id: Long): NoteDto {
            downloadedIds.add(id)
            check(failDownloadId != id)
            return remoteNotes.first { it.id == id }
        }
        override suspend fun createNote(note: NoteCreateRequest): NoteDto {
            createNoteGate?.await()
            val created = NoteDto(id = 999L, title = note.title, content = note.content, etag = "etag-new", modified = 100L)
            remoteNotes.add(created)
            return created
        }
        override suspend fun updateNote(id: Long, note: NoteUpdateRequest): NoteDto {
            check(!failUpdate)
            updateNoteGate?.await()
            return NoteDto(id = id, title = note.title, content = note.content, etag = "etag-2", modified = 20L)
        }
        override suspend fun deleteNote(id: Long) {
            check(!failDelete)
            deletedNoteIds.add(id)
            remoteNotes.removeAll { it.id == id }
        }
        override suspend fun getSettings(): NotesSettingsDto {
            getSettingsCalls++
            settingsError?.let { throw it }
            return settingsResponse
        }
    }
}
