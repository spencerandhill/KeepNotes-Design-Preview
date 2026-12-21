package com.keepnc.ui.notes

import android.os.Bundle
import com.keepnc.data.settings.CardAccent
import com.keepnc.data.settings.NoteColorMetadata
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SearchView
import androidx.core.os.bundleOf
import androidx.core.view.MenuProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.GridLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.keepnc.R
import com.keepnc.data.settings.SettingsStorage
import com.keepnc.databinding.FragmentNotesBinding
import com.keepnc.ui.showNoteAccentPicker
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The main notes list screen — a row-major 2-column grid of note cards.
 *
 * Receives a filter via Bundle arguments (set by [MainActivity] when the user
 * taps a drawer item). Defaults to showing all notes.
 *
 * GridLayoutManager keeps the visual row/column position consistent with saved slots.
 */
@AndroidEntryPoint
class NotesFragment : Fragment() {

    private var _binding: FragmentNotesBinding? = null
    private val binding get() = _binding!!

    private val viewModel: NotesViewModel by viewModels()

    @Inject
    lateinit var settingsStorage: SettingsStorage

    private lateinit var adapter: NoteCardAdapter

    private var selectionArmed = false
    private var updatingSearch = false
    private var wasInSelectionMode = false
    private lateinit var boardBackCallback: OnBackPressedCallback

