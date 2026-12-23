package com.keepnc.ui.editor

import com.keepnc.data.auth.TokenStorage
import com.keepnc.data.local.DraftStorage
import com.keepnc.data.local.NoteDao
import com.keepnc.data.local.NoteDraft
import com.keepnc.data.local.NoteEntity
import com.keepnc.data.local.SyncStatus
import com.keepnc.data.remote.NotesApi
import com.keepnc.data.remote.dto.NoteCreateRequest
import com.keepnc.data.remote.dto.NoteDto
import com.keepnc.data.remote.dto.NoteSummaryDto
import com.keepnc.data.remote.dto.NotesSettingsDto
import com.keepnc.data.remote.dto.NoteUpdateRequest
import com.keepnc.data.repository.textRevision
import com.keepnc.data.repository.NotesRepository
import com.keepnc.data.settings.SettingsStorage
import com.keepnc.data.settings.CardAccent
import com.keepnc.data.settings.NoteColorMetadata
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.lang.reflect.Proxy

@OptIn(ExperimentalCoroutinesApi::class)
class EditorViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var fakeDao: FakeNoteDao
    private lateinit var fakeApi: FakeNotesApi
    private lateinit var fakeDraftStorage: FakeDraftStorage
    private lateinit var repository: NotesRepository
    private lateinit var viewModel: EditorViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        fakeDao = FakeNoteDao()
        fakeApi = FakeNotesApi()
        fakeDraftStorage = FakeDraftStorage()

        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafeField = unsafeClass.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafe = unsafeField.get(null)
        val allocateMethod = unsafeClass.getMethod("allocateInstance", Class::class.java)
        val dummyTokenStorage = allocateMethod.invoke(unsafe, TokenStorage::class.java) as TokenStorage

        repository = NotesRepository(fakeDao, fakeApi, dummyTokenStorage).apply {
            ioDispatcher = testDispatcher
        }
        viewModel = EditorViewModel(repository, fakeDraftStorage)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `editor stages color until exit and commits it without touching text or modification date`() = runTest {
        val note = NoteEntity(id = 1L, serverId = 101L, title = "Title",
            content = NoteColorMetadata.create("Original", 10000L, "web", CardAccent.SAGE),
            category = "Work", favorite = true, modified = 10L, syncStatus = SyncStatus.SYNCED)
        fakeDao.notes[note.id] = note
        viewModel.loadNote(note.id)
        advanceUntilIdle()
        assertTrue(viewModel.setAccent(CardAccent.SKY))
        viewModel.saveDraft("Title", "Original", "Work", true)
        assertEquals(note, fakeDao.notes[note.id])
        assertTrue(viewModel.hasChanges(note.title, "Original", note.category, note.favorite))
        val reopened = EditorViewModel(repository, fakeDraftStorage)
        reopened.loadNote(note.id)
        advanceUntilIdle()
        assertEquals(CardAccent.SKY, reopened.accent)
        assertTrue(reopened.hasRestoredDraft.value)
        reopened.saveNote("Title", "Original", "Work", true)
        advanceUntilIdle()
        val saved = fakeDao.notes[note.id]!!
        assertEquals(CardAccent.SKY, NoteColorMetadata.accent(saved.content))
        assertEquals("Original", NoteColorMetadata.split(saved.content).body)
        assertEquals(note.modified, saved.modified)
        assertEquals(note.title, saved.title)
        assertEquals(note.category, saved.category)
        assertEquals(note.favorite, saved.favorite)
        assertEquals(SyncStatus.COLOR_DIRTY, saved.syncStatus)
        assertFalse(fakeDraftStorage.hasDraft(note.id))
        assertEquals(EditorUiState.Saved, reopened.uiState.value)
    }

    @Test
    fun `new note can choose a color before saving and restore it from a draft`() = runTest {
        viewModel.loadNote(null)
        assertTrue(viewModel.setAccent(CardAccent.ROSE))
        assertTrue(fakeDao.notes.isEmpty())
        viewModel.saveDraft("Title", "New text", "", false)
        val reopened = EditorViewModel(repository, fakeDraftStorage)
        reopened.loadNote(null)
        assertEquals(CardAccent.ROSE, reopened.accent)
        reopened.saveNote("Title", "New text", "", false)
        advanceUntilIdle()
        val created = fakeDao.notes.values.single()
        assertEquals(CardAccent.ROSE, NoteColorMetadata.accent(created.content))
        assertEquals("New text", NoteColorMetadata.split(created.content).body)
        assertEquals("android", NoteColorMetadata.split(created.content).metadata?.createdBy)
    }

    @Test
    fun `editor refuses color change on an unsupported metadata header`() = runTest {
        val body = "<!-- ncnotes:metadata v99\nfuture=value\n-->\n\nText"
        val note = NoteEntity(id = 1L, serverId = 101L, title = "Title", content = body,
            syncStatus = SyncStatus.SYNCED)
        fakeDao.notes[note.id] = note
        viewModel.loadNote(note.id)
        advanceUntilIdle()
        assertFalse(viewModel.setAccent(CardAccent.SAGE))
        assertEquals(body, fakeDao.notes[note.id]?.content)
        assertEquals(CardAccent.DEFAULT, viewModel.accent)
    }

    @Test
    fun `when first line matches title, it is hidden without a database write`() = runTest {
        val note = NoteEntity(
            id = 1L,
            serverId = 101L,
            title = "My Shopping List",
            content = "My Shopping List\n- [ ] Milk\n- [ ] Bread",
            category = "Groceries",
            favorite = true,
            syncStatus = SyncStatus.SYNCED
        )
        fakeDao.notes[1L] = note

        viewModel.loadNote(1L)
        advanceUntilIdle()

        // Title and stripped content in ViewModel
        assertEquals("My Shopping List", viewModel.title.value)
        assertEquals("- [ ] Milk\n- [ ] Bread", viewModel.content.value)
        assertEquals("Groceries", viewModel.category.value)
        assertTrue(viewModel.isFavorite.value)

        // Opening a note must never rewrite it.
        assertEquals(note, fakeDao.notes[1L])

        // hasChanges should be false because no user edits have been made
        assertFalse(
            viewModel.hasChanges(
                currentTitle = viewModel.title.value,
                currentContent = viewModel.content.value,
                currentCategory = viewModel.category.value,
                currentFavorite = viewModel.isFavorite.value
            )
        )
    }

    @Test
    fun `when single line note matches title, body is hidden without saving`() = runTest {
        val note = NoteEntity(
            id = 2L,
            serverId = 102L,
            title = "Quick Note",
            content = "Quick Note",
            category = "",
            favorite = false,
            syncStatus = SyncStatus.SYNCED
        )
        fakeDao.notes[2L] = note

        viewModel.loadNote(2L)
        advanceUntilIdle()

        assertEquals("Quick Note", viewModel.title.value)
        assertEquals("", viewModel.content.value)

        assertEquals(note, fakeDao.notes[2L])

        assertFalse(
            viewModel.hasChanges(
                currentTitle = viewModel.title.value,
                currentContent = viewModel.content.value,
                currentCategory = viewModel.category.value,
                currentFavorite = viewModel.isFavorite.value
            )
        )
    }

    @Test
    fun `when first line does not match title, content is kept unchanged`() = runTest {
        val note = NoteEntity(
            id = 3L,
            serverId = 103L,
            title = "Different Title",
            content = "First line is different\nSecond line",
            category = "Work",
            favorite = false,
            syncStatus = SyncStatus.SYNCED
        )
        fakeDao.notes[3L] = note

        var updateCalled = false
        fakeDao.onUpdate = { updateCalled = true }

        viewModel.loadNote(3L)
        advanceUntilIdle()

        assertEquals("Different Title", viewModel.title.value)
        assertEquals("First line is different\nSecond line", viewModel.content.value)
        assertFalse("Repository update should not be called when content did not match title", updateCalled)
    }

    @Test
    fun `when title is blank, first line is not stripped`() = runTest {
        val note = NoteEntity(
            id = 4L,
            serverId = 104L,
            title = "",
            content = "First line\nSecond line",
            category = "",
            favorite = false,
            syncStatus = SyncStatus.SYNCED
        )
        fakeDao.notes[4L] = note

        var updateCalled = false
        fakeDao.onUpdate = { updateCalled = true }

        viewModel.loadNote(4L)
        advanceUntilIdle()

        assertEquals("", viewModel.title.value)
        assertEquals("First line\nSecond line", viewModel.content.value)
        assertFalse(updateCalled)
    }

    @Test
    fun `formatChecklistStrikethrough fixes unclosed tildes on checked task`() {
        val input = "- [x] ~~Попробовать"
        val formatted = com.keepnc.ui.MarkwonFactory.formatChecklistStrikethrough(input)
        assertEquals("- [x] ~~Попробовать~~", formatted)
    }

    @Test
    fun `formatChecklistStrikethrough wraps checked item without tildes`() {
        val input = "- [x] Помыть обувь"
        val formatted = com.keepnc.ui.MarkwonFactory.formatChecklistStrikethrough(input)
        assertEquals("- [x] ~~Помыть обувь~~", formatted)
    }

    @Test
    fun `formatChecklistStrikethrough preserves already formatted checked item`() {
        val input = "- [x] ~~Убрать куртки~~"
        val formatted = com.keepnc.ui.MarkwonFactory.formatChecklistStrikethrough(input)
        assertEquals("- [x] ~~Убрать куртки~~", formatted)
    }

    @Test
    fun `formatChecklistStrikethrough does not alter unchecked items`() {
        val input = "- [ ] Сделать отрезной станок?)"
        val formatted = com.keepnc.ui.MarkwonFactory.formatChecklistStrikethrough(input)
        assertEquals("- [ ] Сделать отрезной станок?)", formatted)
    }

    @Test
    fun `note excerpt takes up to 10 full lines and does not cut at 200 chars`() {
        val noteContent = (1..15).joinToString("\n") { i -> "- [ ] Task number $i with plenty of long text" }
        val note = NoteEntity(title = "My Note", content = noteContent)

        val lines = note.excerpt.lines()
        assertEquals(10, lines.size)
        assertEquals("- [ ] Task number 1 with plenty of long text", lines.first())
        assertEquals("- [ ] Task number 10 with plenty of long text", lines.last())
    }

    @Test
    fun `note excerpt strips duplicate title if first line matches title`() {
        val noteContent = "My Note\n- [ ] Task 1\n- [ ] Task 2"
        val note = NoteEntity(title = "My Note", content = noteContent)

        assertEquals("- [ ] Task 1\n- [ ] Task 2", note.excerpt)
    }

    @Test
    fun `card preview reports source truncation only when content is omitted`() {
        val tenLines = (1..10).joinToString("\n") { "Line $it" }
        val exact = NoteEntity(title = "Title", content = "Title\n$tenLines")
        assertFalse(exact.cardPreview().truncated)
        assertEquals(tenLines, exact.cardPreview().text)
        val eleven = exact.copy(content = "Title\n$tenLines\nLine 11")
        assertTrue(eleven.cardPreview().truncated)
        assertEquals(tenLines, eleven.cardPreview().text)
        val huge = exact.copy(content = "a".repeat(999) + "😀" + "b")
        assertTrue(huge.cardPreview().truncated)
        assertEquals("a".repeat(999), huge.cardPreview().text)
        assertFalse(NoteEntity(content = "a".repeat(1000)).cardPreview().truncated)
        assertFalse(NoteEntity(title = "Title", content = "Title").cardPreview().truncated)
    }

    @Test
    fun `editor uses native creation time and does not invent a date for a new note`() = runTest {
        val n = NoteEntity(id = 5L, serverId = 105L, title = "Old note",
            created = 1704153600L, modified = 1790000000L, syncStatus = SyncStatus.SYNCED)
        fakeDao.notes[n.id] = n
        viewModel.loadNote(n.id)
        advanceUntilIdle()
        assertEquals(1704153600000L, viewModel.creationTime)
        viewModel.loadNote(null)
        advanceUntilIdle()
        assertNull(viewModel.creationTime)
    }

    @Test
    fun `when draft exists for note, draft content is restored and hasRestoredDraft is true`() = runTest {
        val note = NoteEntity(
            id = 5L,
            serverId = 105L,
            title = "Original Title",
            content = "Original Content",
            syncStatus = SyncStatus.SYNCED
        )
        fakeDao.notes[5L] = note
        fakeDraftStorage.saveDraft(
            5L,
            NoteDraft(
                title = "Draft Title",
                content = "Draft Content (Unsaved)",
                category = "Work",
                isFavorite = true
            )
        )

        viewModel.loadNote(5L)
        advanceUntilIdle()

        assertEquals("Draft Title", viewModel.title.value)
        assertEquals("Draft Content (Unsaved)", viewModel.content.value)
        assertEquals("Work", viewModel.category.value)
        assertTrue(viewModel.isFavorite.value)
        assertTrue(viewModel.hasRestoredDraft.value)

        // hasChanges should be true because current fields differ from Room note
        assertTrue(
            viewModel.hasChanges(
                currentTitle = "Draft Title",
                currentContent = "Draft Content (Unsaved)",
                currentCategory = "Work",
                currentFavorite = true
            )
        )
    }

    @Test
    fun `discardDraft reverts fields back to initial Room state and clears draft`() = runTest {
        val note = NoteEntity(
            id = 5L,
            title = "Original Title",
            content = "Original Content"
        )
        fakeDao.notes[5L] = note
        fakeDraftStorage.saveDraft(
            5L,
            NoteDraft(
                title = "Draft Title",
                content = "Draft Content",
                category = "",
                isFavorite = false
            )
        )

        viewModel.loadNote(5L)
        advanceUntilIdle()

        viewModel.discardDraft()

        assertEquals("Original Title", viewModel.title.value)
        assertEquals("Original Content", viewModel.content.value)
        assertFalse(viewModel.hasRestoredDraft.value)
        assertFalse(fakeDraftStorage.hasDraft(5L))
    }

    @Test
    fun `undo restores title text category favorite color and checklist without any note write`() = runTest {
        val note = NoteEntity(id = 5L, title = "Original", content = NoteColorMetadata.create(
            "- [ ] One\n- [x] Two", 10000, "android", CardAccent.SAGE), category = "Work", favorite = false)
        fakeDao.notes[note.id] = note
        viewModel.loadNote(note.id)
        advanceUntilIdle()
        assertTrue(viewModel.setAccent(CardAccent.ROSE))
        viewModel.setCategory("Ideas")
        viewModel.toggleFavorite()
        viewModel.saveDraft("Changed", "- [x] One\n- [ ] New", "Ideas", true)
        assertEquals(note, fakeDao.notes[note.id])
        assertTrue(fakeDraftStorage.hasDraft(note.id))
        viewModel.discardDraft()
        assertEquals("Original", viewModel.title.value)
        assertEquals("- [ ] One\n- [x] Two", viewModel.content.value)
        assertEquals("Work", viewModel.category.value)
        assertFalse(viewModel.isFavorite.value)
        assertEquals(CardAccent.SAGE, viewModel.accent)
        assertFalse(fakeDraftStorage.hasDraft(note.id))
        viewModel.saveNote("Original", "- [ ] One\n- [x] Two", "Work", false)
        advanceUntilIdle()
        assertEquals(note, fakeDao.notes[note.id])
        assertEquals(EditorUiState.Saved, viewModel.uiState.value)
    }

    @Test
    fun `saveNote clears draft and transitions to Saved state`() = runTest {
        val note = NoteEntity(id = 5L, title = "Title", content = "Content")
        fakeDao.notes[5L] = note
        fakeDraftStorage.saveDraft(
            5L,
            NoteDraft(title = "Draft", content = "Draft", category = "", isFavorite = false)
        )

        viewModel.loadNote(5L)
        advanceUntilIdle()

        viewModel.saveNote(
            titleText = "Saved Title",
            contentText = "Saved Content",
            categoryText = "",
            favorite = false
        )
        advanceUntilIdle()

        assertFalse(fakeDraftStorage.hasDraft(5L))
        assertEquals(EditorUiState.Saved, viewModel.uiState.value)
    }

    @Test
    fun `deleteNote clears draft and transitions to Saved state`() = runTest {
        val note = NoteEntity(id = 5L, title = "Title", content = "Content")
        fakeDao.notes[5L] = note
        fakeDraftStorage.saveDraft(
            5L,
            NoteDraft(title = "Draft", content = "Draft", category = "", isFavorite = false)
        )

        viewModel.loadNote(5L)
        advanceUntilIdle()

        viewModel.deleteNote()
        advanceUntilIdle()

        assertFalse(fakeDraftStorage.hasDraft(5L))
        assertEquals(EditorUiState.Saved, viewModel.uiState.value)
    }

    @Test
    fun `saveNote transitions to Saved immediately without waiting for network sync`() = runTest(testDispatcher) {
        val note = NoteEntity(
            id = 5L,
            serverId = 105L,
            title = "Title",
            content = "Content",
            etag = "base",
            syncStatus = SyncStatus.SYNCED
        )
        fakeDao.notes[5L] = note
        fakeApi.serverNote = NoteDto(id = 105L, title = "Title", content = "Content", etag = "base")

        viewModel.loadNote(5L)
        advanceUntilIdle()

        val gate = CompletableDeferred<Unit>()
        fakeApi.syncGate = gate

        viewModel.saveNote(
            titleText = "Updated Title",
            contentText = "Updated Content",
            categoryText = "Work",
            favorite = true
        )
        runCurrent()

        // Editor must finish and emit Saved immediately before network sync completes
        assertEquals(EditorUiState.Saved, viewModel.uiState.value)
        assertFalse(gate.isCompleted)
        val localNote = fakeDao.notes[5L]!!
        assertEquals("Updated Title", localNote.title)
        assertEquals(SyncStatus.DIRTY, localNote.syncStatus)

        // Complete network sync and verify background sync finishes cleanly
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(SyncStatus.SYNCED, fakeDao.notes[5L]?.syncStatus)
    }

    @Test
    fun `deleteNote transitions to Saved immediately without waiting for network sync`() = runTest(testDispatcher) {
        val note = NoteEntity(
            id = 6L,
            serverId = 106L,
            title = "Title",
            content = "Content",
            syncStatus = SyncStatus.SYNCED
        )
        fakeDao.notes[6L] = note

        viewModel.loadNote(6L)
        advanceUntilIdle()

        val gate = CompletableDeferred<Unit>()
        fakeApi.syncGate = gate

        viewModel.deleteNote()
        runCurrent()

        // Editor must finish immediately while remote DELETE is still pending
        assertEquals(EditorUiState.Saved, viewModel.uiState.value)
        assertFalse(gate.isCompleted)
        assertEquals(SyncStatus.PENDING_DELETE, fakeDao.notes[6L]?.syncStatus)

        gate.complete(Unit)
        advanceUntilIdle()

        assertFalse(fakeDao.notes.containsKey(6L))
    }

    @Test
    fun `repeated exit while saving creates only one new note`() = runTest(testDispatcher) {
        viewModel.loadNote(null)
        val insertGate = CompletableDeferred<Unit>()
        fakeDao.insertGate = insertGate
        assertTrue(viewModel.setAccent(CardAccent.SKY))
        viewModel.saveDraft("List", "- [ ] Item 1", "", false)
        assertTrue(fakeDao.notes.isEmpty())
        viewModel.saveNote("List", "- [ ] Item 1\n- [ ] Item 2", "Work", true)
        runCurrent()
        viewModel.saveNote("Duplicate", "Duplicate", "", false)
        runCurrent()
        insertGate.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, fakeDao.notes.size)
        val savedNote = fakeDao.notes.values.single()
        assertEquals("- [ ] Item 1\n- [ ] Item 2", NoteColorMetadata.split(savedNote.content).body)
        assertEquals("Work", savedNote.category)
        assertTrue(savedNote.favorite)
        assertEquals(CardAccent.SKY, NoteColorMetadata.accent(savedNote.content))
        assertEquals(EditorUiState.Saved, viewModel.uiState.value)
    }

    @Test
    fun `saveNote updates baseline snapshot so hasChanges returns false and discardDraft leaves no draft on reopen`() = runTest(testDispatcher) {
        val note = NoteEntity(
            id = 7L,
            serverId = 107L,
            title = "Initial",
            content = "- [ ] One",
            category = "",
            favorite = false,
            syncStatus = SyncStatus.SYNCED
        )
        fakeDao.notes[7L] = note

        viewModel.loadNote(7L)
        advanceUntilIdle()

        viewModel.saveDraft("Initial", "- [ ] One\n- [ ] Two", "", false)
        assertTrue(fakeDraftStorage.hasDraft(7L))

        viewModel.discardDraft()
        assertFalse(fakeDraftStorage.hasDraft(7L))

        val reopened = EditorViewModel(repository, fakeDraftStorage)
        reopened.loadNote(7L)
        advanceUntilIdle()
        assertFalse(reopened.hasRestoredDraft.value)
        assertEquals("- [ ] One", reopened.content.value)

        reopened.saveNote("Updated", "- [ ] One\n- [ ] Two", "List", true)
        advanceUntilIdle()
        assertFalse(reopened.hasChanges("Updated", "- [ ] One\n- [ ] Two", "List", true))
    }

    @Test
    fun `hasChanges returns false when only line endings differ (CRLF vs LF)`() = runTest {
        val note = NoteEntity(
            id = 8L,
            serverId = 108L,
            title = "Windows Note",
            content = "Line 1\r\nLine 2\r\n- [ ] Task",
            category = "Work",
            favorite = false,
            syncStatus = SyncStatus.SYNCED
        )
        fakeDao.notes[8L] = note

        viewModel.loadNote(8L)
        advanceUntilIdle()

        assertFalse(
            viewModel.hasChanges(
                currentTitle = "Windows Note",
                currentContent = "Line 1\nLine 2\n- [ ] Task",
                currentCategory = "Work",
                currentFavorite = false
            )
        )
    }

    @Test
    fun `hasChanges returns false after syncBaselineContent for normalized checklist and true on real edit`() = runTest {
        val note = NoteEntity(
            id = 9L,
            serverId = 109L,
            title = "Shopping",
            content = "* [ ] Milk\r\n- [x] Bread\r\n- [ ] ",
            category = "",
            favorite = false,
            syncStatus = SyncStatus.SYNCED
        )
        fakeDao.notes[9L] = note

        viewModel.loadNote(9L)
        advanceUntilIdle()

        val serializedInitial = "- [ ] Milk\n- [x] ~~Bread~~"
        viewModel.syncBaselineContent(serializedInitial)

        assertFalse(
            viewModel.hasChanges(
                currentTitle = "Shopping",
                currentContent = serializedInitial,
                currentCategory = "",
                currentFavorite = false
            )
        )

        val edited = "- [x] ~~Milk~~\n- [x] ~~Bread~~"
        assertTrue(
            viewModel.hasChanges(
                currentTitle = "Shopping",
                currentContent = edited,
                currentCategory = "",
                currentFavorite = false
            )
        )

        assertFalse(
            viewModel.hasChanges(
                currentTitle = "Shopping",
                currentContent = serializedInitial,
                currentCategory = "",
                currentFavorite = false
            )
        )
    }

    @Test
    fun `loadNote ignores and clears stale draft that differs only by CRLF line endings`() = runTest {
        val note = NoteEntity(
            id = 10L,
            serverId = 110L,
            title = "Line Endings",
            content = "A\r\nB",
            category = "",
            favorite = false,
            syncStatus = SyncStatus.SYNCED
        )
        fakeDao.notes[10L] = note
        fakeDraftStorage.saveDraft(
            10L,
            NoteDraft(
                title = "Line Endings",
                content = "A\nB",
                category = "",
                isFavorite = false
            )
        )

        viewModel.loadNote(10L)
        advanceUntilIdle()

        assertFalse(viewModel.hasRestoredDraft.value)
        assertFalse(fakeDraftStorage.hasDraft(10L))
        assertFalse(
            viewModel.hasChanges(
                currentTitle = "Line Endings",
                currentContent = "A\nB",
                currentCategory = "",
                currentFavorite = false
            )
        )
    }

    @Test
    fun `pause and rotation retain the opening baseline until exit`() = runTest(testDispatcher) {
        val note = NoteEntity(id = 11L, serverId = 111L, title = "Checklist",
            content = "* [ ] Task", syncStatus = SyncStatus.SYNCED)
        fakeDao.notes[note.id] = note
        viewModel.loadNote(note.id)
        advanceUntilIdle()
        viewModel.syncBaselineContent("- [ ] Task")
        viewModel.saveDraft("Checklist", "- [x] Task", "", false)
        viewModel.loadNote(note.id) // onViewCreated after rotation
        advanceUntilIdle()
        assertEquals(note, fakeDao.notes[note.id])
        assertTrue(viewModel.hasChanges("Checklist", "- [x] Task", "", false))
        viewModel.discardDraft()
        assertEquals("* [ ] Task", viewModel.content.value)
        assertFalse(viewModel.hasChanges("Checklist", "- [ ] Task", "", false))
    }

    @Test
    fun `save failure retains draft and allows retry or undo`() = runTest(testDispatcher) {
        val note = NoteEntity(id = 4L, title = "Original title", content = "Original body", syncStatus = SyncStatus.SYNCED)
        fakeDao.notes[note.id] = note
        viewModel.loadNote(note.id)
        advanceUntilIdle()
        fakeDao.failUpdate = true
        viewModel.saveNote("New", "New", "", false)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value is EditorUiState.Error)
        assertEquals("New", fakeDraftStorage.getDraft(note.id)?.content)
        assertEquals(note, fakeDao.notes[note.id])
        viewModel.resumeEditing()
        viewModel.discardDraft()
        assertFalse(fakeDraftStorage.hasDraft(note.id))
        assertEquals("Original body", viewModel.content.value)
        assertEquals(EditorUiState.Editing, viewModel.uiState.value)
    }

    @Test
    fun `undo of a new note and exit creates no empty file`() = runTest {
        viewModel.loadNote(null)
        viewModel.setAccent(CardAccent.ROSE)
        viewModel.saveDraft("Draft", "Text", "Work", true)
        viewModel.discardDraft()
        viewModel.saveNote("", "", "", false)
        advanceUntilIdle()
        assertTrue(fakeDao.notes.isEmpty())
        assertFalse(fakeDraftStorage.hasDraft(null))
        assertEquals(EditorUiState.Saved, viewModel.uiState.value)
    }

    @Test
    fun `saving only color and favorite uses latest remote body in local cache`() = runTest {
        val note = NoteEntity(id = 8L, serverId = 108L, title = "Original",
            content = NoteColorMetadata.create("Body", 10000, "web", CardAccent.SAGE),
            modified = 10, syncStatus = SyncStatus.SYNCED)
        fakeDao.notes[note.id] = note
        viewModel.loadNote(note.id)
        advanceUntilIdle()
        val newer = note.copy(content = NoteColorMetadata.preserveForEdit(note.content, "Remote edit", 20000), modified = 20)
        fakeDao.notes[note.id] = newer
        assertTrue(viewModel.setAccent(CardAccent.SKY))
        viewModel.saveNote("Original", "Body", "", true)
        advanceUntilIdle()
        val actual = fakeDao.notes[note.id]!!
        assertEquals("Remote edit", NoteColorMetadata.split(actual.content).body)
        assertEquals(CardAccent.SKY, NoteColorMetadata.accent(actual.content))
        assertTrue(actual.favorite)
        assertEquals(20L, actual.modified)
        assertTrue(actual.syncStatus.metadataDirty)
    }

    @Test
    fun `remote text refresh while editor is open saves a separate local conflict copy`() = runTest {
        val note = NoteEntity(id = 8L, serverId = 108L, title = "Original", content = "Opening text",
            etag = "old", syncStatus = SyncStatus.SYNCED)
        fakeDao.notes[note.id] = note
        viewModel.loadNote(note.id)
        advanceUntilIdle()
        fakeDao.notes[note.id] = note.copy(content = "Remote text", etag = "new")
        viewModel.saveNote("Original", "Android text", "", false)
        advanceUntilIdle()
        assertEquals(EditorUiState.Saved, viewModel.uiState.value)
        assertEquals("Remote text", fakeDao.notes[note.id]?.content)
        val copy = fakeDao.notes.values.single { it.id != note.id }
        assertEquals("Original (conflict copy)", copy.title)
        assertEquals("Android text", NoteColorMetadata.split(copy.content).body)
    }

    @Test
    fun `recovered draft from an earlier revision cannot overwrite refreshed text`() = runTest {
        val note = NoteEntity(id = 8L, serverId = 108L, title = "Original", content = "Opening text",
            etag = "old", syncStatus = SyncStatus.SYNCED)
        fakeDao.notes[note.id] = note
        viewModel.loadNote(note.id)
        advanceUntilIdle()
        viewModel.saveDraft("Original", "Draft text", "", false)
        fakeDao.notes[note.id] = note.copy(content = "Remote text", etag = "new")
        val reopened = EditorViewModel(repository, fakeDraftStorage)
        reopened.loadNote(note.id)
        advanceUntilIdle()
        reopened.saveNote("Original", "Draft text", "", false)
        advanceUntilIdle()
        assertEquals(EditorUiState.Saved, reopened.uiState.value)
        assertEquals("Remote text", fakeDao.notes[note.id]?.content)
        assertEquals("Draft text", NoteColorMetadata.split(fakeDao.notes.values.single { it.id != note.id }.content).body)
    }

    @Test
    fun `getShareInNextcloudUrl returns null for new or unsynced note and URL for synced note`() = runTest {
        val fakeTokenStorage = object : TokenStorage() {
            override fun getServerUrl(): String? = "https://cloud.example.com"
        }
        val settingsStorage = SettingsStorage().apply { setNotesPath("Notes") }
        val repoWithServer = NotesRepository(fakeDao, fakeApi, fakeTokenStorage, settingsStorage).apply {
            ioDispatcher = testDispatcher
        }
        val editorVm = EditorViewModel(repoWithServer, fakeDraftStorage)

        // New note (noteId == null)
        editorVm.loadNote(null)
        assertNull(editorVm.getShareInNextcloudUrl())

        // Unsynced note (serverId == null)
        fakeDao.notes[1L] = NoteEntity(id = 1L, serverId = null, title = "Draft", syncStatus = SyncStatus.DIRTY)
        editorVm.loadNote(1L)
        advanceUntilIdle()
        assertNull(editorVm.getShareInNextcloudUrl())

        // Synced note
        fakeDao.notes[2L] = NoteEntity(
            id = 2L,
            serverId = 77L,
            title = "Shared",
            category = "Team",
            syncStatus = SyncStatus.SYNCED
        )
        editorVm.loadNote(2L)
        advanceUntilIdle()
        assertEquals(
            "https://cloud.example.com/apps/files/files/77?dir=%2FNotes%2FTeam&editing=false&opendetails=true",
            editorVm.getShareInNextcloudUrl()
        )
    }

    @Test
    fun `duplicateCurrentNote saves unsaved edits on existing note, creates copy, and keeps editor on original`() = runTest(testDispatcher) {
        fakeDao.notes[1L] = NoteEntity(
            id = 1L,
            serverId = 101L,
            title = "Original",
            content = "Old text",
            category = "Personal",
            favorite = true,
            syncStatus = SyncStatus.SYNCED
        )
        fakeDraftStorage.saveDraft(
            1L,
            NoteDraft("Edited", "New text", "Work", isFavorite = true, baseRevision = fakeDao.notes[1L]!!.textRevision())
        )
        fakeApi.syncGate = CompletableDeferred()

        var emittedDuplicateId: Long? = null
        val collectJob = launch {
            viewModel.noteDuplicated.collect { emittedDuplicateId = it }
        }

        viewModel.loadNote(1L)
        advanceUntilIdle()
        assertTrue(viewModel.hasRestoredDraft.value)

        viewModel.duplicateCurrentNote(
            titleText = "Edited",
            contentText = "New text",
            categoryText = "Work",
            favorite = true,
            copySuffix = "copy",
            fallbackTitle = "Note (copy)"
        )
        runCurrent()

        // Original was saved and draft cleared
        val original = fakeDao.notes[1L]!!
        assertEquals("Edited", original.title)
        assertEquals("New text", NoteColorMetadata.split(original.content).body)
        assertEquals("Work", original.category)
        assertTrue(original.favorite)
        assertFalse(fakeDraftStorage.hasDraft(1L))
        assertFalse(viewModel.hasRestoredDraft.value)
        assertFalse(viewModel.hasChanges("Edited", "New text", "Work", true))

        // Duplicate created with suffix and favorite reset
        assertEquals(2, fakeDao.notes.size)
        val duplicateId = emittedDuplicateId
        assertTrue(duplicateId != null && duplicateId != 1L)
        val copy = fakeDao.notes[duplicateId]!!
        assertEquals("Edited (copy)", copy.title)
        assertEquals("New text", NoteColorMetadata.split(copy.content).body)
        assertEquals("Work", copy.category)
        assertFalse(copy.favorite)
        assertNull(copy.serverId)
        assertEquals(SyncStatus.DIRTY, copy.syncStatus)

        // Editor stays in Editing state on the original note
        assertEquals(EditorUiState.Editing, viewModel.uiState.value)

        // Further save updates original (id=1), not the copy
        viewModel.saveNote("Edited Again", "New text", "Work", true)
        runCurrent()
        assertEquals("Edited Again", fakeDao.notes[1L]!!.title)
        assertEquals("Edited (copy)", fakeDao.notes[duplicateId]!!.title)

        fakeApi.syncGate?.complete(Unit)
        advanceUntilIdle()
        collectJob.cancel()
    }

    @Test
    fun `duplicate with only a local color edit keeps concurrent server text as editor baseline`() = runTest(testDispatcher) {
        val original = NoteEntity(id = 1L, serverId = 101L, title = "Original", content = "Old text",
            etag = "old", syncStatus = SyncStatus.SYNCED)
        fakeDao.notes[1L] = original
        viewModel.loadNote(1L)
        advanceUntilIdle()
        fakeDao.notes[1L] = original.copy(content = "Remote text", etag = "remote")
        assertTrue(viewModel.setAccent(CardAccent.SKY))
        fakeApi.syncGate = CompletableDeferred()

        viewModel.duplicateCurrentNote("Original", "Old text", "", false, "copy", "Note (copy)")
        runCurrent()

        assertEquals("Remote text", viewModel.content.value)
        assertFalse(viewModel.hasChanges("Original", "Remote text", "", false))
        val copy = fakeDao.notes.values.single { it.id != 1L }
        assertEquals("Old text", NoteColorMetadata.split(copy.content).body)
        assertEquals(CardAccent.SKY, NoteColorMetadata.accent(copy.content))

        viewModel.saveNote("Original", "Remote text plus new edit", "", false)
        runCurrent()
        assertEquals("Remote text plus new edit", NoteColorMetadata.split(fakeDao.notes[1L]!!.content).body)
        fakeApi.syncGate?.complete(Unit)
        advanceUntilIdle()
    }

    @Test
    fun `duplicateCurrentNote on new note saves original first and creates duplicate`() = runTest(testDispatcher) {
        fakeApi.syncGate = CompletableDeferred()
        var emittedDuplicateId: Long? = null
        val collectJob = launch {
            viewModel.noteDuplicated.collect { emittedDuplicateId = it }
        }

        viewModel.loadNote(null)
        viewModel.duplicateCurrentNote(
            titleText = "",
            contentText = "Body only",
            categoryText = "Ideas",
            favorite = true,
            copySuffix = "copy",
            fallbackTitle = "Note (copy)"
        )
        runCurrent()

        assertEquals(2, fakeDao.notes.size)
        val duplicateId = emittedDuplicateId!!
        val original = fakeDao.notes.values.first { it.id != duplicateId }
        val copy = fakeDao.notes[duplicateId]!!

        assertEquals("", original.title)
        assertEquals("Body only", NoteColorMetadata.split(original.content).body)
        assertTrue(original.favorite)

        assertEquals("Note (copy)", copy.title)
        assertEquals("Body only", NoteColorMetadata.split(copy.content).body)
        assertEquals("Ideas", copy.category)
        assertFalse(copy.favorite)
        assertNull(copy.serverId)
        assertEquals(SyncStatus.DIRTY, copy.syncStatus)
        assertEquals(EditorUiState.Editing, viewModel.uiState.value)

        fakeApi.syncGate?.complete(Unit)
        advanceUntilIdle()
        collectJob.cancel()
    }

    @Test
    fun `duplicateCurrentNote ignores completely blank note`() = runTest(testDispatcher) {
        var emittedCount = 0
        val collectJob = launch {
            viewModel.noteDuplicated.collect { emittedCount++ }
        }

        viewModel.loadNote(null)
        viewModel.duplicateCurrentNote(
            titleText = "  ",
            contentText = "\n",
            categoryText = "Work",
            favorite = true,
            copySuffix = "copy",
            fallbackTitle = "Note (copy)"
        )
        advanceUntilIdle()

        assertTrue(fakeDao.notes.isEmpty())
        assertEquals(0, emittedCount)
        collectJob.cancel()
    }

    private class FakeDraftStorage : DraftStorage(null) {
        val drafts = mutableMapOf<String, NoteDraft>()

        override fun saveDraft(noteId: Long?, draft: NoteDraft) {
            val key = if (noteId == null || noteId == -1L) "draft_new_note" else "draft_$noteId"
            drafts[key] = draft
        }

        override fun getDraft(noteId: Long?): NoteDraft? {
            val key = if (noteId == null || noteId == -1L) "draft_new_note" else "draft_$noteId"
            return drafts[key]
        }

        override fun clearDraft(noteId: Long?) {
            val key = if (noteId == null || noteId == -1L) "draft_new_note" else "draft_$noteId"
            drafts.remove(key)
        }

        override fun hasDraft(noteId: Long?): Boolean {
            val key = if (noteId == null || noteId == -1L) "draft_new_note" else "draft_$noteId"
            return drafts.containsKey(key)
        }
    }

    private class FakeNoteDao : NoteDao {
        val notes = mutableMapOf<Long, NoteEntity>()
        var onUpdate: (() -> Unit)? = null
        var failUpdate = false
        var insertGate: CompletableDeferred<Unit>? = null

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
            insertGate?.await()
            val newId = (notes.keys.maxOrNull() ?: 0L) + 1L
            val created = note.copy(id = newId)
            notes[newId] = created
            return newId
        }
        override suspend fun updateAll(notes: List<NoteEntity>) { notes.forEach { update(it) } }
        override suspend fun update(note: NoteEntity) {
            check(!failUpdate) { "Disk full" }
            notes[note.id] = note
            onUpdate?.invoke()
        }
        override suspend fun delete(note: NoteEntity) { notes.remove(note.id) }
        override suspend fun deleteById(id: Long) { notes.remove(id) }
        override suspend fun deletePureLocalPendingDeletes() {}
        override suspend fun clearAll() { notes.clear() }
    }

    private class FakeNotesApi : NotesApi {
        var syncGate: CompletableDeferred<Unit>? = null
        var serverNote: NoteDto? = null

        override suspend fun getNotes(): List<NoteDto> {
            syncGate?.await()
            return emptyList()
        }
        override suspend fun getNoteIndex(): List<NoteSummaryDto> {
            syncGate?.await()
            return emptyList()
        }
        override suspend fun getNote(id: Long): NoteDto {
            syncGate?.await()
            return serverNote?.takeIf { it.id == id } ?: NoteDto(id = id, etag = "remote", content = "Remote text")
        }
        override suspend fun createNote(note: NoteCreateRequest): NoteDto {
            syncGate?.await()
            return NoteDto(id = 999L, title = note.title, content = note.content, category = note.category,
                favorite = note.favorite, etag = "created", modified = note.modified ?: 0L)
        }
        override suspend fun updateNote(id: Long, note: NoteUpdateRequest, etag: String?): NoteDto {
            syncGate?.await()
            return NoteDto(id = id, etag = "updated", title = note.title, content = note.content,
                category = note.category, favorite = note.favorite, modified = note.modified ?: 0L)
        }
        override suspend fun updateNoteContent(id: Long, etag: String, note: com.keepnc.data.remote.dto.NoteContentUpdateRequest): NoteDto =
            error("Color sync is not used in this test")
        override suspend fun deleteNote(id: Long) {
            syncGate?.await()
        }
        override suspend fun getSettings(): NotesSettingsDto = NotesSettingsDto(notesPath = "Notes")
    }
}
