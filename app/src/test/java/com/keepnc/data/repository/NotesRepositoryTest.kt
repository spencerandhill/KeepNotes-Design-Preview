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
import com.keepnc.data.settings.NoteColorMetadata
import com.keepnc.data.settings.BoardPlacement
import com.keepnc.data.settings.CardAccent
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
import org.junit.Assert.assertNotNull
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
        fakeApi.remoteNotes.add(NoteDto(id = 100L, title = "Shopping", content = "- [ ] Milk", etag = "etag-1", modified = 10L))

        val syncJob = launch { repository.syncWithServer() }
        runCurrent()

        // User checks another item while PUT /notes/100 is still in flight
        repository.saveEditorChanges(1L, "Shopping", "- [x] Milk\n- [ ] Bread", "", false, null)
        updateGate.complete(Unit)
        syncJob.join()

        val local = fakeDao.notes[1L]!!
        assertEquals("- [x] Milk\n- [ ] Bread", NoteColorMetadata.split(local.content).body)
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
        assertEquals("- [ ] Milk\n- [ ] Bread", NoteColorMetadata.split(copy.content).body)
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
    fun `duplicate of a V1 note gets own creation date and no reserved slots`() = runTest(testDispatcher) {
        val content = NoteColorMetadata.create("Body", 10000L, "web", CardAccent.SAGE)
        val placed = NoteColorMetadata.withPlacement(content, false, BoardPlacement(false, 2, 20000L))!!
        val original = NoteEntity(id = 1L, serverId = 42L, title = "Source", content = placed,
            favorite = true, syncStatus = SyncStatus.SYNCED)
        fakeDao.notes[1L] = original

        val id = checkNotNull(repository.duplicateNote(1L, "copy", "Note (copy)"))
        val copy = checkNotNull(fakeDao.notes[id])
        val metadata = checkNotNull(NoteColorMetadata.split(copy.content).metadata)
        assertEquals("Body", NoteColorMetadata.split(copy.content).body)
        assertEquals("android", metadata.createdBy)
        assertTrue(checkNotNull(metadata.createdAt) > 10000L)
        assertEquals(CardAccent.SAGE, NoteColorMetadata.accent(copy.content))
        assertNull(metadata.reorderedAt)
        assertNull(NoteColorMetadata.placement(copy.content, false))
        assertNull(NoteColorMetadata.placement(copy.content, true))
        assertFalse(copy.favorite)
        assertEquals(original, fakeDao.notes[1L])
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
    fun `offline color is stored as Markdown then merges with latest server text`() = runTest(testDispatcher) {
        fakeDao.notes[1L] = NoteEntity(id = 1L, serverId = 101L, title = "Old", content = "Cached old body", etag = "old", syncStatus = SyncStatus.SYNCED)
        fakeApi.remoteNotes.add(NoteDto(id = 101L, title = "Latest", content = "Latest server text", category = "Work", favorite = true, etag = "latest", modified = 10L))
        assertTrue(repository.setCardAccent(1L, com.keepnc.data.settings.CardAccent.SAGE))
        assertMetadata("Cached old body", "sage", fakeDao.notes[1L]?.content)
        assertEquals(SyncStatus.COLOR_DIRTY, fakeDao.notes[1L]?.syncStatus)
        assertEquals("Latest server text", fakeApi.remoteNotes.single().content)
        assertTrue(repository.syncWithServer().isSuccess)
        val expected = fakeApi.remoteNotes.single().content
        assertMetadata("Latest server text", "sage", expected)
        assertEquals(expected, fakeApi.remoteNotes.single().content)
        assertEquals("Work", fakeApi.remoteNotes.single().category)
        assertTrue(fakeApi.remoteNotes.single().favorite)
        assertEquals(expected, fakeDao.notes[1L]?.content)
        assertEquals(SyncStatus.SYNCED, fakeDao.notes[1L]?.syncStatus)
        assertTrue(repository.setCardAccent(1L, com.keepnc.data.settings.CardAccent.DEFAULT))
        assertTrue(repository.syncWithServer().isSuccess)
        assertMetadata("Latest server text", null, fakeApi.remoteNotes.single().content)
    }

    @Test
    fun `conditional color conflict keeps complete Markdown queued for retry`() = runTest(testDispatcher) {
        val local = NoteEntity(id = 1L, serverId = 101L, content = "Local text", syncStatus = SyncStatus.SYNCED)
        fakeDao.notes[1L] = local
        val remote = NoteDto(id = 101L, content = "Remote version", etag = "remote")
        fakeApi.remoteNotes.add(remote)
        fakeApi.rejectColorUpdate = true
        assertTrue(repository.setCardAccent(1L, com.keepnc.data.settings.CardAccent.ROSE))
        assertTrue(repository.syncWithServer().isFailure)
        assertEquals(remote, fakeApi.remoteNotes.single())
        assertEquals(SyncStatus.COLOR_DIRTY, fakeDao.notes[1L]?.syncStatus)
        assertMetadata("Local text", "rose", fakeDao.notes[1L]?.content)
        fakeApi.rejectColorUpdate = false
        assertTrue(repository.syncWithServer().isSuccess)
        assertMetadata("Remote version", "rose", fakeApi.remoteNotes.single().content)
    }

    @Test
    fun `new offline note uploads complete markdown including color`() = runTest(testDispatcher) {
        fakeDao.notes[1L] = NoteEntity(id = 1L, content = "Offline draft", syncStatus = SyncStatus.DIRTY)
        assertTrue(repository.setCardAccent(1L, com.keepnc.data.settings.CardAccent.SKY))
        assertEquals(SyncStatus.DIRTY, fakeDao.notes[1L]?.syncStatus)
        assertTrue(repository.syncWithServer().isSuccess)
        assertMetadata("Offline draft", "sky", fakeApi.remoteNotes.single().content)
        assertEquals(SyncStatus.SYNCED, fakeDao.notes[1L]?.syncStatus)
    }

    @Test
    fun `ordinary editor save preserves color metadata`() = runTest(testDispatcher) {
        fakeDao.notes[1L] = NoteEntity(id = 1L, content = NoteColorMetadata.withAccent("Original", com.keepnc.data.settings.CardAccent.SKY)!!)
        repository.saveEditorChanges(1L, "Note", "Edited", "", false, null)
        assertMetadata("Edited", "sky", fakeDao.notes[1L]?.content)
    }

    @Test
    fun `order queued locally merges with remote text and color and preserves modification date`() = runTest(testDispatcher) {
        val old = NoteEntity(id = 1L, serverId = 101L, content = "Old text", modified = 10L, syncStatus = SyncStatus.SYNCED)
        val other = NoteEntity(id = 2L, serverId = 102L, content = "Other", modified = 20L, syncStatus = SyncStatus.SYNCED)
        fakeDao.notes[1L] = old
        fakeDao.notes[2L] = other
        fakeApi.remoteNotes.add(NoteDto(id = 101L, content = NoteColorMetadata.withAccent("Remote edit", com.keepnc.data.settings.CardAccent.SAGE)!!, modified = 12L, etag = "a"))
        fakeApi.remoteNotes.add(NoteDto(id = 102L, content = "Other", modified = 20L, etag = "b"))
        assertEquals(BoardOrderResult.SAVED, repository.setBoardPosition(1L, 0))
        assertEquals(SyncStatus.ORDER_DIRTY, fakeDao.notes[1L]?.syncStatus)
        assertEquals("Old text", com.keepnc.data.settings.NoteColorMetadata.split(fakeDao.notes[1L]!!.content).body)
        assertEquals(other, fakeDao.notes[2L])
        assertTrue(repository.syncWithServer().isSuccess)
        val saved = fakeApi.remoteNotes.first { it.id == 101L }
        assertEquals("Remote edit", com.keepnc.data.settings.NoteColorMetadata.split(saved.content!!).body)
        assertEquals("sage", com.keepnc.data.settings.NoteColorMetadata.split(saved.content).key)
        assertEquals(0, NoteColorMetadata.placement(saved.content, false)?.slot)
        assertEquals(12L, saved.modified)
        assertEquals(BoardOrderResult.SAVED, repository.resetBoardPosition(1L))
        assertTrue(repository.syncWithServer().isSuccess)
        val reset = fakeApi.remoteNotes.first { it.id == 101L }
        assertMetadata("Remote edit", "sage", reset.content)
        assertNull(NoteColorMetadata.placement(reset.content!!, false))
        assertEquals(12L, reset.modified)
    }

    @Test
    fun `queued color and order coexist and retry conflict without losing local markers`() = runTest(testDispatcher) {
        fakeDao.notes[1L] = NoteEntity(id = 1L, serverId = 101L, content = "Body", modified = 10, syncStatus = SyncStatus.SYNCED)
        fakeDao.notes[2L] = NoteEntity(id = 2L, serverId = 102L, content = "Other", modified = 20, syncStatus = SyncStatus.SYNCED)
        fakeApi.remoteNotes.add(NoteDto(id = 101L, content = "Body", modified = 10, etag = "a"))
        fakeApi.remoteNotes.add(NoteDto(id = 102L, content = "Other", modified = 20, etag = "b"))
        assertTrue(repository.setCardAccent(1L, com.keepnc.data.settings.CardAccent.ROSE))
        assertEquals(BoardOrderResult.SAVED, repository.setBoardPosition(1L, 0))
        assertEquals(SyncStatus.COLOR_ORDER_DIRTY, fakeDao.notes[1L]?.syncStatus)
        fakeApi.rejectColorUpdate = true
        assertTrue(repository.syncWithServer().isFailure)
        assertEquals(SyncStatus.COLOR_ORDER_DIRTY, fakeDao.notes[1L]?.syncStatus)
        fakeApi.rejectColorUpdate = false
        assertTrue(repository.syncWithServer().isSuccess)
        val parts = com.keepnc.data.settings.NoteColorMetadata.split(fakeApi.remoteNotes.first { it.id == 101L }.content!!)
        assertEquals("Body", parts.body)
        assertEquals("rose", parts.key)
        assertEquals(0, parts.metadata?.other?.placement?.slot)
    }

    @Test
    fun `drag commit rejects changed snapshots and only saves the exact preview`() = runTest(testDispatcher) {
        val one = NoteEntity(id = 1L, serverId = 101L, modified = 10L, content = "One", syncStatus = SyncStatus.SYNCED)
        val two = NoteEntity(id = 2L, serverId = 102L, modified = 20L, content = "Two", syncStatus = SyncStatus.SYNCED)
        fakeDao.notes[1L] = one
        fakeDao.notes[2L] = two
        val snapshot = listOf(two, one)
        fakeDao.notes[2L] = two.copy(content = "Edited while dragging")
        assertEquals(BoardOrderResult.UNCHANGED, repository.commitBoardPreview(snapshot, 1L, 0))
        assertEquals(one, fakeDao.notes[1L])
        assertEquals("Edited while dragging", fakeDao.notes[2L]?.content)
        val updated = listOf(fakeDao.notes[2L]!!, one)
        assertEquals(BoardOrderResult.SAVED, repository.commitBoardPreview(updated, 1L, 0))
        assertEquals(listOf(1L, 2L), com.keepnc.data.settings.BoardOrdering.sort(fakeDao.notes.values.toList()).map { it.id })
        assertEquals(0, NoteColorMetadata.placement(fakeDao.notes[1L]!!.content, false)?.slot)
    }

    @Test
    fun `favorite queues offline and merges native flag with entire latest Markdown without changing date`() = runTest(testDispatcher) {
        val cached = NoteColorMetadata.withAccent("Cached body", com.keepnc.data.settings.CardAccent.SAGE)!!
        val latest = NoteColorMetadata.withPlacement(
            NoteColorMetadata.withAccent("Edited on browser", com.keepnc.data.settings.CardAccent.ROSE)!!,
            false, com.keepnc.data.settings.BoardPlacement(false, 0, 20000L)
        )!!
        fakeDao.notes[1L] = NoteEntity(id = 1L, serverId = 101L, content = cached, modified = 10L,
            etag = "old", syncStatus = SyncStatus.SYNCED)
        fakeApi.remoteNotes.add(NoteDto(id = 101L, content = latest, category = "Work", modified = 25L, etag = "new"))
        assertTrue(repository.setNoteFavorite(1L, true))
        val queued = fakeDao.notes[1L]!!
        assertTrue(queued.favorite)
        assertEquals(cached, queued.content)
        assertEquals(10L, queued.modified)
        assertEquals(SyncStatus.FAVORITE_DIRTY, queued.syncStatus)
        assertFalse(fakeApi.remoteNotes.single().favorite)
        assertTrue(repository.syncWithServer().isSuccess)
        val remote = fakeApi.remoteNotes.single()
        assertTrue(remote.favorite)
        assertMetadata("Edited on browser", "rose", remote.content)
        assertNotNull(NoteColorMetadata.placement(remote.content!!, false))
        assertEquals(25L, remote.modified)
        assertEquals("Work", remote.category)
        assertEquals(SyncStatus.SYNCED, fakeDao.notes[1L]?.syncStatus)
        // Unstar without switching back into full document editing.
        assertTrue(repository.setNoteFavorite(1L, false))
        assertTrue(repository.syncWithServer().isSuccess)
        assertFalse(fakeApi.remoteNotes.single().favorite)
        assertMetadata("Edited on browser", "rose", fakeApi.remoteNotes.single().content)
        assertEquals(25L, fakeApi.remoteNotes.single().modified)
    }

    @Test
    fun `favorite composes with existing pending color and order and retries conflict`() = runTest(testDispatcher) {
        fakeDao.notes[1L] = NoteEntity(id = 1L, serverId = 101L, content = "Body", modified = 10L, syncStatus = SyncStatus.SYNCED)
        fakeDao.notes[2L] = NoteEntity(id = 2L, serverId = 102L, content = "Other", modified = 20L, syncStatus = SyncStatus.SYNCED)
        fakeApi.remoteNotes.add(NoteDto(id = 101L, content = "Body", modified = 10L, etag = "a"))
        fakeApi.remoteNotes.add(NoteDto(id = 102L, content = "Other", modified = 20L, etag = "b"))
        assertTrue(repository.setCardAccent(1L, com.keepnc.data.settings.CardAccent.SAGE))
        assertEquals(BoardOrderResult.SAVED, repository.setBoardPosition(1L, 0))
        assertTrue(repository.setNoteFavorite(1L, true))
        assertEquals(SyncStatus.COLOR_ORDER_FAVORITE_DIRTY, fakeDao.notes[1L]?.syncStatus)
        val local = fakeDao.notes[1L]!!
        fakeApi.rejectColorUpdate = true
        assertTrue(repository.syncWithServer().isFailure)
        assertEquals(local, fakeDao.notes[1L])
        fakeApi.rejectColorUpdate = false
        assertTrue(repository.syncWithServer().isSuccess)
        val saved = fakeApi.remoteNotes.first { it.id == 101L }
        assertTrue(saved.favorite)
        assertEquals(local.content, saved.content)
        assertEquals(10L, saved.modified)
        assertEquals(SyncStatus.SYNCED, fakeDao.notes[1L]?.syncStatus)
    }

    @Test
    fun `remote favorite changes refresh even if etag and timestamp are unchanged`() = runTest(testDispatcher) {
        fakeDao.notes[1L] = NoteEntity(id = 1L, serverId = 101L, content = "Body", modified = 10L, etag = "same", syncStatus = SyncStatus.SYNCED)
        fakeApi.remoteNotes.add(NoteDto(id = 101L, content = "Body", modified = 10L, etag = "same", favorite = true))
        assertTrue(repository.syncWithServer().isSuccess)
        assertTrue(fakeDao.notes[1L]!!.favorite)
    }

    @Test
    fun `favorite on a new local note remains a full pending create`() = runTest(testDispatcher) {
        fakeDao.notes[1L] = NoteEntity(id = 1L, content = "New note", modified = 10L, syncStatus = SyncStatus.DIRTY)
        assertTrue(repository.setNoteFavorite(1L, true))
        assertEquals(SyncStatus.DIRTY, fakeDao.notes[1L]?.syncStatus)
        assertTrue(repository.syncWithServer().isSuccess)
        assertTrue(fakeApi.remoteNotes.single().favorite)
        assertEquals("New note", NoteColorMetadata.split(fakeApi.remoteNotes.single().content!!).body)
    }

    @Test
    fun `repository restores both manually remembered group positions and reset affects one group only`() = runTest(testDispatcher) {
        val notes = listOf(
            NoteEntity(id = 1L, serverId = 101L, content = "One", modified = 10L, syncStatus = SyncStatus.SYNCED),
            NoteEntity(id = 2L, serverId = 102L, content = "Two", modified = 20L, syncStatus = SyncStatus.SYNCED),
            NoteEntity(id = 3L, serverId = 103L, content = "Three", modified = 30L, favorite = true, syncStatus = SyncStatus.SYNCED)
        )
        notes.forEach {
            fakeDao.notes[it.id] = it
            fakeApi.remoteNotes.add(NoteDto(id = it.serverId!!, content = it.content, modified = it.modified,
                favorite = it.favorite, etag = "initial-${it.id}"))
        }
        assertEquals(BoardOrderResult.SAVED, repository.setBoardPosition(1L, 0))
        val normal = fakeDao.notes[1L]!!.content
        assertTrue(repository.setNoteFavorite(1L, true))
        assertEquals(normal, fakeDao.notes[1L]!!.content)
        assertEquals(BoardOrderResult.SAVED, repository.setBoardPosition(1L, 0))
        val dual = fakeDao.notes[1L]!!.content
        assertEquals(0, com.keepnc.data.settings.NoteColorMetadata.placement(dual, false)?.slot)
        assertEquals(0, com.keepnc.data.settings.NoteColorMetadata.placement(dual, true)?.slot)
        assertTrue(repository.setNoteFavorite(1L, false))
        assertEquals(listOf(3L,1L,2L), com.keepnc.data.settings.BoardOrdering.sort(fakeDao.notes.values.toList()).map { it.id })
        assertTrue(repository.syncWithServer().isSuccess)
        assertEquals(dual, fakeApi.remoteNotes.first { it.id == 101L }.content)
        assertEquals(10L, fakeApi.remoteNotes.first { it.id == 101L }.modified)
        assertEquals(BoardOrderResult.SAVED, repository.resetBoardPosition(1L))
        assertNull(com.keepnc.data.settings.NoteColorMetadata.placement(fakeDao.notes[1L]!!.content, false))
        assertNotNull(com.keepnc.data.settings.NoteColorMetadata.placement(fakeDao.notes[1L]!!.content, true))
    }

    private fun assertMetadata(body: String, color: String?, content: String?) {
        val parts = NoteColorMetadata.split(checkNotNull(content))
        assertEquals(body, parts.body)
        assertEquals(color, parts.key)
        assertNotNull(parts.metadata)
    }

    @Test
    fun `sync never rewrites documents solely due to their metadata format`() = runTest(testDispatcher) {
        val current = NoteColorMetadata.create("Body\r\n", 10000L, "web")
        val old = current.replaceFirst("metadata v1", "metadata v3")
        val bodies = listOf(old, "Unmanaged", current)
        for ((i, body) in bodies.withIndex()) {
            fakeApi.remoteNotes.add(NoteDto(id = 100L + i, content = body, modified = 20L, etag = "e$i"))
        }
        assertTrue(repository.syncWithServer().isSuccess)
        assertEquals(bodies, fakeApi.remoteNotes.map { it.content })
        assertEquals(bodies, fakeDao.notes.values.sortedBy { it.serverId }.map { it.content })
        assertTrue(fakeApi.writtenIds.isEmpty())
        assertTrue(repository.syncWithServer().isSuccess)
        assertTrue(fakeApi.downloadedIds.isEmpty())
        assertTrue(fakeApi.writtenIds.isEmpty())
    }

    @Test
    fun `initial bulk download followed by unchanged index transfers zero note bodies`() = runTest(testDispatcher) {
        for (id in 100L..104L) fakeApi.remoteNotes.add(NoteDto(id = id, content = "Text $id", etag = "e$id", modified = 10))
        assertTrue(repository.syncWithServer().isSuccess)
        assertEquals(1, fakeApi.getNotesCalls)
        assertEquals(5, fakeDao.notes.size)
        assertTrue(repository.syncWithServer().isSuccess)
        assertEquals(1, fakeApi.getNotesCalls)
        assertEquals(1, fakeApi.getIndexCalls)
        assertTrue(fakeApi.downloadedIds.isEmpty())
        assertTrue(fakeApi.writtenIds.isEmpty())
    }

    @Test
    fun `creation dates from unchanged index are cached without downloading or rewriting bodies`() = runTest(testDispatcher) {
        fakeApi.remoteNotes.addAll(listOf(
            NoteDto(id = 100L, content = "Newer", etag = "a", modified = 10),
            NoteDto(id = 101L, content = "Older", etag = "b", modified = 20)
        ))
        assertTrue(repository.syncWithServer().isSuccess)
        fakeApi.remoteNotes[0] = fakeApi.remoteNotes[0].copy(created = 9)
        fakeApi.remoteNotes[1] = fakeApi.remoteNotes[1].copy(created = 5)
        assertTrue(repository.syncWithServer().isSuccess)
        assertTrue(fakeApi.downloadedIds.isEmpty())
        assertTrue(fakeApi.writtenIds.isEmpty())
        val order = { com.keepnc.data.settings.BoardOrdering.sort(fakeDao.notes.values.toList()).map { it.serverId } }
        assertEquals(listOf(100L, 101L), order())
        fakeApi.remoteNotes[1] = fakeApi.remoteNotes[1].copy(created = 12)
        assertTrue(repository.syncWithServer().isSuccess)
        assertEquals(listOf(101L, 100L), order())
        assertTrue(fakeApi.downloadedIds.isEmpty())
        assertTrue(fakeApi.writtenIds.isEmpty())
        fakeApi.remoteNotes[1] = fakeApi.remoteNotes[1].copy(created = 0)
        assertTrue(repository.syncWithServer().isSuccess)
        assertEquals(listOf(101L, 100L), order())
        fakeApi.remoteNotes[1] = fakeApi.remoteNotes[1].copy(created = null, content = "Edited", modified = 40, etag = "new")
        assertTrue(repository.syncWithServer().isSuccess)
        assertEquals(listOf(101L), fakeApi.downloadedIds)
        assertEquals(listOf(101L, 100L), order())
        assertEquals(12L, fakeDao.notes.values.first { it.serverId == 101L }.created)
        fakeApi.remoteNotes[1] = fakeApi.remoteNotes[1].copy(created = 3, content = "Edited again", etag = "newer")
        assertTrue(repository.syncWithServer().isSuccess)
        assertEquals(listOf(100L, 101L), order())
        assertEquals(3L, fakeDao.notes.values.first { it.serverId == 101L }.created)
        assertTrue(fakeApi.writtenIds.isEmpty())
    }

    @Test
    fun `new local notes learn native file creation when uploaded`() = runTest(testDispatcher) {
        val id = repository.createNote("New", "Text", "", false)
        val local = fakeDao.notes.getValue(id)
        assertNull(local.created)
        assertNotNull(NoteColorMetadata.creation(local.content))
        fakeApi.nextFileCreation = 42L
        assertTrue(repository.syncWithServer().isSuccess)
        val synced = fakeDao.notes.getValue(id)
        assertEquals(42L, synced.created)
        assertEquals(local.content, synced.content)
        assertEquals(SyncStatus.SYNCED, synced.syncStatus)
    }

    @Test
    fun `only changed ETags and new IDs download even if native modification time is identical`() = runTest(testDispatcher) {
        val base = NoteColorMetadata.create("Original", 10000L, "web")
        fakeApi.remoteNotes.addAll(listOf(
            NoteDto(id = 100L, content = base, etag = "a", modified = 10),
            NoteDto(id = 101L, content = "Unchanged", etag = "b", modified = 20),
            NoteDto(id = 102L, content = "Deleted", etag = "c", modified = 30)
        ))
        assertTrue(repository.syncWithServer().isSuccess)
        val changed = NoteColorMetadata.withAccent(base, com.keepnc.data.settings.CardAccent.SAGE)!!
        fakeApi.remoteNotes[0] = fakeApi.remoteNotes[0].copy(content = changed, etag = "new-a")
        fakeApi.remoteNotes.removeAll { it.id == 102L }
        fakeApi.remoteNotes.add(NoteDto(id = 103L, content = "New", etag = "d", modified = 5))
        assertTrue(repository.syncWithServer().isSuccess)
        assertEquals(setOf(100L, 103L), fakeApi.downloadedIds.toSet())
        assertEquals(2, fakeApi.downloadedIds.size)
        assertEquals(1, fakeApi.getNotesCalls)
        assertEquals(changed, fakeDao.notes.values.first { it.serverId == 100L }.content)
        assertEquals("Unchanged", fakeDao.notes.values.first { it.serverId == 101L }.content)
        assertEquals("New", fakeDao.notes.values.first { it.serverId == 103L }.content)
        assertFalse(fakeDao.notes.values.any { it.serverId == 102L })
        fakeApi.downloadedIds.clear()
        assertTrue(repository.syncWithServer().isSuccess)
        assertTrue(fakeApi.downloadedIds.isEmpty())
    }

    @Test
    fun `unknown ETag downloads rather than trusting unchanged timestamp`() = runTest(testDispatcher) {
        fakeDao.notes[1L] = NoteEntity(id = 1L, serverId = 100L, content = "Old text", modified = 10,
            syncStatus = SyncStatus.SYNCED)
        fakeApi.remoteNotes.add(NoteDto(id = 100L, content = "Different text", modified = 10))
        assertTrue(repository.syncWithServer().isSuccess)
        assertEquals(listOf(100L), fakeApi.downloadedIds)
        assertEquals("Different text", fakeDao.notes[1L]?.content)
    }

    @Test
    fun `failed body download preserves cached text and retries even with another remote deletion`() = runTest(testDispatcher) {
        val cached = NoteEntity(id = 1L, serverId = 100L, content = "Safe local text", modified = 10,
            etag = "old", syncStatus = SyncStatus.SYNCED)
        fakeDao.notes[1L] = cached
        fakeDao.notes[2L] = cached.copy(id = 2L, serverId = 101L)
        fakeApi.remoteNotes.add(NoteDto(id = 100L, content = "New text", modified = 10, etag = "new"))
        fakeApi.failDownloadId = 100L
        assertTrue(repository.syncWithServer().isFailure)
        assertEquals(cached, fakeDao.notes[1L])
        assertNotNull(fakeDao.notes[2L])
        fakeApi.failDownloadId = null
        assertTrue(repository.syncWithServer().isSuccess)
        assertEquals("New text", fakeDao.notes[1L]?.content)
        assertNull(fakeDao.notes[2L])
    }

    @Test
    fun `server error or missing body cannot replace valid cached text`() = runTest(testDispatcher) {
        val cached = NoteEntity(id = 1L, serverId = 100L, content = "Real text", modified = 10,
            etag = "old", syncStatus = SyncStatus.SYNCED)
        fakeDao.notes[1L] = cached
        fakeApi.remoteNotes.add(NoteDto(id = 100L, content = "File locked", etag = "new", error = true))
        assertTrue(repository.syncWithServer().isFailure)
        assertEquals(cached, fakeDao.notes[1L])
        fakeApi.remoteNotes[0] = fakeApi.remoteNotes[0].copy(error = false, content = null)
        assertTrue(repository.syncWithServer().isFailure)
        assertEquals(cached, fakeDao.notes[1L])
    }

    @Test
    fun `local edit made while changed note downloads stays queued`() = runTest(testDispatcher) {
        fakeDao.notes[1L] = NoteEntity(id = 1L, serverId = 100L, content = "Old", modified = 10,
            etag = "old", syncStatus = SyncStatus.SYNCED)
        fakeApi.remoteNotes.add(NoteDto(id = 100L, content = "Remote", modified = 20, etag = "new"))
        val gate = CompletableDeferred<Unit>()
        fakeApi.downloadGate = gate
        val job = launch { repository.syncWithServer() }
        runCurrent()
        assertEquals(listOf(100L), fakeApi.downloadedIds)
        repository.saveEditorChanges(1L, "Local", "Local edit", "", false, null)
        gate.complete(Unit)
        job.join()
        assertEquals("Local edit", NoteColorMetadata.split(fakeDao.notes[1L]!!.content).body)
        assertEquals(SyncStatus.DIRTY, fakeDao.notes[1L]?.syncStatus)
        assertEquals("old", fakeDao.notes[1L]?.etag)
    }

    @Test
    fun `invalid index cannot remove cached notes`() = runTest(testDispatcher) {
        fakeDao.notes[1L] = NoteEntity(id = 1L, serverId = 100L, content = "Safe", etag = "old", syncStatus = SyncStatus.SYNCED)
        fakeApi.remoteNotes.add(NoteDto(id = 200L, content = "New", etag = "a"))
        fakeApi.remoteNotes.add(NoteDto(id = 200L, content = "Duplicate", etag = "b"))
        assertTrue(repository.syncWithServer().isFailure)
        assertEquals("Safe", fakeDao.notes[1L]?.content)
        assertTrue(fakeApi.downloadedIds.isEmpty())
    }

    @Test
    fun `concurrent text edit preserves server original and creates exactly one durable conflict copy`() = runTest(testDispatcher) {
        fakeApi.remoteNotes.add(NoteDto(id = 100L, title = "Title", content = "Original", etag = "base"))
        assertTrue(repository.syncWithServer().isSuccess)
        val localId = fakeDao.notes.values.single().id
        repository.saveEditorChanges(localId, null, "Android text", null, null, null)
        fakeApi.remoteNotes[0] = fakeApi.remoteNotes[0].copy(content = "Web text", etag = "web")
        assertTrue(repository.syncWithServer().isSuccess)
        assertTrue(repository.syncWithServer().isSuccess)
        val original = fakeApi.remoteNotes.single { it.id == 100L }
        val copy = fakeApi.remoteNotes.single { it.id != 100L }
        assertEquals("Web text", original.content)
        assertEquals("Android text", NoteColorMetadata.split(copy.content!!).body)
        assertEquals("Title (conflict copy)", copy.title)
        assertEquals(2, fakeDao.notes.size)
        assertTrue(fakeDao.notes.values.all { it.syncStatus == SyncStatus.SYNCED })
        assertTrue(fakeApi.writtenIds.isEmpty())
    }

    @Test
    fun `HTTP 412 after a competing edit retains local text and retry keeps both`() = runTest(testDispatcher) {
        fakeApi.remoteNotes.add(NoteDto(id = 100L, title = "Title", content = "Original", etag = "base"))
        assertTrue(repository.syncWithServer().isSuccess)
        val localId = fakeDao.notes.values.single().id
        repository.saveEditorChanges(localId, null, "Android text", null, null, null)
        val gate = CompletableDeferred<Unit>()
        fakeApi.updateNoteGate = gate
        var succeeded = true
        val job = launch { succeeded = repository.syncWithServer().isSuccess }
        runCurrent() // Android has already read the server's ETag; PUT is in flight.
        fakeApi.remoteNotes[0] = fakeApi.remoteNotes[0].copy(content = "Web text", etag = "web")
        gate.complete(Unit)
        job.join()
        assertFalse(succeeded)
        assertEquals(SyncStatus.DIRTY, fakeDao.notes[localId]?.syncStatus)
        assertEquals("Android text", NoteColorMetadata.split(fakeDao.notes[localId]!!.content).body)
        assertEquals("Web text", fakeApi.remoteNotes.single().content)
        assertTrue(repository.syncWithServer().isSuccess)
        assertEquals(2, fakeApi.remoteNotes.size)
        assertEquals("Web text", fakeApi.remoteNotes.single { it.id == 100L }.content)
        assertEquals("Android text", NoteColorMetadata.split(fakeApi.remoteNotes.single { it.id != 100L }.content!!).body)
    }

    @Test
    fun `read-only server note rejects a queued text edit and preserves local draft`() = runTest(testDispatcher) {
        fakeApi.remoteNotes.add(NoteDto(id = 100L, title = "Title", content = "Original", etag = "base", readonly = true))
        assertTrue(repository.syncWithServer().isSuccess)
        val localId = fakeDao.notes.values.single().id
        repository.saveEditorChanges(localId, null, "Offline text", null, null, null)
        assertTrue(repository.syncWithServer().isFailure)
        assertEquals("Original", fakeApi.remoteNotes.single().content)
        assertEquals("Offline text", NoteColorMetadata.split(fakeDao.notes[localId]!!.content).body)
        assertEquals(SyncStatus.DIRTY, fakeDao.notes[localId]?.syncStatus)
        assertTrue(fakeApi.writtenIds.isEmpty())
    }

    @Test
    fun `text edit merges concurrent color order and native favorite without a conflict copy`() = runTest(testDispatcher) {
        val body = NoteColorMetadata.create("Original", 10000L, "web")
        fakeApi.remoteNotes.add(NoteDto(id = 100L, title = "Title", content = body, etag = "base", modified = 10))
        assertTrue(repository.syncWithServer().isSuccess)
        val localId = fakeDao.notes.values.single().id
        repository.saveEditorChanges(localId, null, "Android text", null, null, null)
        val colored = NoteColorMetadata.withAccent(body, com.keepnc.data.settings.CardAccent.SKY)!!
        val placed = NoteColorMetadata.withPlacement(colored, false, com.keepnc.data.settings.BoardPlacement(false, 2, 20000L))!!
        fakeApi.remoteNotes[0] = fakeApi.remoteNotes[0].copy(content = placed, favorite = true, etag = "web")
        assertTrue(repository.syncWithServer().isSuccess)
        val saved = fakeApi.remoteNotes.single()
        assertTrue(saved.favorite)
        assertMetadata("Android text", "sky", saved.content)
        assertEquals(2, NoteColorMetadata.placement(saved.content!!, false)?.slot)
        assertEquals(1, fakeDao.notes.size)
    }

    @Test
    fun `failed conflict copy upload remains a local create and retry preserves both versions`() = runTest(testDispatcher) {
        fakeApi.remoteNotes.add(NoteDto(id = 100L, title = "Title", content = "Original", etag = "base"))
        assertTrue(repository.syncWithServer().isSuccess)
        val localId = fakeDao.notes.values.single().id
        repository.saveEditorChanges(localId, null, "Local", null, null, null)
        fakeApi.remoteNotes[0] = fakeApi.remoteNotes[0].copy(content = "Remote", etag = "new")
        fakeApi.failCreate = true
        assertTrue(repository.syncWithServer().isFailure)
        val queued = fakeDao.notes[localId]!!
        assertNull(queued.serverId)
        assertEquals("Local", NoteColorMetadata.split(queued.content).body)
        assertEquals("Remote", fakeApi.remoteNotes.single().content)
        fakeApi.failCreate = false
        assertTrue(repository.syncWithServer().isSuccess)
        assertEquals(2, fakeApi.remoteNotes.size)
    }

    @Test
    fun `failed full PUT and DELETE report failure without dropping pending changes`() = runTest(testDispatcher) {
        fakeApi.remoteNotes.add(NoteDto(id = 100L, title = "Title", content = "Original", etag = "base"))
        fakeApi.remoteNotes.add(NoteDto(id = 101L, title = "Delete", content = "Other", etag = "base"))
        assertTrue(repository.syncWithServer().isSuccess)
        val edited = fakeDao.notes.values.single { it.serverId == 100L }
        val deleted = fakeDao.notes.values.single { it.serverId == 101L }
        repository.saveEditorChanges(edited.id, null, "Local", null, null, null)
        repository.deleteNote(deleted.id)
        fakeApi.failUpdate = true
        fakeApi.failDelete = true
        assertTrue(repository.syncWithServer().isFailure)
        assertEquals(SyncStatus.DIRTY, fakeDao.notes[edited.id]?.syncStatus)
        assertEquals(SyncStatus.PENDING_DELETE, fakeDao.notes[deleted.id]?.syncStatus)
        fakeApi.failUpdate = false
        fakeApi.failDelete = false
        assertTrue(repository.syncWithServer().isSuccess)
        assertEquals("Local", NoteColorMetadata.split(fakeApi.remoteNotes.single().content!!).body)
    }

    @Test
    fun `server response which loses text is not marked synced`() = runTest(testDispatcher) {
        fakeApi.remoteNotes.add(NoteDto(id = 100L, title = "Title", content = "Original", etag = "base"))
        assertTrue(repository.syncWithServer().isSuccess)
        val id = fakeDao.notes.values.single().id
        repository.saveEditorChanges(id, null, "Local", null, null, null)
        fakeApi.truncateResponse = true
        assertTrue(repository.syncWithServer().isFailure)
        assertEquals("Local", NoteColorMetadata.split(fakeDao.notes[id]!!.content).body)
        assertEquals(SyncStatus.DIRTY, fakeDao.notes[id]?.syncStatus)
    }

    @Test
    fun `cancelled sync propagates cancellation and resets busy status`() = runTest(testDispatcher) {
        fakeApi.firstGetNotesGate = CompletableDeferred()
        val job = launch { repository.syncWithServer() }
        runCurrent()
        assertTrue(repository.isSyncing.value)
        job.cancel()
        job.join()
        assertFalse(repository.isSyncing.value)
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
        override suspend fun deleteSyncedByIds(ids: List<Long>) {
            for (id in ids) if (notes[id]?.syncStatus == SyncStatus.SYNCED) notes.remove(id)
        }
        override suspend fun getNotesByServerId(serverId: Long): List<NoteEntity> = notes.values.filter { it.serverId == serverId }
        override suspend fun getNoteByServerId(serverId: Long): NoteEntity? = notes.values.find { it.serverId == serverId }
        override suspend fun getNoteById(id: Long): NoteEntity? = notes[id]
        override suspend fun getDirtyNotes(): List<NoteEntity> = notes.values.filter { it.syncStatus == SyncStatus.DIRTY || it.syncStatus.metadataDirty }
        override suspend fun getPendingDeleteNotes(): List<NoteEntity> = notes.values.filter { it.syncStatus == SyncStatus.PENDING_DELETE }
        override suspend fun insert(note: NoteEntity): Long {
            val newId = (notes.keys.maxOrNull() ?: 0L) + 1L
            val created = note.copy(id = newId)
            notes[newId] = created
            return newId
        }
        override suspend fun updateAll(notes: List<NoteEntity>) { notes.forEach { update(it) } }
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
        var rejectColorUpdate = false
        var failCreate = false
        var failUpdate = false
        var failDelete = false
        var truncateResponse = false
        var getNotesCalls = 0
        var getIndexCalls = 0
        val downloadedIds = mutableListOf<Long>()
        val writtenIds = mutableListOf<Long>()
        var failDownloadId: Long? = null
        var downloadGate: CompletableDeferred<Unit>? = null
        var getSettingsCalls = 0
        var settingsResponse = NotesSettingsDto(notesPath = "Notes")
        var settingsError: Throwable? = null
        var firstGetNotesGate: CompletableDeferred<Unit>? = null
        var createNoteGate: CompletableDeferred<Unit>? = null
        var updateNoteGate: CompletableDeferred<Unit>? = null

        override suspend fun getNotes(): List<NoteDto> {
            getNotesCalls++
            val gate = firstGetNotesGate
            if (gate != null && getNotesCalls == 1) {
                gate.await()
            }
            return remoteNotes.toList()
        }
        override suspend fun getNoteIndex(): List<NoteSummaryDto> {
            getIndexCalls++
            return remoteNotes.map {
                NoteSummaryDto(it.id, it.etag, it.modified, it.title, it.category, it.favorite, it.readonly, it.created)
            }
        }
        override suspend fun getNote(id: Long): NoteDto {
            downloadedIds.add(id)
            downloadGate?.await()
            check(failDownloadId != id) { "Download failed" }
            return remoteNotes.first { it.id == id }
        }
        var nextFileCreation: Long? = null
        override suspend fun createNote(note: NoteCreateRequest): NoteDto {
            createNoteGate?.await()
            check(!failCreate) { "Create failed" }
            val id = maxOf(999L, (remoteNotes.maxOfOrNull { it.id } ?: 0L) + 1L)
            val created = NoteDto(id = id, title = note.title, content = note.content, category = note.category, favorite = note.favorite, etag = "etag-new", modified = note.modified ?: 100L, created = nextFileCreation)
            remoteNotes.add(created)
            return created
        }
        override suspend fun updateNote(id: Long, note: NoteUpdateRequest, etag: String?): NoteDto {
            updateNoteGate?.await()
            check(!failUpdate) { "Update failed" }
            val current = remoteNotes.first { it.id == id }
            if (current.etag?.let { '"' + it + '"' } != etag) {
                throw retrofit2.HttpException(retrofit2.Response.error<NoteDto>(
                    412, okhttp3.ResponseBody.create(null, "Precondition failed")
                ))
            }
            writtenIds.add(id)
            val updated = current.copy(title = note.title, content = note.content, category = note.category, favorite = note.favorite, etag = "etag-2", modified = note.modified ?: 20L)
            remoteNotes[remoteNotes.indexOf(current)] = updated
            return if (truncateResponse) updated.copy(content = "Truncated") else updated
        }
        override suspend fun updateNoteContent(id: Long, etag: String, note: com.keepnc.data.remote.dto.NoteContentUpdateRequest): NoteDto {
            val current = remoteNotes.first { it.id == id }
            check(!rejectColorUpdate && current.etag?.let { '"' + it + '"' } == etag)
            writtenIds.add(id)
            val updated = current.copy(content = note.content, favorite = note.favorite ?: current.favorite,
                etag = "etag-color", modified = note.modified ?: current.modified + 1)
            remoteNotes[remoteNotes.indexOf(current)] = updated
            return updated
        }
        override suspend fun deleteNote(id: Long) {
            check(!failDelete) { "Delete failed" }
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