    companion object {
        const val ARG_FILTER_TYPE = "filter_type"
        const val ARG_FILTER_VALUE = "filter_value"

        fun newInstance(filter: NotesFilter): NotesFragment {
            val (type, value) = when (filter) {
                is NotesFilter.All -> "all" to null
                is NotesFilter.Favorites -> "favorites" to null
                is NotesFilter.ByCategory -> "category" to filter.category
                is NotesFilter.Search -> "search" to filter.query
            }
            return NotesFragment().apply {
                arguments = bundleOf(ARG_FILTER_TYPE to type, ARG_FILTER_VALUE to value)
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentNotesBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        selectionArmed = false
        setupRecyclerView()
        setupFab()
        setupSwipeRefresh()
        applyArgumentFilter()
        setupBoardBackHandler()
        observeUiState()
        observeSelectionState()
        observeSyncState()
        observeFavoritePreviews()
        observeCardFontSize()
        observeBoardAppearance()
        setupBoardSearch()
        setupMenu()
    }

    private fun setupRecyclerView() {
        adapter = NoteCardAdapter(
            onNoteClick = { note ->
                if (isSelectionMode()) {
                    selectionArmed = false
                    viewModel.toggleSelection(note.id)
                } else if (note.id in viewModel.pendingFavorites.value) {
                    Snackbar.make(binding.root, R.string.favorite_wait, Snackbar.LENGTH_SHORT).show()
                } else {
                    findNavController().navigate(
                        R.id.action_notesFragment_to_editorFragment,
                        bundleOf("note_id" to note.id)
                    )
                }
            },
            onNoteLongClick = { note ->
                selectionArmed = false
                viewModel.toggleSelection(note.id)
                true
            },
            onFavoriteClick = { note -> viewModel.toggleNoteFavorite(note.id, note.favorite) },
            cardFontSize = settingsStorage.getCardFontSize(),
            cardStyle = settingsStorage.getCardStyle()
        )

        binding.recyclerView.layoutManager = GridLayoutManager(requireContext(), 2).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int) = if (this@NotesFragment.adapter.isHeader(position)) 2 else 1
            }
        }
        binding.recyclerView.adapter = adapter
        (binding.recyclerView.itemAnimator as? androidx.recyclerview.widget.SimpleItemAnimator)
            ?.supportsChangeAnimations = false
    }

    private fun setupFab() {
        binding.fab.setOnClickListener {
            // Navigate to editor with no note ID (creates a new note)
            findNavController().navigate(
                R.id.action_notesFragment_to_editorFragment,
                bundleOf("note_id" to -1L, "start_as_list" to false)
            )
        }
        binding.fabNewList.setOnClickListener {
            findNavController().navigate(
                R.id.action_notesFragment_to_editorFragment,
                bundleOf("note_id" to -1L, "start_as_list" to true)
            )
        }
    }

    private fun setupSwipeRefresh() {
        binding.swipeRefresh.setOnRefreshListener {
            viewModel.syncNotes()
        }
    }

    private fun applyArgumentFilter() {
        val type = arguments?.getString(ARG_FILTER_TYPE) ?: "all"
        val value = arguments?.getString(ARG_FILTER_VALUE)
        val filter = when (type) {
            "favorites" -> NotesFilter.Favorites
            "category" -> NotesFilter.ByCategory(value ?: "")
            else -> NotesFilter.All
        }
        viewModel.applyInitialFilterIfNeeded(filter)
    }

    private fun observeUiState() {
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state ->
                    when (state) {
                        is NotesUiState.Loading -> {
                            binding.progressBar.visibility = View.VISIBLE
                            binding.recyclerView.visibility = View.GONE
                            binding.tvEmpty.visibility = View.GONE
                        }
                        is NotesUiState.Empty -> {
                            adapter.submitNotes(emptyList())
                            viewModel.retainSelection(emptySet())
                            binding.progressBar.visibility = View.GONE
                            binding.recyclerView.visibility = View.GONE
                            binding.tvEmpty.visibility = View.VISIBLE
                            binding.tvEmpty.text = getEmptyMessage()
                        }
                        is NotesUiState.Success -> {
                            binding.progressBar.visibility = View.GONE
                            binding.tvEmpty.visibility = View.GONE
                            binding.recyclerView.visibility = View.VISIBLE
                            adapter.submitNotes(state.notes)
                            viewModel.retainSelection(state.notes.mapTo(hashSetOf()) { it.id })
                        }
                        is NotesUiState.Error -> {
                            binding.progressBar.visibility = View.GONE
                            Snackbar.make(binding.root, state.message, Snackbar.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }
    }

    private fun observeSyncState() {
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.isSyncing.collect { isSyncing ->
                    binding.swipeRefresh.isRefreshing = isSyncing
                }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.syncError.collect { errorMsg ->
                    Snackbar.make(binding.root, errorMsg, Snackbar.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun observeFavoritePreviews() {
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.pendingFavorites.collect { changes ->
                        adapter.updateFavoritePreviews(changes)
                        requireActivity().invalidateOptionsMenu()
                    }
                }
                launch {
                    viewModel.favoriteErrors.collect { message ->
                        Snackbar.make(binding.root, message, Snackbar.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun observeCardFontSize() {
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                settingsStorage.cardFontSize.collect { preset ->
                    if (adapter.cardFontSize != preset) {
                        adapter.cardFontSize = preset
                        adapter.notifyDataSetChanged()
                    }
                }
            }
        }
    }

    private fun observeBoardAppearance() {
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    settingsStorage.cardStyle.collect { style ->
                        if (adapter.cardStyle != style) {
                            adapter.cardStyle = style
                            adapter.notifyDataSetChanged()
                        }
                    }
                }
            }
        }
    }

    private fun setupBoardSearch() {
        val search = binding.boardSearch
        binding.root.isFocusableInTouchMode = true
        binding.root.requestFocus()
        search.setQuery((viewModel.currentFilter.value as? NotesFilter.Search)?.query.orEmpty(), false)
        search.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean {
                viewModel.setSearchQuery(query.orEmpty())
                search.clearFocus()
                refreshBoardBackCallback()
                return true
            }
            override fun onQueryTextChange(newText: String?): Boolean {
                if (!updatingSearch) {
                    // Room runs the query asynchronously and flatMapLatest cancels obsolete queries.
                    // Update immediately so Back never misses a query waiting in a debounce timer.
                    viewModel.setSearchQuery(newText.orEmpty())
                    refreshBoardBackCallback()
                }
                return true
            }
        })
        refreshBoardBackCallback()
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.currentFilter.collect { filter ->
                    val query = (filter as? NotesFilter.Search)?.query.orEmpty()
                    if (search.query.toString() != query) {
                        updatingSearch = true
                        try { search.setQuery(query, false) } finally { updatingSearch = false }
                    }
                    requireActivity().invalidateOptionsMenu()
                    refreshBoardBackCallback()
                }
            }
        }
    }

    private fun refreshBoardBackCallback() {
        boardBackCallback.isEnabled = isSelectionMode() ||
            viewModel.currentFilter.value is NotesFilter.Search ||
            binding.boardSearch.query.isNotEmpty()
    }

    private fun clearBoardSearch() {
        updatingSearch = true
        try {
            binding.boardSearch.setQuery("", false)
            binding.boardSearch.clearFocus()
            binding.root.requestFocus()
            ViewCompat.getWindowInsetsController(binding.root)?.hide(WindowInsetsCompat.Type.ime())
        } finally {
            updatingSearch = false
        }
        // Restore the overview (or the previously selected drawer category/favorites).
        viewModel.setSearchQuery("")
        binding.recyclerView.scrollToPosition(0)
        refreshBoardBackCallback()
    }

    private fun isSelectionMode(): Boolean =
        selectionArmed || viewModel.selectedNoteIds.value.isNotEmpty()

    private fun refreshBoardControls() {
        if (_binding == null) return
        val busy = isSelectionMode()
        binding.swipeRefresh.isEnabled = !busy
        if (busy) {
            binding.fab.hide()
            binding.fabNewList.hide()
        } else {
            binding.fab.show()
            binding.fabNewList.show()
        }
        val drawer = (activity as? AppCompatActivity)?.findViewById<DrawerLayout>(R.id.drawer_layout)
        drawer?.setDrawerLockMode(if (isSelectionMode()) DrawerLayout.LOCK_MODE_LOCKED_CLOSED
            else DrawerLayout.LOCK_MODE_UNLOCKED)
        requireActivity().invalidateOptionsMenu()
        refreshBoardBackCallback()
    }

    private fun enterSelectionMode() {
        if (isSelectionMode()) return
        selectionArmed = true
        updateSelectionUi(viewModel.selectedNoteIds.value)
    }

    private fun exitSelectionMode() {
        selectionArmed = false
        viewModel.clearSelection()
        updateSelectionUi(emptySet())
    }

    /** Each choice previews the real color in the current light/dark mode. */
    private fun showAccentDialog() {
        val ids = viewModel.selectedNoteIds.value.toSet()
        if (ids.isEmpty()) return
        val selected = ids.map { id ->
            adapter.noteForId(id)?.let { NoteColorMetadata.accent(it.content) }
                ?: CardAccent.DEFAULT
        }.distinct().singleOrNull()
        showNoteAccentPicker(binding.root, selected) { accent -> applySyncedAccent(ids, accent) }
    }

    private fun applySyncedAccent(ids: Set<Long>, accent: CardAccent) {
        val progress = MaterialAlertDialogBuilder(requireContext())
            .setMessage(R.string.card_accent_sync_progress)
            .setCancelable(false)
            .create()
        progress.show()
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val failed = viewModel.setSyncedCardAccent(ids, accent)
                if (failed.isNotEmpty()) {
                    Snackbar.make(binding.root, getString(R.string.card_accent_sync_failed, failed.size),
                        Snackbar.LENGTH_LONG).show()
                }
            } finally { progress.dismiss() }
        }
    }

    private fun setupMenu() {
        requireActivity().addMenuProvider(object : MenuProvider {
            override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                menuInflater.inflate(R.menu.toolbar_notes_menu, menu)
            }

            override fun onPrepareMenu(menu: Menu) {
                val selectedCount = viewModel.selectedNoteIds.value.size
                val isSelectionMode = isSelectionMode()
                menu.findItem(R.id.action_select_notes)?.isVisible = !isSelectionMode
                menu.findItem(R.id.action_card_accent)?.isVisible = selectedCount > 0
                menu.findItem(R.id.action_sync)?.isVisible = !isSelectionMode
                menu.findItem(R.id.action_delete_selected)?.isVisible = selectedCount > 0
                menu.findItem(R.id.action_clear_selection)?.isVisible = isSelectionMode
            }

            override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                return when (menuItem.itemId) {
                    R.id.action_select_notes -> {
                        enterSelectionMode()
                        true
                    }
                    R.id.action_card_accent -> {
                        showAccentDialog()
                        true
                    }
                    R.id.action_sync -> {
                        viewModel.syncNotes()
                        true
                    }
                    R.id.action_delete_selected -> {
                        confirmDeleteSelected()
                        true
                    }
                    R.id.action_clear_selection -> {
                        exitSelectionMode()
                        true
                    }
                    else -> false
                }
            }
        }, viewLifecycleOwner, Lifecycle.State.RESUMED)
    }

    private fun setupBoardBackHandler() {
        boardBackCallback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                if (isSelectionMode()) {
                    exitSelectionMode()
                    return
                }
                when (viewModel.handleBoardBack()) {
                    BoardBackAction.CLEARED_SELECTION -> refreshBoardBackCallback()
                    BoardBackAction.CLEARED_SEARCH -> clearBoardSearch()
                    BoardBackAction.DEFAULT -> {
                        if (binding.boardSearch.query.isNotEmpty()) {
                            clearBoardSearch()
                        } else {
                            // State changed just before dispatch. Let normal Back handling proceed.
                            isEnabled = false
                            requireActivity().onBackPressedDispatcher.onBackPressed()
                        }
                    }
                }
            }
        }
        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            boardBackCallback
        )
    }

    private fun observeSelectionState() {
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.selectedNoteIds.collect { selectedIds ->
                    if (selectedIds.isNotEmpty()) selectionArmed = false
                    updateSelectionUi(selectedIds)
                }
            }
        }
    }

    private fun updateSelectionUi(selectedIds: Set<Long>) {
        val selecting = isSelectionMode()
        adapter.updateSelection(selectedIds)
        binding.boardSearch.visibility = if (selecting) View.INVISIBLE else View.VISIBLE
        if (selecting) {
            val query = (viewModel.currentFilter.value as? NotesFilter.Search)?.query.orEmpty()
            if (binding.boardSearch.query.toString() != query) {
                updatingSearch = true
                try { binding.boardSearch.setQuery(query, false) } finally { updatingSearch = false }
            }
            binding.boardSearch.clearFocus()
        }
        val bar = (activity as? AppCompatActivity)?.supportActionBar
        if (selecting) {
            wasInSelectionMode = true
            bar?.title = if (selectedIds.isEmpty()) getString(R.string.action_select_notes)
                else getString(R.string.notes_selected_count, selectedIds.size)
        } else if (wasInSelectionMode) {
            wasInSelectionMode = false
            bar?.title = when (val filter = viewModel.currentFilter.value) {
                is NotesFilter.All -> getString(R.string.notes_all)
                is NotesFilter.Favorites -> getString(R.string.notes_favorites)
                is NotesFilter.ByCategory -> filter.category
                is NotesFilter.Search -> getString(R.string.notes_search_hint)
            }
        }
        refreshBoardControls()
    }

    private fun confirmDeleteSelected() {
        val count = viewModel.selectedNoteIds.value.size
        if (count == 0) return

        if (settingsStorage.isConfirmDeleteNote()) {
            val title = if (count == 1) {
                getString(R.string.delete_note_title)
            } else {
                getString(R.string.delete_notes_title)
            }
            val message = if (count == 1) {
                getString(R.string.delete_note_message)
            } else {
                getString(R.string.delete_notes_message, count)
            }
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(title)
                .setMessage(message)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.confirm) { _, _ ->
                    viewModel.deleteSelectedNotes()
                }
                .show()
        } else {
            viewModel.deleteSelectedNotes()
        }
    }

    private fun getEmptyMessage(): String {
        return when (val filter = viewModel.currentFilter.value) {
            is NotesFilter.Favorites -> getString(R.string.notes_empty_favorites)
            is NotesFilter.ByCategory -> getString(R.string.notes_empty_category)
            is NotesFilter.Search -> getString(R.string.notes_empty_search)
            else -> getString(R.string.notes_empty)
        }
    }

    override fun onDestroyView() {
        binding.recyclerView.adapter = null
        super.onDestroyView()
        _binding = null // prevent memory leaks — binding holds a reference to the View
    }
}
