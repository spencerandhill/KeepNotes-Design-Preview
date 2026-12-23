package com.keepnc.ui.editor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.keepnc.data.local.DraftStorage
import com.keepnc.data.local.NoteDraft
import com.keepnc.data.local.NoteEntity
import com.keepnc.data.repository.NotesRepository
import com.keepnc.data.repository.textRevision
import com.keepnc.data.settings.BoardOrdering
import com.keepnc.data.settings.NoteColorMetadata
import com.keepnc.data.settings.CardAccent
import kotlinx.coroutines.CancellationException
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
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
    private var loadedArgumentId: Long? = null
    private val saveMutex = Mutex()

    // Initial snapshot of the note when loaded — used to detect unsaved changes
    private var initialTitle: String = ""
    private var initialContent: String = ""
    private var baselineContent: String = ""
    private var initialCategory: String = ""
    private var initialFavorite: Boolean = false
    private var initialAccent = CardAccent.DEFAULT
    private var openedRevision: String? = null
    private var sessionRevision: String? = null
    private var canEditAccent = true

    // Mutable note fields — the Fragment reads these to populate its views
    val title = MutableStateFlow("")
    val content = MutableStateFlow("")
    val category = MutableStateFlow("")
    val isFavorite = MutableStateFlow(false)
    var accent: CardAccent = CardAccent.DEFAULT
        private set
    var creationTime: Long? = null
        private set

    /** Emits true when a previously unsaved draft was restored on editor open. */
    val hasRestoredDraft = MutableStateFlow(false)

    private val _noteDuplicated = MutableSharedFlow<Long>(extraBufferCapacity = 1)
    /** Emits the new duplicate note's local ID after duplicating the current note. */
    val noteDuplicated: SharedFlow<Long> = _noteDuplicated.asSharedFlow()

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
        // The same ViewModel survives configuration changes, including the undo baseline.
        val requestedId = id?.takeIf { it != -1L }
        if ((_uiState.value == EditorUiState.Editing && loadedArgumentId == requestedId) ||
            _uiState.value == EditorUiState.Saving || _uiState.value == EditorUiState.Saved) return
        loadedArgumentId = requestedId
        _uiState.value = EditorUiState.Loading
        creationTime = null

        if (id == null || id == -1L) {
            // New note
            noteId = null
            initialTitle = ""
            initialContent = ""
            baselineContent = ""
            initialCategory = ""
            initialFavorite = false
            initialAccent = CardAccent.DEFAULT
            openedRevision = null
            sessionRevision = null
            accent = initialAccent
            canEditAccent = true

            val draft = draftStorage.getDraft(null)
            if (draft != null) {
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
                    creationTime = BoardOrdering.creationTime(note)
                    openedRevision = note.textRevision()
                    sessionRevision = openedRevision
                    initialAccent = NoteColorMetadata.accent(note.content)
                    accent = initialAccent
                    canEditAccent = !NoteColorMetadata.split(note.content).unsupported

                    val finalContent = editableBody(note)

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
                            draft.isFavorite != note.favorite ||
                            (draft.accentKey != null && CardAccent.fromKey(draft.accentKey) != initialAccent)
                    )
                    if (draftDiffers) {
                        sessionRevision = draft!!.baseRevision
                        title.value = draft.title
                        content.value = draft.content
                        category.value = draft.category
                        isFavorite.value = draft.isFavorite
                        if (canEditAccent && draft.accentKey != null) accent = CardAccent.fromKey(draft.accentKey)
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

                    _uiState.value = EditorUiState.Editing
                } else {
                    _uiState.value = EditorUiState.Error(messageRes = com.keepnc.R.string.editor_note_not_found)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.value = EditorUiState.Error(message = e.message)
            }
        }
    }

    /** Stage a color change until leaving the editor, just like the other fields. */
    /** Use the same editable body after opening and after an in-place save. */
    private fun editableBody(note: NoteEntity): String {
        val body = NoteColorMetadata.split(note.content).body
        val title = note.title.trim()
        return if (title.isNotBlank() && body.substringBefore('\n').trim() == title) {
            body.substringAfter('\n', missingDelimiterValue = "").trimStart('\r', '\n')
        } else body
    }

    fun setAccent(selected: CardAccent): Boolean {
        if (!canEditAccent) return false
        accent = selected
        return true
    }

    /** Updates the selected category for this note. */
    fun setCategory(newCategory: String) {
        category.value = newCategory.trim()
    }

    fun getBaselineContent(): String = baselineContent

    /**
     * Synchronizes [baselineContent] with the initial UI representation (after line-ending
     * or checklist Markdown normalization) so exiting without user edits does not write.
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
        return normalizeLineEndings(currentTitle) != normalizeLineEndings(initialTitle) ||
                bodyChanged(currentContent) ||
                currentCategory != initialCategory ||
                currentFavorite != initialFavorite ||
                accent != initialAccent
    }

    private fun bodyChanged(currentContent: String): Boolean {
        val normalized = normalizeLineEndings(currentContent)
        return normalized != normalizeLineEndings(initialContent) && normalized != baselineContent
    }

    private fun normalizeLineEndings(text: String): String =
        text.replace("\r\n", "\n").replace("\r", "\n")

    /** Persist the current unsaved session for recovery, without changing the note or undo baseline. */
    fun saveDraft(
        titleText: String,
        contentText: String,
        categoryText: String,
        favorite: Boolean
    ) {
        title.value = titleText
        content.value = contentText
        category.value = categoryText
        isFavorite.value = favorite
        if (!hasChanges(titleText, contentText, categoryText, favorite)) {
            draftStorage.clearDraft(noteId)
            return
        }
        draftStorage.saveDraft(noteId, currentDraft(titleText, contentText, categoryText, favorite))
    }

    private fun currentDraft(titleText: String, contentText: String, categoryText: String, favorite: Boolean) =
        NoteDraft(titleText, contentText, categoryText, favorite, accentKey = accent.key, baseRevision = sessionRevision)

    /** Restore the entire opening snapshot; no note or server write is needed. */
    fun discardDraft() {
        draftStorage.clearDraft(noteId)
        hasRestoredDraft.value = false
        title.value = initialTitle
        content.value = initialContent
        category.value = initialCategory
        isFavorite.value = initialFavorite
        accent = initialAccent
        sessionRevision = openedRevision
    }

    /** Commit once, offline-first, then close. Keep the draft and stay open if saving fails. */
    fun saveNote(
        titleText: String,
        contentText: String,
        categoryText: String,
        favorite: Boolean
    ) {
        if (_uiState.value != EditorUiState.Editing) return
        if (noteId == null && titleText.isBlank() && contentText.isBlank()) {
            discardDraft()
            _uiState.value = EditorUiState.Saved
            return
        }
        if (!hasChanges(titleText, contentText, categoryText, favorite)) {
            draftStorage.clearDraft(noteId)
            _uiState.value = EditorUiState.Saved
            return
        }
        saveDraft(titleText, contentText, categoryText, favorite)
        _uiState.value = EditorUiState.Saving
        viewModelScope.launch {
            saveMutex.withLock {
                try {
                    commitSession(titleText, contentText, categoryText, favorite)
                    _uiState.value = EditorUiState.Saved
                    repository.triggerBackgroundSync()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _uiState.value = EditorUiState.Error(messageRes = com.keepnc.R.string.editor_save_failed)
                }
            }
        }
    }

    /** Shared save path for leaving and for upstream's explicit Duplicate action. */
    private suspend fun commitSession(titleText: String, contentText: String, categoryText: String, favorite: Boolean) {
        val currentId = noteId
        val saved = if (currentId == null) {
            val id = repository.createNote(titleText, contentText, categoryText, favorite, accent)
            checkNotNull(repository.getNoteById(id))
        } else {
            repository.saveEditorChanges(
                currentId,
                titleText.takeIf { normalizeLineEndings(it) != normalizeLineEndings(initialTitle) },
                contentText.takeIf(::bodyChanged),
                categoryText.takeIf { it != initialCategory },
                favorite.takeIf { it != initialFavorite },
                accent.takeIf { it != initialAccent },
                session = currentDraft(titleText, contentText, categoryText, favorite)
            )
        }
        noteId = saved.id
        creationTime = BoardOrdering.creationTime(saved)
        openedRevision = saved.textRevision()
        sessionRevision = openedRevision
        // A metadata-only save may have preserved text or metadata from a concurrent
        // refresh. Adopt exactly the saved snapshot before allowing further editing.
        initialTitle = saved.title
        initialContent = editableBody(saved)
        baselineContent = normalizeLineEndings(initialContent)
        initialCategory = saved.category
        initialFavorite = saved.favorite
        initialAccent = NoteColorMetadata.accent(saved.content)
        canEditAccent = !NoteColorMetadata.split(saved.content).unsupported
        title.value = initialTitle
        content.value = initialContent
        category.value = initialCategory
        isFavorite.value = initialFavorite
        accent = initialAccent
        hasRestoredDraft.value = false
        draftStorage.clearDraft(currentId)
        if (saved.id != currentId) draftStorage.clearDraft(saved.id)
    }

    /** The Fragment calls this after showing a save error. */
    fun resumeEditing() {
        if (_uiState.value is EditorUiState.Error) _uiState.value = EditorUiState.Editing
    }

    /**
     * Saves the original note if it is new or has unsaved changes, creates a duplicate
     * with [copySuffix] (or [fallbackTitle] when the title is blank) and `favorite = false`,
     * keeps the editor on the original note, and triggers background sync.
     */
    fun duplicateCurrentNote(
        titleText: String,
        contentText: String,
        categoryText: String,
        favorite: Boolean,
        copySuffix: String,
        fallbackTitle: String
    ) {
        if (_uiState.value != EditorUiState.Editing || (titleText.isBlank() && contentText.isBlank())) return
        val duplicateAccent = accent
        saveDraft(titleText, contentText, categoryText, favorite)
        _uiState.value = EditorUiState.Saving
        viewModelScope.launch {
            saveMutex.withLock {
                try {
                    if (noteId == null || hasChanges(titleText, contentText, categoryText, favorite)) {
                        commitSession(titleText, contentText, categoryText, favorite)
                    }
                    val duplicateTitle = NotesRepository.buildDuplicateTitle(
                        originalTitle = titleText,
                        copySuffix = copySuffix,
                        fallbackTitle = fallbackTitle
                    )
                    val duplicateId = repository.createNote(
                        title = duplicateTitle,
                        content = contentText,
                        category = categoryText,
                        favorite = false,
                        accent = duplicateAccent
                    )
                    repository.triggerBackgroundSync()
                    _uiState.value = EditorUiState.Editing
                    _noteDuplicated.emit(duplicateId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _uiState.value = EditorUiState.Error(messageRes = com.keepnc.R.string.editor_save_failed)
                }
            }
        }
    }

    /**
     * Marks the note for deletion (or removes an unsynced note locally), dispatches
     * background server sync, and transitions immediately to [EditorUiState.Saved].
     */
    fun deleteNote() {
        if (_uiState.value != EditorUiState.Editing) return
        _uiState.value = EditorUiState.Saving
        viewModelScope.launch {
            saveMutex.withLock {
                val currentId = noteId
                try {
                    if (currentId != null) {
                        repository.deleteNote(currentId)
                    }
                    draftStorage.clearDraft(currentId)
                    _uiState.value = EditorUiState.Saved
                    if (currentId != null) repository.triggerBackgroundSync()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _uiState.value = EditorUiState.Error(messageRes = com.keepnc.R.string.error_generic)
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
