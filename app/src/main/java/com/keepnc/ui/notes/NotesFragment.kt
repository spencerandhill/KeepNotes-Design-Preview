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
import androidx.drawerlayout.widget.DrawerLayout
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.keepnc.R
import com.keepnc.data.settings.SettingsStorage
import com.keepnc.databinding.FragmentNotesBinding
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The main notes list screen — a staggered 2-column grid of note cards.
 *
 * Receives a filter via Bundle arguments (set by [MainActivity] when the user
 * taps a drawer item). Defaults to showing all notes.
 *
 * BEGINNER NOTE: StaggeredGridLayoutManager lets cards have different heights
 * (unlike GridLayoutManager which forces equal-height rows) — this is what gives
 * Google Keep its characteristic look.
 */
@AndroidEntryPoint
class NotesFragment : Fragment() {

    private var _binding: FragmentNotesBinding? = null
    private val binding get() = _binding!!

    private val viewModel: NotesViewModel by viewModels()

    @Inject
    lateinit var settingsStorage: SettingsStorage

    private lateinit var adapter: NoteCardAdapter

    private var updatingSearch = false
    private var pendingSearch: Job? = null
    private var wasInSelectionMode = false
    private lateinit var selectionBackCallback: OnBackPressedCallback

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

        setupRecyclerView()
        setupFab()
        setupSwipeRefresh()
        applyArgumentFilter()
        setupSelectionBackHandler()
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
                if (viewModel.selectedNoteIds.value.isNotEmpty()) {
                    viewModel.toggleSelection(note.id)
                } else {
                    findNavController().navigate(
                        R.id.action_notesFragment_to_editorFragment,
                        bundleOf("note_id" to note.id)
                    )
                }
            },
            onNoteLongClick = { note ->
                viewModel.toggleSelection(note.id)
                true
            },
            cardFontSize = settingsStorage.getCardFontSize(),
            cardStyle = settingsStorage.getCardStyle(),
            cardAccents = settingsStorage.cardAccents.value,
            syncCardColors = settingsStorage.syncCardColors.value
        )

        binding.recyclerView.layoutManager = StaggeredGridLayoutManager(
            2, StaggeredGridLayoutManager.VERTICAL
        )
        binding.recyclerView.adapter = adapter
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
                            binding.progressBar.visibility = View.GONE
                            binding.recyclerView.visibility = View.GONE
                            binding.tvEmpty.visibility = View.VISIBLE
                            binding.tvEmpty.text = getEmptyMessage()
                        }
                        is NotesUiState.Success -> {
                            binding.progressBar.visibility = View.GONE
                            binding.tvEmpty.visibility = View.GONE
                            binding.recyclerView.visibility = View.VISIBLE
                            adapter.submitList(state.notes)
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
                    settingsStorage.syncCardColors.collect { sync ->
                        if (adapter.syncCardColors != sync) {
                            adapter.syncCardColors = sync
                            adapter.notifyDataSetChanged()
                        }
                    }
                }
                launch {
                    settingsStorage.cardStyle.collect { style ->
                        if (adapter.cardStyle != style) {
                            adapter.cardStyle = style
                            adapter.notifyDataSetChanged()
                        }
                    }
                }
                launch {
                    settingsStorage.cardAccents.collect { accents ->
                        if (adapter.cardAccents != accents) {
                            adapter.cardAccents = accents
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
                pendingSearch?.cancel()
                viewModel.setSearchQuery(query.orEmpty())
                search.clearFocus()
                return true
            }
            override fun onQueryTextChange(newText: String?): Boolean {
                if (!updatingSearch) {
                    pendingSearch?.cancel()
                    val previousFilter = viewModel.currentFilter.value
                    val query = newText.orEmpty()
                    if (query.isBlank()) viewModel.setSearchQuery("")
                    else pendingSearch = viewLifecycleOwner.lifecycleScope.launch {
                        delay(250)
                        if (viewModel.currentFilter.value == previousFilter && viewModel.selectedNoteIds.value.isEmpty()) {
                            viewModel.setSearchQuery(query)
                        }
                    }
                }
                return true
            }
        })
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.currentFilter.collect { filter ->
                    val query = (filter as? NotesFilter.Search)?.query.orEmpty()
                    if (search.query.toString() != query) {
                        pendingSearch?.cancel()
                        updatingSearch = true
                        try { search.setQuery(query, false) } finally { updatingSearch = false }
                    }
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
        val sync = settingsStorage.syncCardColors.value
        val selected = ids.map { id ->
            if (sync) adapter.currentList.firstOrNull { it.id == id }?.let { NoteColorMetadata.accent(it.content) }
                ?: CardAccent.DEFAULT
            else settingsStorage.cardAccents.value[id] ?: CardAccent.DEFAULT
        }.distinct().singleOrNull()
        val scroll = ScrollView(context).apply { addView(list) }
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(if (sync) R.string.card_accent_sync_title else R.string.card_accent_local_title)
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
                    if (sync) applySyncedAccent(ids, accent)
                    else {
                        settingsStorage.setCardAccent(ids, accent)
                        viewModel.clearSelection()
                    }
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
                menu.findItem(R.id.action_card_accent)?.isVisible = isSelectionMode
                menu.findItem(R.id.action_sync)?.isVisible = !isSelectionMode
                menu.findItem(R.id.action_delete_selected)?.isVisible = isSelectionMode
                menu.findItem(R.id.action_clear_selection)?.isVisible = isSelectionMode
            }

            override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                return when (menuItem.itemId) {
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

    private fun setupSelectionBackHandler() {
        selectionBackCallback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                viewModel.clearSelection()
            }
        }
        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            selectionBackCallback
        )
    }

    private fun observeSelectionState() {
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.selectedNoteIds.collect { selectedIds ->
                    val isSelectionMode = selectedIds.isNotEmpty()
                    adapter.updateSelection(selectedIds)
                    selectionBackCallback.isEnabled = isSelectionMode

                    binding.boardSearch.visibility = if (isSelectionMode) View.INVISIBLE else View.VISIBLE
                    if (isSelectionMode) {
                        pendingSearch?.cancel()
                        val query = (viewModel.currentFilter.value as? NotesFilter.Search)?.query.orEmpty()
                        if (binding.boardSearch.query.toString() != query) {
                            updatingSearch = true
                            try { binding.boardSearch.setQuery(query, false) } finally { updatingSearch = false }
                        }
                        binding.boardSearch.clearFocus()
                        binding.fab.hide()
                        binding.fabNewList.hide()
                        binding.swipeRefresh.isEnabled = false
                    } else {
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

    override fun onDestroyView() {
        pendingSearch?.cancel()
        super.onDestroyView()
        _binding = null // prevent memory leaks — binding holds a reference to the View
    }
}
