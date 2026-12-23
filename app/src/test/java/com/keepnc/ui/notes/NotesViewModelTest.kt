package com.keepnc.ui.notes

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
import com.keepnc.data.settings.NoteColorMetadata
import com.keepnc.data.repository.NotesRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NotesViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var fakeDao: FakeNoteDao
    private lateinit var fakeApi: FakeNotesApi
    private lateinit var repository: NotesRepository
    private lateinit var viewModel: NotesViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        fakeDao = FakeNoteDao()
        fakeApi = FakeNotesApi()

        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafeField = unsafeClass.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafe = unsafeField.get(null)
        val allocateMethod = unsafeClass.getMethod("allocateInstance", Class::class.java)
        val dummyTokenStorage = allocateMethod.invoke(unsafe, TokenStorage::class.java) as TokenStorage

        repository = NotesRepository(fakeDao, fakeApi, dummyTokenStorage).apply {
            ioDispatcher = testDispatcher
        }
        viewModel = NotesViewModel(repository)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `toggleSelection adds and removes note IDs`() = runTest {
        assertTrue(viewModel.selectedNoteIds.value.isEmpty())

        viewModel.toggleSelection(1L)
        assertEquals(setOf(1L), viewModel.selectedNoteIds.value)

        viewModel.toggleSelection(2L)
        assertEquals(setOf(1L, 2L), viewModel.selectedNoteIds.value)

        viewModel.toggleSelection(1L)
        assertEquals(setOf(2L), viewModel.selectedNoteIds.value)

        viewModel.clearSelection()
        assertTrue(viewModel.selectedNoteIds.value.isEmpty())
    }

    @Test
    fun `deleteSelectedNotes deletes all selected notes and clears selection`() = runTest {
        fakeDao.notes[1L] = NoteEntity(id = 1L, serverId = 101L, title = "N1", content = "C1", syncStatus = SyncStatus.SYNCED)
        fakeDao.notes[2L] = NoteEntity(id = 2L, serverId = 102L, title = "N2", content = "C2", syncStatus = SyncStatus.SYNCED)
        fakeDao.notes[3L] = NoteEntity(id = 3L, serverId = 103L, title = "N3", content = "C3", syncStatus = SyncStatus.SYNCED)

        viewModel.toggleSelection(1L)
        viewModel.toggleSelection(3L)
        assertEquals(setOf(1L, 3L), viewModel.selectedNoteIds.value)

        viewModel.deleteSelectedNotes()
        assertTrue(viewModel.selectedNoteIds.value.isEmpty())

        advanceUntilIdle()

        assertFalse(fakeDao.notes.containsKey(1L))
        assertTrue(fakeDao.notes.containsKey(2L))
        assertFalse(fakeDao.notes.containsKey(3L))
    }

    @Test
    fun `applyInitialFilterIfNeeded preserves drawer category filter after view recreation`() = runTest {
        viewModel.applyInitialFilterIfNeeded(NotesFilter.All)
        assertEquals(NotesFilter.All, viewModel.currentFilter.value)

        viewModel.setFilter(NotesFilter.ByCategory("Work"))
        assertEquals(NotesFilter.ByCategory("Work"), viewModel.currentFilter.value)

        // Simulate returning from EditorFragment where onViewCreated re-reads default "all" arg
        viewModel.applyInitialFilterIfNeeded(NotesFilter.All)
        assertEquals(NotesFilter.ByCategory("Work"), viewModel.currentFilter.value)
    }

    @Test
    fun `setSearchQuery preserves active category or favorites filter when empty and restores base filter on clear`() = runTest {
        viewModel.setFilter(NotesFilter.ByCategory("Work"))

        // Empty query when not searching must not clobber active category
        viewModel.setSearchQuery("")
        assertEquals(NotesFilter.ByCategory("Work"), viewModel.currentFilter.value)

        // Searching switches to Search, then clearing restores ByCategory("Work")
        viewModel.setSearchQuery("milk")
        assertEquals(NotesFilter.Search("milk"), viewModel.currentFilter.value)

        viewModel.setSearchQuery("")
        assertEquals(NotesFilter.ByCategory("Work"), viewModel.currentFilter.value)

        // Same for Favorites
        viewModel.setFilter(NotesFilter.Favorites)
        viewModel.setSearchQuery("")
        assertEquals(NotesFilter.Favorites, viewModel.currentFilter.value)
    }

    @Test
    fun `back resets active search to all notes before allowing default navigation`() = runTest {
        viewModel.setFilter(NotesFilter.All)
        viewModel.setSearchQuery("milk")
        assertEquals(NotesFilter.Search("milk"), viewModel.currentFilter.value)
        assertEquals(BoardBackAction.CLEARED_SEARCH, viewModel.handleBoardBack())
        assertEquals(NotesFilter.All, viewModel.currentFilter.value)
        assertEquals(BoardBackAction.DEFAULT, viewModel.handleBoardBack())
    }

    @Test
    fun `back clears selection before search then restores drawer filter`() = runTest {
        val category = NotesFilter.ByCategory("Work")
        viewModel.setFilter(category)
        viewModel.setSearchQuery("test")
        viewModel.toggleSelection(1L)
        assertEquals(BoardBackAction.CLEARED_SELECTION, viewModel.handleBoardBack())
        assertTrue(viewModel.selectedNoteIds.value.isEmpty())
        assertEquals(NotesFilter.Search("test"), viewModel.currentFilter.value)
        assertEquals(BoardBackAction.CLEARED_SEARCH, viewModel.handleBoardBack())
        assertEquals(category, viewModel.currentFilter.value)
    }

    @Test
    fun `duplicateSelectedNote duplicates single selected note, clears selection, and emits event`() = runTest {
        fakeDao.notes[1L] = NoteEntity(
            id = 1L,
            serverId = 101L,
            title = "Work Plan",
            content = "Task 1",
            category = "Work",
            favorite = true,
            syncStatus = SyncStatus.SYNCED
        )
        var duplicatedEvents = 0
        val collectJob = launch {
            viewModel.noteDuplicated.collect { duplicatedEvents++ }
        }

        // Complete initial sync first so duplicate's background sync can be gated
        advanceUntilIdle()
        fakeApi.createNoteGate = CompletableDeferred()

        viewModel.toggleSelection(1L)
        assertEquals(setOf(1L), viewModel.selectedNoteIds.value)

        viewModel.duplicateSelectedNote("copy", "Note (copy)")
        assertTrue(viewModel.selectedNoteIds.value.isEmpty())

        testDispatcher.scheduler.runCurrent()

        assertEquals(2, fakeDao.notes.size)
        val copy = fakeDao.notes.values.first { it.id != 1L }
        assertEquals("Work Plan (copy)", copy.title)
        assertEquals("Task 1", NoteColorMetadata.split(copy.content).body)
        assertEquals("Work", copy.category)
        assertFalse(copy.favorite)
        assertEquals(null, copy.serverId)
        assertEquals(SyncStatus.DIRTY, copy.syncStatus)
        assertEquals(1, duplicatedEvents)

        fakeApi.createNoteGate?.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, fakeApi.createdRequests.size)
        assertEquals("Work Plan (copy)", fakeApi.createdRequests.first().title)

        collectJob.cancel()
    }

    @Test
    fun `duplicateSelectedNote does nothing when zero or multiple notes are selected`() = runTest {
        fakeDao.notes[1L] = NoteEntity(id = 1L, serverId = 101L, title = "N1", content = "C1", syncStatus = SyncStatus.SYNCED)
        fakeDao.notes[2L] = NoteEntity(id = 2L, serverId = 102L, title = "N2", content = "C2", syncStatus = SyncStatus.SYNCED)

        var duplicatedEvents = 0
        val collectJob = launch {
            viewModel.noteDuplicated.collect { duplicatedEvents++ }
        }

        // Zero selected
        viewModel.duplicateSelectedNote("copy", "Note (copy)")
        advanceUntilIdle()
        assertEquals(2, fakeDao.notes.size)
        assertEquals(0, duplicatedEvents)

        // Multiple selected
        viewModel.toggleSelection(1L)
        viewModel.toggleSelection(2L)
        viewModel.duplicateSelectedNote("copy", "Note (copy)")
        advanceUntilIdle()
        assertEquals(2, fakeDao.notes.size)
        assertEquals(setOf(1L, 2L), viewModel.selectedNoteIds.value)
        assertEquals(0, duplicatedEvents)

        collectJob.cancel()
    }

    private class FakeNoteDao : NoteDao {
        val notes = mutableMapOf<Long, NoteEntity>()

        override fun getAllNotes(): Flow<List<NoteEntity>> = flowOf(notes.values.toList())
        override fun getNotesByCategory(category: String): Flow<List<NoteEntity>> = flowOf(notes.values.filter { it.category == category })
        override fun getFavorites(): Flow<List<NoteEntity>> = flowOf(notes.values.filter { it.favorite })
        override fun searchNotes(query: String): Flow<List<NoteEntity>> = flowOf(notes.values.filter { it.title.contains(query) || it.content.contains(query) })
        override fun getCategories(): Flow<List<String>> = flowOf(notes.values.map { it.category }.distinct())
        override suspend fun getSyncSnapshot(): List<NoteEntity> = notes.values.filter { it.serverId != null }.sortedBy { it.id }
        override suspend fun updateSyncedFromServer(id: Long, serverId: Long, title: String, content: String,
            category: String, favorite: Boolean, etag: String?, modified: Long, created: Long?) {
            val current = notes[id] ?: return
            if (current.serverId == serverId && current.syncStatus == SyncStatus.SYNCED) {
                notes[id] = current.copy(title = title, content = content, category = category,
                    favorite = favorite, etag = etag, modified = modified, created = created)
            }
        }
        override suspend fun rememberCreationDate(id: Long, created: Long) {
            val current = notes[id] ?: return
            if (current.serverId != null && current.created != created) notes[id] = current.copy(created = created)
        }
        override suspend fun deleteSyncedByIds(ids: List<Long>) {}
        override suspend fun getNotesByServerId(serverId: Long): List<NoteEntity> = notes.values.filter { it.serverId == serverId }
        override suspend fun getNoteByServerId(serverId: Long): NoteEntity? = notes.values.find { it.serverId == serverId }
        override suspend fun getNoteById(id: Long): NoteEntity? = notes[id]
        override suspend fun getDirtyNotes(): List<NoteEntity> = notes.values.filter { it.syncStatus == SyncStatus.DIRTY || it.syncStatus.metadataDirty }
        override suspend fun getPendingDeleteNotes(): List<NoteEntity> = notes.values.filter { it.syncStatus == SyncStatus.PENDING_DELETE }
        override suspend fun insert(note: NoteEntity): Long {
            val newId = (notes.keys.maxOrNull() ?: 0L) + 1L
            notes[newId] = note.copy(id = newId)
            return newId
        }
        override suspend fun updateAll(notes: List<NoteEntity>) { notes.forEach { update(it) } }
        override suspend fun update(note: NoteEntity) { notes[note.id] = note }
        override suspend fun delete(note: NoteEntity) { notes.remove(note.id) }
        override suspend fun deleteById(id: Long) { notes.remove(id) }
        override suspend fun deletePureLocalPendingDeletes() {}
        override suspend fun clearAll() { notes.clear() }
    }

    private class FakeNotesApi : NotesApi {
        val createdRequests = mutableListOf<NoteCreateRequest>()
        var createNoteGate: CompletableDeferred<Unit>? = null

        override suspend fun getNotes(): List<NoteDto> = emptyList()
        override suspend fun getNoteIndex(): List<NoteSummaryDto> = emptyList()
        override suspend fun getNote(id: Long): NoteDto = NoteDto(id = id)
        override suspend fun createNote(note: NoteCreateRequest): NoteDto {
            createdRequests.add(note)
            createNoteGate?.await()
            return NoteDto(id = 999L, title = note.title, content = note.content)
        }
        override suspend fun updateNote(id: Long, note: NoteUpdateRequest, etag: String?): NoteDto = NoteDto(id = id, favorite = note.favorite)
        override suspend fun updateNoteContent(id: Long, etag: String, note: com.keepnc.data.remote.dto.NoteContentUpdateRequest): NoteDto =
            error("Color sync is not used in this test")
        override suspend fun deleteNote(id: Long) {}
        override suspend fun getSettings(): NotesSettingsDto = NotesSettingsDto(notesPath = "Notes")
    }
}
