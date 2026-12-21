package com.keepnc.ui.editor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.keepnc.data.local.DraftStorage
import com.keepnc.data.local.NoteDraft
import com.keepnc.data.repository.NotesRepository
import com.keepnc.data.settings.NoteColorMetadata
import com.keepnc.data.settings.CardAccent
import kotlinx.coroutines.CancellationException
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject

/**
 * ViewModel for the note editor.
 *
 * Holds the current note data as mutable state so it survives rotation.
 * The Fragment reads from these fields when setting up the UI.
 */
@HiltViewModel
class EditorViewModel @Inject constructor(
    private val repository: NotesRepository,
    private val draftStorage: DraftStorage = DraftStorage()
) : ViewModel() {

    private val _uiState = MutableStateFlow<EditorUiState>(EditorUiState.Loading)
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    // Holds the local DB id of the note being edited; null means new note
    private var noteId: Long? = null
    private val saveMutex = Mutex()

    // Initial snapshot of the note when loaded — used to detect unsaved changes
    private var initialTitle: String = ""
    private var initialContent: String = ""
    private var baselineContent: String = ""
    private var initialCategory: String = ""
    private var initialFavorite: Boolean = false

    // Mutable note fields — the Fragment reads these to populate its views
    val title = MutableStateFlow("")
    val content = MutableStateFlow("")
    val category = MutableStateFlow("")
    val isFavorite = MutableStateFlow(false)
    var accent: CardAccent = CardAccent.DEFAULT
        private set

    /** Emits true when a previously unsaved draft was restored on editor open. */
    val hasRestoredDraft = MutableStateFlow(false)

    private val _savedSnapshotVersion = MutableStateFlow(0)
    /** Increments whenever an in-place save updates the baseline snapshot. */
    val savedSnapshotVersion: StateFlow<Int> = _savedSnapshotVersion.asStateFlow()

    /** Live list of all distinct categories in the database. */
    val allCategories: StateFlow<List<String>> = repository.getCategories()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    /**
     * Call once from [EditorFragment.onViewCreated].
     * If [id] is null or -1, sets up a blank new note (or restores new note draft).
     * Otherwise, loads the existing note from Room (or restores unsaved draft for this note).
     */
    fun loadNote(id: Long?) {
        _uiState.value = EditorUiState.Loading

        if (id == null || id == -1L) {
            // New note
            noteId = null
            initialTitle = ""
            initialContent = ""
            baselineContent = ""
            initialCategory = ""
            initialFavorite = false
            accent = CardAccent.DEFAULT

            val draft = draftStorage.getDraft(null)
            if (draft != null && (draft.title.isNotBlank() || draft.content.isNotBlank())) {
                title.value = draft.title
                content.value = draft.content
                category.value = draft.category
                isFavorite.value = draft.isFavorite
                accent = CardAccent.fromKey(draft.accentKey)
                hasRestoredDraft.value = true
            } else {
                title.value = ""
                content.value = ""
                category.value = ""
                isFavorite.value = false
                hasRestoredDraft.value = false
            }
            _uiState.value = EditorUiState.Editing
            return
        }

        viewModelScope.launch {
            try {
                val note = repository.getNoteById(id)
                if (note != null) {
                    noteId = note.id
                    accent = NoteColorMetadata.accent(note.content)

                    val visibleContent = NoteColorMetadata.split(note.content).body
                    val titleTrimmed = note.title.trim()
                    val firstLine = visibleContent.substringBefore('\n').trim()
                    val shouldStripTitle = titleTrimmed.isNotBlank() && firstLine == titleTrimmed

                    val finalContent = if (shouldStripTitle) {
                        visibleContent.substringAfter('\n', missingDelimiterValue = "").trimStart('\r', '\n')
                    } else {
                        visibleContent
                    }

                    initialTitle = note.title
                    initialContent = finalContent
                    baselineContent = normalizeLineEndings(finalContent)
                    initialCategory = note.category
                    initialFavorite = note.favorite

                    val draft = draftStorage.getDraft(note.id)
                    val draftDiffers = draft != null && (
                        normalizeLineEndings(draft.title) != normalizeLineEndings(note.title) ||
                            normalizeLineEndings(draft.content) != normalizeLineEndings(finalContent) ||
                            draft.category != note.category ||
                            draft.isFavorite != note.favorite
                    )
                    if (draftDiffers) {
                        title.value = draft!!.title
                        content.value = draft.content
                        category.value = draft.category
                        isFavorite.value = draft.isFavorite
                        hasRestoredDraft.value = true
                    } else {
                        if (draft != null) {
                            draftStorage.clearDraft(note.id)
                        }
                        title.value = note.title
                        content.value = finalContent
                        category.value = note.category
                        isFavorite.value = note.favorite
                        hasRestoredDraft.value = false
                    }

                    if (shouldStripTitle && visibleContent == note.content) {
                        repository.updateNote(note.id, note.title, finalContent, note.category, note.favorite)
                        repository.triggerBackgroundSync()
                    }

                    _uiState.value = EditorUiState.Editing
                } else {
                    _uiState.value = EditorUiState.Error(messageRes = com.keepnc.R.string.editor_note_not_found)
                }
            } catch (e: Exception) {
                _uiState.value = EditorUiState.Error(message = e.message)
            }
        }
    }

    /**
     * Existing notes persist a metadata-only change immediately, independent of unsaved text.
     * A new note stores the chosen color when it is first created.
     */
    suspend fun setAccent(selected: CardAccent): Boolean = saveMutex.withLock {
        val id = noteId
        if (id == null) {
            accent = selected
            return@withLock true
        }
        try {
            if (!repository.setCardAccent(id, selected)) return@withLock false
            accent = selected
            repository.triggerBackgroundSync()
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    /** Updates the selected category for this note. */
    fun setCategory(newCategory: String) {
        category.value = newCategory.trim()
    }

    fun getBaselineContent(): String = baselineContent

    /**
     * Synchronizes [baselineContent] with the initial UI representation (after line-ending
     * or checklist Markdown normalization) so exiting without user edits does not prompt.
     */
    fun syncBaselineContent(renderedContent: String) {
        baselineContent = normalizeLineEndings(renderedContent)
    }

    /**
     * Checks if current field values differ from the initially loaded note state.
     */
    fun hasChanges(
        currentTitle: String,
        currentContent: String,
        currentCategory: String,
        currentFavorite: Boolean
    ): Boolean {
        // If it's a new blank note and nothing was entered, no changes
        if (noteId == null &&
            currentTitle.isBlank() &&
            currentContent.isBlank() &&
            currentCategory.isBlank() &&
            !currentFavorite
        ) {
            return false
        }
        val normalizedCurrent = normalizeLineEndings(currentContent)
        val normalizedInitial = normalizeLineEndings(initialContent)
        val contentChanged = normalizedCurrent != normalizedInitial &&
                normalizedCurrent != baselineContent
        return normalizeLineEndings(currentTitle) != normalizeLineEndings(initialTitle) ||
                contentChanged ||
                currentCategory != initialCategory ||
                currentFavorite != initialFavorite
    }

    private fun normalizeLineEndings(text: String): String =
        text.replace("\r\n", "\n").replace("\r", "\n")

    /**
     * Automatically saves current changes to local Room database and triggers server sync,
     * without navigating away from the editor screen.
     */
    fun autoSave(
        titleText: String,
        contentText: String,
        categoryText: String,
        favorite: Boolean
    ) {
        if (titleText.isBlank() && contentText.isBlank()) {
            return
        }

        viewModelScope.launch {
            saveMutex.withLock {
                try {
                    val currentId = noteId
                    val savedId = if (currentId == null) {
                        val newId = repository.createNote(titleText, contentText, categoryText, favorite, accent)
                        noteId = newId
                        newId
                    } else {
                        repository.updateNote(currentId, titleText, contentText, categoryText, favorite)
                        currentId
                    }
                    initialTitle = titleText
                    initialContent = contentText
                    baselineContent = normalizeLineEndings(contentText)
                    initialCategory = categoryText
                    initialFavorite = favorite
                    hasRestoredDraft.value = false

                    draftStorage.clearDraft(currentId)
                    draftStorage.clearDraft(savedId)
                    draftStorage.clearDraft(null)
                    _savedSnapshotVersion.value += 1

                    repository.triggerBackgroundSync()
                } catch (e: Exception) {
                    // Room write succeeded; ignore transient network sync errors during auto-save
                }
            }
        }
    }

    /**
     * Persists an unsaved draft to [DraftStorage] without touching Room.
     */
    fun saveDraft(
        titleText: String,
        contentText: String,
        categoryText: String,
        favorite: Boolean
    ) {
        if (titleText.isBlank() && contentText.isBlank()) {
            draftStorage.clearDraft(noteId)
            return
        }
        draftStorage.saveDraft(
            noteId,
            NoteDraft(
                title = titleText,
                content = contentText,
                category = categoryText,
                isFavorite = favorite,
                accentKey = if (noteId == null) accent.key else null
            )
        )
    }

    /**
     * Discards the restored draft and reverts fields back to the initial Room note state.
     */
    fun discardDraft() {
        draftStorage.clearDraft(noteId)
        draftStorage.clearDraft(null)
        hasRestoredDraft.value = false
        title.value = initialTitle
        content.value = initialContent
        baselineContent = normalizeLineEndings(initialContent)
        category.value = initialCategory
        isFavorite.value = initialFavorite
        if (noteId == null) accent = CardAccent.DEFAULT
    }

    /**
     * Saves the note locally (create or update), dispatches background server sync
     * without blocking navigation, and immediately transitions to [EditorUiState.Saved].
     */
    fun saveNote(
        titleText: String,
        contentText: String,
        categoryText: String,
        favorite: Boolean
    ) {
        // Don't save completely empty new notes
        if (titleText.isBlank() && contentText.isBlank()) {
            draftStorage.clearDraft(noteId)
            draftStorage.clearDraft(null)
            _uiState.value = EditorUiState.Saved
            return
        }

        viewModelScope.launch {
            saveMutex.withLock {
                _uiState.value = EditorUiState.Saving
                try {
                    val currentId = noteId
                    val savedId = if (currentId == null) {
                        val newId = repository.createNote(titleText, contentText, categoryText, favorite, accent)
                        noteId = newId
                        newId
                    } else {
                        repository.updateNote(currentId, titleText, contentText, categoryText, favorite)
                        currentId
                    }
                    initialTitle = titleText
                    initialContent = contentText
                    baselineContent = normalizeLineEndings(contentText)
                    initialCategory = categoryText
                    initialFavorite = favorite
                    hasRestoredDraft.value = false

                    draftStorage.clearDraft(currentId)
                    draftStorage.clearDraft(savedId)
                    draftStorage.clearDraft(null)
                    // Dispatch sync in repository background scope so editor exits immediately
                    repository.triggerBackgroundSync()
                    _uiState.value = EditorUiState.Saved
                } catch (e: Exception) {
                    draftStorage.clearDraft(noteId)
                    draftStorage.clearDraft(null)
                    _uiState.value = EditorUiState.Saved
                }
            }
        }
    }

    /**
     * Marks the note for deletion (or removes an unsynced note locally), dispatches
     * background server sync, and transitions immediately to [EditorUiState.Saved].
     */
    fun deleteNote() {
        viewModelScope.launch {
            saveMutex.withLock {
                val currentId = noteId
                draftStorage.clearDraft(currentId)
                draftStorage.clearDraft(null)

                if (currentId == null) {
                    // Unsaved new note — simply exit
                    _uiState.value = EditorUiState.Saved
                    return@withLock
                }

                _uiState.value = EditorUiState.Saving
                try {
                    repository.deleteNote(currentId)
                    repository.triggerBackgroundSync()
                    _uiState.value = EditorUiState.Saved
                } catch (e: Exception) {
                    _uiState.value = EditorUiState.Saved
                }
            }
        }
    }

    fun toggleFavorite() {
        isFavorite.value = !isFavorite.value
    }

    /**
     * Resolves the Nextcloud Files sharing/details browser URL for the currently open note,
     * or returns `null` if the note has not been saved and synced to the server yet.
     */
    suspend fun getShareInNextcloudUrl(): String? {
        val currentId = noteId ?: return null
        return repository.getNoteShareUrl(currentId)
    }
}
