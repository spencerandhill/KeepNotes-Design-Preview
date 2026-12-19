package com.keepnc.ui.notes

import android.os.Bundle
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.content.res.Configuration
import android.widget.LinearLayout
import android.widget.ScrollView
import com.google.android.material.radiobutton.MaterialRadioButton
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
import android.widget.EditText
import android.text.InputType
import com.keepnc.data.local.NoteEntity
import com.keepnc.data.repository.BoardOrderResult
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.keepnc.R
import com.keepnc.data.settings.SettingsStorage
import com.keepnc.databinding.FragmentNotesBinding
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
    private lateinit var dragController: BoardDragController

    private var sortMode = false
    private var orderSaving = false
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

        sortMode = false
        orderSaving = false
        setupRecyclerView()
        setupFab()
        setupSwipeRefresh()
        applyArgumentFilter()
        setupBoardBackHandler()
        observeUiState()
        observeSelectionState()
        observeSyncState()
        observeCardFontSize()
        observeBoardAppearance()
        setupBoardSearch()
        setupMenu()
    }

    private fun setupRecyclerView() {
        adapter = NoteCardAdapter(
            onNoteClick = { note ->
                if (sortMode) {
                    showPositionDialog(note)
                } else if (viewModel.selectedNoteIds.value.isNotEmpty()) {
                    viewModel.toggleSelection(note.id)
                } else {
                    findNavController().navigate(
                        R.id.action_notesFragment_to_editorFragment,
                        bundleOf("note_id" to note.id)
                    )
                }
            },
            onNoteLongClick = { note ->
                if (!sortMode) viewModel.toggleSelection(note.id)
                true
            },
            cardFontSize = settingsStorage.getCardFontSize(),
            cardStyle = settingsStorage.getCardStyle(),
            canStartDrag = { sortMode && !orderSaving && canSortBoard() }
        )

        binding.recyclerView.layoutManager = GridLayoutManager(requireContext(), 2).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int) = if (this@NotesFragment.adapter.isHeader(position)) 2 else 1
            }
        }
        binding.recyclerView.adapter = adapter
        (binding.recyclerView.itemAnimator as? androidx.recyclerview.widget.SimpleItemAnimator)
            ?.supportsChangeAnimations = false
        dragController = BoardDragController(
            recycler = binding.recyclerView,
            adapter = adapter,
            canDrag = { sortMode && !orderSaving && canSortBoard() },
            onCommit = { session, preview ->
                val slot = checkNotNull(preview.requestedSlot)
                saveBoardOrder(session, preview) {
                    viewModel.commitBoardPreview(session.group, session.source.id, slot)
                }
            },
            onBlocked = { blocked ->
                val message = when (blocked) {
                    BoardDragSession.Blocked.NEEDS_SYNC -> R.string.board_position_needs_sync
                    BoardDragSession.Blocked.INVALID_CONTENT -> R.string.board_position_invalid
                    BoardDragSession.Blocked.UNCHANGED -> R.string.board_position_unchanged
                }
                Snackbar.make(binding.root, message, Snackbar.LENGTH_LONG).show()
            }
        )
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
                            dragController.cancel()
                            binding.progressBar.visibility = View.VISIBLE
                            binding.recyclerView.visibility = View.GONE
                            binding.tvEmpty.visibility = View.GONE
                        }
                        is NotesUiState.Empty -> {
                            dragController.onNotesChanged(emptyList())
                            adapter.submitNotes(emptyList())
                            binding.progressBar.visibility = View.GONE
                            binding.recyclerView.visibility = View.GONE
                            binding.tvEmpty.visibility = View.VISIBLE
                            binding.tvEmpty.text = getEmptyMessage()
                        }
                        is NotesUiState.Success -> {
                            binding.progressBar.visibility = View.GONE
                            binding.tvEmpty.visibility = View.GONE
                            binding.recyclerView.visibility = View.VISIBLE
                            dragController.onNotesChanged(state.notes)
                            adapter.submitNotes(state.notes)
                        }
                        is NotesUiState.Error -> {
                            dragController.cancel()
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
                    if (sortMode && !canSortBoard()) setSortMode(false)
                    requireActivity().invalidateOptionsMenu()
                    refreshBoardBackCallback()
                }
            }
        }
    }

    private fun refreshBoardBackCallback() {
        boardBackCallback.isEnabled = sortMode || viewModel.selectedNoteIds.value.isNotEmpty() ||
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

    private fun canSortBoard(): Boolean =
        viewModel.currentFilter.value == NotesFilter.All ||
            viewModel.currentFilter.value == NotesFilter.Favorites

    private fun setSortMode(enabled: Boolean) {
        if (!enabled) dragController.cancel()
        sortMode = enabled && canSortBoard()
        adapter.sortMode = sortMode && !orderSaving
        binding.swipeRefresh.isEnabled = !sortMode && viewModel.selectedNoteIds.value.isEmpty()
        if (sortMode) {
            binding.fab.hide()
            binding.fabNewList.hide()
            Snackbar.make(binding.root, R.string.board_sort_hint, Snackbar.LENGTH_LONG).show()
        } else if (viewModel.selectedNoteIds.value.isEmpty()) {
            binding.fab.show()
            binding.fabNewList.show()
        }
        requireActivity().invalidateOptionsMenu()
        refreshBoardBackCallback()
    }

    private fun showPositionDialog(note: NoteEntity) {
        if (orderSaving) return
        val group = adapter.groupFor(note)
        val current = group.indexOfFirst { it.id == note.id }
        if (current < 0) return
        val field = EditText(requireContext()).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine()
            setText((current + 1).toString())
            selectAll()
            hint = getString(R.string.board_position_hint, group.size)
        }
        val pad = (24 * resources.displayMetrics.density + 0.5f).toInt()
        val container = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(field, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.board_position)
            .setMessage(getString(R.string.board_position_hint, group.size))
            .setView(container)
            .setPositiveButton(R.string.action_save, null)
            .setNeutralButton(R.string.board_reset_position) { _, _ ->
                saveBoardOrder { viewModel.resetBoardPosition(note.id) }
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val slot = field.text.toString().toIntOrNull()?.minus(1)
                if (slot == null || slot !in group.indices) {
                    field.error = getString(R.string.board_position_hint, group.size)
                } else {
                    dialog.dismiss()
                    saveBoardOrder { viewModel.setBoardPosition(note.id, slot) }
                }
            }
        }
        dialog.show()
    }

    private fun saveBoardOrder(
        session: BoardDragSession? = null,
        preview: BoardDragSession.Preview? = null,
        change: suspend () -> BoardOrderResult
    ) {
        if (orderSaving || !sortMode) {
            if (session != null) adapter.finishDragPreview()
            return
        }
        orderSaving = true
        // Don't rebind the whole grid during a dropped preview; keep it visible until Room commits.
        if (session == null) adapter.sortMode = false
        viewLifecycleOwner.lifecycleScope.launch {
            var saved = false
            try {
                val result = change()
                saved = result == BoardOrderResult.SAVED
                val message = when (result) {
                    BoardOrderResult.SAVED -> null
                    BoardOrderResult.UNCHANGED -> R.string.board_position_unchanged
                    BoardOrderResult.NEEDS_SYNC -> R.string.board_position_needs_sync
                    BoardOrderResult.INVALID_CONTENT -> R.string.board_position_invalid
                }
                if (message != null) Snackbar.make(binding.root, message, Snackbar.LENGTH_LONG).show()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (_binding != null) Snackbar.make(binding.root, R.string.board_position_invalid, Snackbar.LENGTH_LONG).show()
            } finally {
                orderSaving = false
                if (_binding != null) {
                    if (session != null) adapter.finishDragPreview(
                        original = session.original,
                        savedNotes = preview?.proposedNotes?.takeIf { saved }
                    )
                    adapter.sortMode = sortMode
                }
            }
        }
    }

    /** Each choice previews the real color in the current light/dark mode. */
    private fun showAccentDialog() {
        val ids = viewModel.selectedNoteIds.value.toSet()
        if (ids.isEmpty()) return
        val context = requireContext()
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density + 0.5f).toInt()
        val dark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), dp(4))
        }
        val selected = ids.map { id ->
            adapter.noteForId(id)?.let { NoteColorMetadata.accent(it.content) }
                ?: CardAccent.DEFAULT
        }.distinct().singleOrNull()
        val scroll = ScrollView(context).apply { addView(list) }
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.card_accent_sync_title)
            .setView(scroll)
            .setNegativeButton(R.string.cancel, null)
            .create()
        CardAccent.entries.forEach { accent ->
            val backgroundColor = if (accent == CardAccent.DEFAULT)
                com.google.android.material.color.MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorSurface)
                else Color.parseColor(if (dark) accent.darkHex else accent.lightHex)
            val foreground = if (accent == CardAccent.DEFAULT)
                com.google.android.material.color.MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorOnSurface)
                else Color.parseColor(if (dark) "#F4F2EF" else "#202722")
            val option = MaterialRadioButton(context).apply {
                text = getString(accent.labelRes)
                setTextColor(foreground)
                buttonTintList = android.content.res.ColorStateList.valueOf(foreground)
                isChecked = accent == selected
                minHeight = dp(48)
                setPadding(dp(12), dp(4), dp(12), dp(4))
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(backgroundColor)
                }
                setOnClickListener {
                    dialog.dismiss()
                    applySyncedAccent(ids, accent)
                }
            }
            list.addView(option, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) })
        }
        dialog.show()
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
                val isSelectionMode = viewModel.selectedNoteIds.value.isNotEmpty()
                menu.findItem(R.id.action_board_order)?.apply {
                    isVisible = !isSelectionMode && canSortBoard()
                    title = getString(if (sortMode) R.string.board_sort_done else R.string.board_sort)
                    isChecked = sortMode
                }
                menu.findItem(R.id.action_card_accent)?.isVisible = isSelectionMode
                menu.findItem(R.id.action_sync)?.isVisible = !isSelectionMode
                menu.findItem(R.id.action_delete_selected)?.isVisible = isSelectionMode
                menu.findItem(R.id.action_clear_selection)?.isVisible = isSelectionMode
            }

            override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                return when (menuItem.itemId) {
                    R.id.action_board_order -> {
                        setSortMode(!sortMode)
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
                        viewModel.clearSelection()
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
                if (sortMode) {
                    if (dragController.cancel()) return
                    setSortMode(false)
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
                    val isSelectionMode = selectedIds.isNotEmpty()
                    adapter.updateSelection(selectedIds)
                    refreshBoardBackCallback()

                    binding.boardSearch.visibility = if (isSelectionMode) View.INVISIBLE else View.VISIBLE
                    if (isSelectionMode) {
                        val query = (viewModel.currentFilter.value as? NotesFilter.Search)?.query.orEmpty()
                        if (binding.boardSearch.query.toString() != query) {
                            updatingSearch = true
                            try { binding.boardSearch.setQuery(query, false) } finally { updatingSearch = false }
                        }
                        binding.boardSearch.clearFocus()
                        binding.fab.hide()
                        binding.fabNewList.hide()
                        binding.swipeRefresh.isEnabled = false
                    } else if (!sortMode) {
                        binding.fab.show()
                        binding.fabNewList.show()
                        binding.swipeRefresh.isEnabled = true
                    }

                    val activity = requireActivity() as? AppCompatActivity
                    val drawerLayout = activity?.findViewById<DrawerLayout>(R.id.drawer_layout)
                    drawerLayout?.setDrawerLockMode(
                        if (isSelectionMode) DrawerLayout.LOCK_MODE_LOCKED_CLOSED
                        else DrawerLayout.LOCK_MODE_UNLOCKED
                    )

                    if (isSelectionMode) {
                        wasInSelectionMode = true
                        activity?.supportActionBar?.title =
                            getString(R.string.notes_selected_count, selectedIds.size)
                    } else if (wasInSelectionMode) {
                        wasInSelectionMode = false
                        activity?.supportActionBar?.title = when (val filter = viewModel.currentFilter.value) {
                            is NotesFilter.All -> getString(R.string.notes_all)
                            is NotesFilter.Favorites -> getString(R.string.notes_favorites)
                            is NotesFilter.ByCategory -> filter.category
                            is NotesFilter.Search -> getString(R.string.notes_search_hint)
                        }
                    }

                    requireActivity().invalidateOptionsMenu()
                }
            }
        }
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

    override fun onStop() {
        dragController.cancel()
        super.onStop()
    }

    override fun onDestroyView() {
        dragController.dispose()
        binding.recyclerView.adapter = null
        super.onDestroyView()
        _binding = null // prevent memory leaks — binding holds a reference to the View
    }
}
