package com.keepnc.ui.notes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.keepnc.data.repository.NotesRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * ViewModel for the notes list screen.
 */
@HiltViewModel
class NotesViewModel @Inject constructor(
    private val repository: NotesRepository
) : ViewModel() {

    private val _filter = MutableStateFlow<NotesFilter>(NotesFilter.All)
    val currentFilter: StateFlow<NotesFilter> = _filter.asStateFlow()

    private var baseFilter: NotesFilter = NotesFilter.All
    private var initializedFromArgs = false

    private val _selectedNoteIds = MutableStateFlow<Set<Long>>(emptySet())
    val selectedNoteIds: StateFlow<Set<Long>> = _selectedNoteIds.asStateFlow()

    val isSyncing: StateFlow<Boolean> = repository.isSyncing

    private val _syncError = MutableSharedFlow<String>()
    val syncError: SharedFlow<String> = _syncError.asSharedFlow()

    private val _noteDuplicated = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val noteDuplicated: SharedFlow<Unit> = _noteDuplicated.asSharedFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    val uiState: StateFlow<NotesUiState> = _filter
        .flatMapLatest { filter ->
            when (filter) {
                is NotesFilter.All -> repository.getAllNotes()
                is NotesFilter.Favorites -> repository.getFavorites()
                is NotesFilter.ByCategory -> repository.getNotesByCategory(filter.category)
                is NotesFilter.Search -> repository.searchNotes(filter.query)
            }
        }
        .map { notes ->
            if (notes.isEmpty()) NotesUiState.Empty
            else NotesUiState.Success(notes)
        }
        .catch { e ->
            emit(NotesUiState.Error(e.message ?: "Unknown error"))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = NotesUiState.Loading
        )

    fun setFilter(filter: NotesFilter) {
        if (filter !is NotesFilter.Search) {
            baseFilter = filter
            initializedFromArgs = true
        }
        if (_filter.value != filter) {
            _filter.value = filter
            _selectedNoteIds.value = emptySet()
        }
    }

    /**
     * Applies the navigation argument filter only once when the ViewModel is first created,
     * preserving drawer-selected filters (Category / Favorites) across view recreation.
     */
    fun applyInitialFilterIfNeeded(filter: NotesFilter) {
        if (!initializedFromArgs) {
            setFilter(filter)
        }
    }

    /**
     * Updates search filtering while preserving the active [baseFilter] when the search
     * query is empty or cleared.
     */
    fun setSearchQuery(query: String) {
        if (query.isBlank()) {
            if (_filter.value is NotesFilter.Search) {
                setFilter(baseFilter)
            }
        } else {
            setFilter(NotesFilter.Search(query))
        }
    }

    /** Back gives selection priority, then returns search to its previous filter. */
    internal fun handleBoardBack(): BoardBackAction = when {
        selectedNoteIds.value.isNotEmpty() -> {
            clearSelection()
            BoardBackAction.CLEARED_SELECTION
        }
        currentFilter.value is NotesFilter.Search -> {
            setSearchQuery("")
            BoardBackAction.CLEARED_SEARCH
        }
        else -> BoardBackAction.DEFAULT
    }

    fun toggleSelection(noteId: Long) {
        val current = _selectedNoteIds.value
        _selectedNoteIds.value = if (noteId in current) {
            current - noteId
        } else {
            current + noteId
        }
    }

    fun clearSelection() {
        if (_selectedNoteIds.value.isNotEmpty()) {
            _selectedNoteIds.value = emptySet()
        }
    }

    fun deleteNote(noteId: Long) {
        viewModelScope.launch {
            repository.deleteNote(noteId)
            // Trigger sync to push deletion to server
            syncNotes()
        }
    }

    fun deleteSelectedNotes() {
        val idsToDelete = _selectedNoteIds.value.toList()
        if (idsToDelete.isEmpty()) return
        _selectedNoteIds.value = emptySet()
        viewModelScope.launch {
            idsToDelete.forEach { id ->
                repository.deleteNote(id)
            }
            syncNotes()
        }
    }

    /**
     * Duplicates the single currently selected note with [copySuffix] (or [fallbackTitle]
     * if the original title is blank), clears selection, triggers background sync, and emits
     * [noteDuplicated] on success. Does nothing if 0 or more than 1 notes are selected.
     */
    fun duplicateSelectedNote(copySuffix: String, fallbackTitle: String) {
        val selectedId = _selectedNoteIds.value.singleOrNull() ?: return
        _selectedNoteIds.value = emptySet()
        viewModelScope.launch {
            val duplicatedId = repository.duplicateNote(
                sourceNoteId = selectedId,
                copySuffix = copySuffix,
                fallbackTitle = fallbackTitle
            )
            if (duplicatedId != null) {
                repository.triggerBackgroundSync()
                _noteDuplicated.emit(Unit)
            }
        }
    }

    /**
     * Executes foreground sync directly via repository.
     * Updates [isSyncing] and emits to [syncError] on failure so the UI responds immediately.
     */
    fun syncNotes() {
        if (isSyncing.value) return
        viewModelScope.launch {
            repository.syncWithServer().fold(
                onSuccess = {
                    // Sync complete; Room Flow will auto-update the UI
                },
                onFailure = { error ->
                    _syncError.emit(error.message ?: "Sync error")
                }
            )
        }
    }

    init {
        // Automatically sync when the notes list screen is opened
        syncNotes()
    }
}

internal enum class BoardBackAction { CLEARED_SELECTION, CLEARED_SEARCH, DEFAULT }
