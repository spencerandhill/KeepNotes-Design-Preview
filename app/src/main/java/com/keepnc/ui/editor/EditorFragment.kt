package com.keepnc.ui.editor

import android.content.ActivityNotFoundException
import android.content.Context
import android.os.Bundle
import android.text.Editable
import android.text.Selection
import android.text.Spanned
import android.text.style.ClickableSpan
import android.util.TypedValue
import android.view.GestureDetector
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import androidx.activity.OnBackPressedCallback
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.net.toUri
import androidx.core.view.MenuProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.core.widget.addTextChangedListener
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.keepnc.R
import com.keepnc.data.settings.SettingsStorage
import com.keepnc.data.settings.CardAccent
import com.keepnc.databinding.FragmentEditorBinding
import com.keepnc.ui.MarkwonFactory
import com.keepnc.ui.showCreationDate
import com.keepnc.ui.showNoteAccentPicker
import com.keepnc.ui.editor.checklist.ChecklistAdapter
import com.keepnc.ui.editor.checklist.ChecklistItem
import com.keepnc.ui.editor.checklist.ChecklistItemTouchCallback
import com.keepnc.ui.editor.checklist.ChecklistParser
import dagger.hilt.android.AndroidEntryPoint
import io.noties.markwon.ext.tasklist.TaskListSpan
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Note editor screen.
 *
 * ## Modes
 * - **Edit** (`TEXT_EDIT`, default for new notes): title input + Markdown `et_content` visible, category chip editable.
 * - **Preview** (`TEXT_PREVIEW`, default for existing text/mixed notes): Markdown rendered in `tv_preview`,
 *   title input hidden (shown in toolbar), category chip read-only, checkboxes tappable via Markwon.
 * - **Checklist** (`CHECKLIST`, default for pure task lists and new lists): single unified Google Keep-style
 *   `RecyclerView` mode with inline editing, checkbox toggling, swipe-to-indent, drag-and-drop reorder,
 *   and collapsible checked items section.
 *
 * ## Checklist features
 * - **Preview checkboxes**: rendered via [com.keepnc.ui.LargeTaskCheckboxDrawable] and tap-toggled in place.
 * - **Auto-continue** in Edit mode: pressing Enter on a task-list line (`- [ ] …` or `- [x] …`)
 *   automatically inserts `- [ ] ` on the new line.
 */
@AndroidEntryPoint
class EditorFragment : Fragment() {

    private var _binding: FragmentEditorBinding? = null
    private val binding get() = _binding!!

    private val viewModel: EditorViewModel by viewModels()

    @Inject
    lateinit var settingsStorage: SettingsStorage

    private enum class EditorMode {
        TEXT_EDIT,
        TEXT_PREVIEW,
        CHECKLIST
    }

    private var fieldsPopulated = false
    private var isExitingEditor = false
    private var editorMode = EditorMode.TEXT_EDIT
    private var startAsList = false
    private var wasRestoredFromSavedState = false
    private var restoredModeName: String? = null
    private var restoredSavedTitle: String? = null
    private var restoredSavedContent: String? = null
    private var restoredBaselineContent: String? = null

    private lateinit var checklistAdapter: ChecklistAdapter
    private lateinit var checklistTouchHelper: ItemTouchHelper

    /** Prevents the task-list auto-complete TextWatcher from triggering itself recursively. */
    private var isInsertingTaskPrefix = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentEditorBinding.inflate(inflater, container, false)
        startAsList = arguments?.getBoolean("start_as_list", false) ?: false
        if (savedInstanceState != null) {
            wasRestoredFromSavedState = true
            restoredModeName = savedInstanceState.getString(KEY_EDITOR_MODE)
            restoredSavedTitle = savedInstanceState.getString(KEY_SAVED_TITLE)
            restoredSavedContent = savedInstanceState.getString(KEY_SAVED_CONTENT)
            restoredBaselineContent = savedInstanceState.getString(KEY_BASELINE_CONTENT)
            editorMode = restoredModeName
                ?.let { name -> runCatching { EditorMode.valueOf(name) }.getOrNull() }
                ?: EditorMode.TEXT_EDIT
        } else {
            val noteId = arguments?.getLong("note_id", -1L) ?: -1L
            editorMode = when {
                startAsList -> EditorMode.CHECKLIST
                noteId != -1L -> EditorMode.TEXT_PREVIEW
                else -> EditorMode.TEXT_EDIT
            }
        }
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val noteId = arguments?.getLong("note_id", -1L) ?: -1L
        viewModel.loadNote(noteId.takeIf { it != -1L })

        setupToolbar()
        setupFabs()
        setupPreviewTap()
        setupCategoryChip()
        setupChecklistRecyclerView()
        setupTaskListAutoComplete()
        observeUiState()
        observeCategory()
        observeFavorite()
        observeDraftRestored()
        observeNoteDuplicated()
        observeFieldsOnce()
        setupChangeTracking()
        setupBackHandler()
        applyFontSize()
    }

    // =========================================================================
    // Toolbar
    // =========================================================================

    private fun setupToolbar() {
        requireActivity().addMenuProvider(object : MenuProvider {
            override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                menuInflater.inflate(R.menu.toolbar_editor_menu, menu)
            }

            override fun onPrepareMenu(menu: Menu) {
                val editing = fieldsPopulated && viewModel.uiState.value == EditorUiState.Editing && !isExitingEditor
                val changed = editing && hasSessionChanges()
                menu.findItem(R.id.action_undo_editor)?.apply {
                    isVisible = editorMode != EditorMode.TEXT_PREVIEW || changed
                    isEnabled = changed
                }
                menu.findItem(R.id.action_card_accent)?.isEnabled =
                    fieldsPopulated && viewModel.uiState.value == EditorUiState.Editing && !isExitingEditor
            }

            override fun onMenuItemSelected(menuItem: MenuItem): Boolean = when (menuItem.itemId) {
                android.R.id.home -> {
                    handleExitAttempt()
                    true
                }
                R.id.action_card_accent -> {
                    showNoteAccentPicker(binding.root, viewModel.accent, ::applyNoteAccent)
                    true
                }
                R.id.action_undo_editor -> {
                    undoSessionChanges()
                    true
                }
                else -> false
            }
        }, viewLifecycleOwner, Lifecycle.State.RESUMED)
    }

    /** Color is part of the unsaved editor session. Overview color changes remain immediate. */
    private fun applyNoteAccent(accent: CardAccent) {
        if (!viewModel.setAccent(accent)) {
            Snackbar.make(binding.root, getString(R.string.card_accent_sync_failed, 1),
                Snackbar.LENGTH_LONG).show()
            return
        }
        applyNoteAppearance()
        persistDraft()
        requireActivity().invalidateOptionsMenu()
    }

    /** Appearance is always derived from the current editor draft, never from a saved copy. */
    private fun applyNoteAppearance() {
        val colors = EditorNoteColors.resolve(binding.root, viewModel.accent)
        binding.root.setBackgroundColor(colors.background)
        binding.tvTitleLabel.setTextColor(colors.label)
        binding.tvCreated.setTextColor(colors.secondary)
        binding.etTitle.setTextColor(colors.foreground)
        binding.etTitle.setHintTextColor(colors.secondary)
        binding.etContent.setTextColor(colors.foreground)
        binding.etContent.setHintTextColor(colors.secondary)
        binding.etContent.setLinkTextColor(colors.link)
        binding.tvPreview.setTextColor(colors.foreground)
        binding.tvPreview.setLinkTextColor(colors.link)
        checklistAdapter.setNoteColors(colors)
    }

    private fun hasSessionChanges(): Boolean = viewModel.hasChanges(
        binding.etTitle.text?.toString().orEmpty(), getCurrentContent(),
        viewModel.category.value, viewModel.isFavorite.value
    )

    private fun persistDraft() {
        if (!fieldsPopulated || isExitingEditor) return
        viewModel.saveDraft(binding.etTitle.text?.toString().orEmpty(), getCurrentContent(),
            viewModel.category.value, viewModel.isFavorite.value)
    }

    /** Undo every change made since opening the note, without leaving the editor. */
    private fun undoSessionChanges() {
        if (!fieldsPopulated || isExitingEditor || !hasSessionChanges()) return
        viewModel.discardDraft()
        binding.etTitle.setText(viewModel.title.value)
        binding.etContent.setText(viewModel.content.value)
        val originalContent = viewModel.content.value
        val mode = when {
            ChecklistParser.isPureChecklist(originalContent) || (startAsList && originalContent.isBlank()) -> {
                populateChecklistFromContent(originalContent, focusFirstIfEmpty = false)
                EditorMode.CHECKLIST
            }
            editorMode == EditorMode.TEXT_PREVIEW -> EditorMode.TEXT_PREVIEW
            else -> EditorMode.TEXT_EDIT
        }
        applyMode(mode)
        viewModel.syncBaselineContent(getCurrentContent())
        requireActivity().invalidateOptionsMenu()
        // Also replaces any earlier, now stale checklist-specific undo Snackbar.
        Snackbar.make(binding.root, R.string.editor_changes_undone, Snackbar.LENGTH_SHORT).show()
    }

    /** Live-update the ActionBar title as the user types in et_title. */
    private fun setupTitleInToolbar() {
        val appCompatActivity = requireActivity() as? androidx.appcompat.app.AppCompatActivity
        val updateTitle: (String?) -> Unit = { text ->
            appCompatActivity?.supportActionBar?.title =
                text?.trim()?.ifBlank { getString(R.string.editor_title_hint) }
        }
        // Initial value
        updateTitle(binding.etTitle.text?.toString())
        // Track edits
        binding.etTitle.addTextChangedListener { editable ->
            updateTitle(editable?.toString())
            if (fieldsPopulated) {
                requireActivity().invalidateOptionsMenu()
            }
        }
    }

    private fun setupChangeTracking() {
        binding.etContent.addTextChangedListener {
            if (fieldsPopulated) {
                requireActivity().invalidateOptionsMenu()
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.category.collect {
                        if (fieldsPopulated) {
                            requireActivity().invalidateOptionsMenu()
                        }
                    }
                }
                launch {
                    viewModel.isFavorite.collect {
                        if (fieldsPopulated) {
                            requireActivity().invalidateOptionsMenu()
                        }
                    }
                }
            }
        }
    }

    // =========================================================================
    // Material 3 FABs
    // =========================================================================

    private fun setupFabs() {
        // Bottom-Left: Favorite Toggle
        binding.fabFavorite.setOnClickListener {
            viewModel.toggleFavorite()
        }

        // Bottom-Right: Overflow Actions Menu (3 dots)
        binding.fabMore.setOnClickListener {
            showActionsBottomSheet()
        }
    }

    private fun observeFavorite() {
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.isFavorite.collect { isFav ->
                    binding.fabFavorite.setImageResource(
                        if (isFav) R.drawable.ic_star_filled
                        else R.drawable.ic_star_outline
                    )
                }
            }
        }
    }

    private fun observeDraftRestored() {
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.hasRestoredDraft.collect { restored ->
                    if (restored) {
                        Snackbar.make(binding.root, R.string.editor_draft_restored, Snackbar.LENGTH_LONG)
                            .setAction(R.string.action_discard) { undoSessionChanges() }
                            .show()
                    }
                }
            }
        }
    }

    private fun observeNoteDuplicated() {
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.noteDuplicated.collect {
                    Snackbar.make(binding.root, R.string.note_duplicated, Snackbar.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun showActionsBottomSheet() {
        val isChecklistMode = editorMode == EditorMode.CHECKLIST
        val currentTitle = binding.etTitle.text?.toString() ?: ""
        val currentContent = getCurrentContent()
        val isFullChecklist = isChecklistMode || ChecklistParser.isPureChecklist(currentContent)
        val hasCheckedItems = if (isChecklistMode) checklistAdapter.hasCheckedItems() else false
        val canDuplicate = currentTitle.isNotBlank() || currentContent.isNotBlank()

        val sheet = EditorActionsBottomSheet.newInstance(
            isChecklistMode = isChecklistMode,
            isFullChecklist = isFullChecklist,
            hasCheckedItems = hasCheckedItems,
            canDuplicate = canDuplicate,
            showShareInNextcloud = settingsStorage.isShowShareInNextcloud(),
            showPreview = editorMode == EditorMode.TEXT_EDIT
        )
        sheet.onPreviewClickListener = { showMarkdownPreview() }
        sheet.onToggleCheckboxesListener = {
            toggleChecklistMode()
        }
        sheet.onEditAsMarkdownClickListener = {
            switchChecklistToMarkdown()
        }
        sheet.onUncheckAllClickListener = {
            checklistAdapter.uncheckAll()
        }
        sheet.onDeleteCheckedClickListener = {
            val previousItems = checklistAdapter.deleteCheckedItems()
            Snackbar.make(binding.root, R.string.editor_checked_deleted, Snackbar.LENGTH_LONG)
                .setAction(R.string.action_undo) {
                    checklistAdapter.setItems(
                        previousItems,
                        moveCheckedToBottom = settingsStorage.isMoveCheckedToBottom(),
                        fontSize = settingsStorage.getEditorFontSize()
                    )
                    onChecklistContentMutated()
                }
                .show()
        }
        sheet.onCategoryClickListener = {
            CategoryPickerBottomSheet
                .newInstance(viewModel.category.value)
                .show(childFragmentManager, CategoryPickerBottomSheet.TAG)
        }
        sheet.onDuplicateClickListener = {
            confirmDuplicateCurrentNote()
        }
        sheet.onShareInNextcloudClickListener = {
            openNoteSharingInBrowser()
        }
        sheet.onDeleteClickListener = {
            showDeleteConfirmationDialog()
        }
        sheet.show(childFragmentManager, EditorActionsBottomSheet.TAG)
    }

    private fun confirmDuplicateCurrentNote() {
        val currentTitle = binding.etTitle.text?.toString() ?: ""
        val currentContent = getCurrentContent()
        if (currentTitle.isBlank() && currentContent.isBlank()) return

        if (settingsStorage.isConfirmDuplicateNote()) {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.duplicate_note_title)
                .setMessage(R.string.duplicate_note_message)
                .setPositiveButton(R.string.action_duplicate) { _, _ ->
                    duplicateCurrentNote()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        } else {
            duplicateCurrentNote()
        }
    }

    private fun duplicateCurrentNote() {
        val currentTitle = binding.etTitle.text?.toString() ?: ""
        val currentContent = if (editorMode == EditorMode.CHECKLIST) {
            getCurrentContent()
        } else {
            val rawContent = binding.etContent.text?.toString() ?: ""
            val cleaned = cleanEmptyTaskLines(rawContent)
            if (cleaned != rawContent) {
                binding.etContent.setText(cleaned)
                binding.etContent.setSelection(cleaned.length)
            }
            cleaned
        }
        if (currentTitle.isBlank() && currentContent.isBlank()) return

        viewModel.duplicateCurrentNote(
            titleText = currentTitle,
            contentText = currentContent,
            categoryText = viewModel.category.value,
            favorite = viewModel.isFavorite.value,
            copySuffix = getString(R.string.duplicate_note_title_suffix),
            fallbackTitle = getString(R.string.duplicate_note_untitled_title)
        )
    }

    private fun openNoteSharingInBrowser() {
        viewLifecycleOwner.lifecycleScope.launch {
            val shareUrl = viewModel.getShareInNextcloudUrl()
            if (!isAdded || _binding == null) return@launch
            if (shareUrl == null) {
                Snackbar.make(binding.root, R.string.editor_share_unsynced, Snackbar.LENGTH_LONG).show()
                return@launch
            }
            try {
                CustomTabsIntent.Builder()
                    .setShowTitle(true)
                    .build()
                    .launchUrl(requireContext(), shareUrl.toUri())
            } catch (_: ActivityNotFoundException) {
                Snackbar.make(binding.root, R.string.editor_share_no_browser, Snackbar.LENGTH_LONG).show()
            }
        }
    }

    // =========================================================================
    // Interactive Checklist Setup & Mode Conversion
    // =========================================================================

    private fun setupChecklistRecyclerView() {
        checklistAdapter = ChecklistAdapter(
            onContentChanged = { onChecklistContentMutated() },
            onStartDrag = { holder -> checklistTouchHelper.startDrag(holder) },
            onItemRemoved = { previousItems, removedItem ->
                if (removedItem.text.isNotBlank()) {
                    Snackbar.make(binding.root, R.string.checklist_item_deleted, Snackbar.LENGTH_LONG)
                        .setAction(R.string.action_undo) {
                            checklistAdapter.setItems(
                                newItems = previousItems,
                                moveCheckedToBottom = settingsStorage.isMoveCheckedToBottom(),
                                fontSize = settingsStorage.getEditorFontSize(),
                                focusItemId = removedItem.id,
                                focusCursorPos = removedItem.text.length
                            )
                            onChecklistContentMutated()
                        }
                        .show()
                }
            }
        )
        checklistAdapter.compactRows = settingsStorage.getCardStyle() != com.keepnc.data.settings.CardStyle.CLASSIC
        checklistTouchHelper = ItemTouchHelper(ChecklistItemTouchCallback(checklistAdapter))
        binding.rvChecklist.layoutManager = LinearLayoutManager(requireContext())
        binding.rvChecklist.adapter = checklistAdapter
        checklistTouchHelper.attachToRecyclerView(binding.rvChecklist)
    }

    private fun onChecklistContentMutated() {
        if (!fieldsPopulated) return
        requireActivity().invalidateOptionsMenu()
    }

    private fun populateChecklistFromContent(markdown: String, focusFirstIfEmpty: Boolean) {
        val parsed = if (ChecklistParser.isPureChecklist(markdown)) {
            ChecklistParser.parse(markdown) { checklistAdapter.allocateId() }
        } else {
            ChecklistParser.convertPlainTextToChecklist(markdown) { checklistAdapter.allocateId() }
        }
        val items = if (parsed.isEmpty()) {
            listOf(ChecklistItem(id = checklistAdapter.allocateId(), text = ""))
        } else {
            parsed
        }
        val focusId = if (focusFirstIfEmpty && items.size == 1 && items.first().text.isEmpty()) {
            items.first().id
        } else {
            null
        }
        checklistAdapter.setItems(
            newItems = items,
            moveCheckedToBottom = settingsStorage.isMoveCheckedToBottom(),
            fontSize = settingsStorage.getEditorFontSize(),
            focusItemId = focusId,
            focusCursorPos = if (focusId != null) 0 else null
        )
    }

    private fun switchChecklistToMarkdown() {
        if (editorMode != EditorMode.CHECKLIST) return
        val markdown = ChecklistParser.serialize(
            checklistAdapter.getItems(),
            settingsStorage.isStrikethroughCheckedInMarkdown()
        )
        binding.etContent.setText(markdown)
        applyMode(EditorMode.TEXT_EDIT)
    }

    /**
     * Toggles between interactive checklist mode and plain text mode.
     */
    private fun toggleChecklistMode() {
        if (editorMode == EditorMode.CHECKLIST) {
            val previousItems = checklistAdapter.getItems()
            val plainText = ChecklistParser.convertChecklistToPlainText(previousItems)
            binding.etContent.setText(plainText)
            applyMode(EditorMode.TEXT_EDIT)
            if (previousItems.any { it.text.isNotBlank() }) {
                Snackbar.make(binding.root, R.string.editor_converted_to_text, Snackbar.LENGTH_LONG)
                    .setAction(R.string.action_undo) {
                        checklistAdapter.setItems(
                            newItems = previousItems,
                            moveCheckedToBottom = settingsStorage.isMoveCheckedToBottom(),
                            fontSize = settingsStorage.getEditorFontSize()
                        )
                        applyMode(EditorMode.CHECKLIST)
                        onChecklistContentMutated()
                    }
                    .show()
            }
        } else {
            val currentContent = binding.etContent.text?.toString() ?: ""
            populateChecklistFromContent(
                markdown = currentContent,
                focusFirstIfEmpty = currentContent.isBlank()
            )
            applyMode(EditorMode.CHECKLIST)
            onChecklistContentMutated()
        }
    }

    private fun showDeleteConfirmationDialog() {
        if (settingsStorage.isConfirmDeleteNote()) {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.delete_note_title)
                .setMessage(R.string.delete_note_message)
                .setPositiveButton(R.string.action_delete) { _, _ ->
                    isExitingEditor = true
                    viewModel.deleteNote()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        } else {
            isExitingEditor = true
            viewModel.deleteNote()
        }
    }

    // =========================================================================
    // Category Chip
    // =========================================================================

    private fun setupCategoryChip() {
        binding.chipCategory.setOnClickListener {
            if (editorMode != EditorMode.TEXT_PREVIEW) {
                CategoryPickerBottomSheet
                    .newInstance(viewModel.category.value)
                    .show(childFragmentManager, CategoryPickerBottomSheet.TAG)
            }
        }
    }

    private fun observeCategory() {
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.category.collect { category ->
                    updateCategoryChip(category)
                }
            }
        }
    }

    private fun updateCategoryChip(category: String) {
        val isReadOnly = editorMode == EditorMode.TEXT_PREVIEW
        if (category.isBlank()) {
            if (isReadOnly) {
                binding.rowCategory.visibility = View.GONE
            } else {
                binding.rowCategory.visibility = View.VISIBLE
                binding.chipCategory.text = getString(R.string.editor_add_category)
                binding.chipCategory.isClickable = true
            }
        } else {
            binding.rowCategory.visibility = View.VISIBLE
            binding.chipCategory.text = category
            binding.chipCategory.isClickable = !isReadOnly
        }
    }

    // =========================================================================
    // Preview / Edit / Checklist Mode Management
    // =========================================================================

    /** The rendered view remains available through the overflow menu while editing. */
    private fun showMarkdownPreview() {
        if (editorMode != EditorMode.TEXT_EDIT || !fieldsPopulated || isExitingEditor) return
        persistDraft()
        applyMode(EditorMode.TEXT_PREVIEW)
    }

    /** A single tap opens the existing editor, without changing Markdown or its metadata. */
    private fun enterTextEdit(cursor: Int) {
        if (editorMode != EditorMode.TEXT_PREVIEW || !fieldsPopulated || isExitingEditor) return
        applyMode(EditorMode.TEXT_EDIT)
        val input = binding.etContent
        input.requestFocus()
        input.setSelection(cursor.coerceIn(0, input.length()))
        input.doOnLayout {
            input.post {
                if (_binding?.etContent === input && editorMode == EditorMode.TEXT_EDIT && input.hasFocus()) {
                    input.bringPointIntoView(input.selectionStart.coerceAtLeast(0))
                    ViewCompat.getWindowInsetsController(input)?.show(WindowInsetsCompat.Type.ime())
                }
            }
        }
    }

    private fun applyMode(mode: EditorMode) {
        editorMode = mode
        binding.tvCreated.showCreationDate(viewModel.creationTime, includeLabel = true)
        applyNoteAppearance()
        when (mode) {
            EditorMode.CHECKLIST -> {
                binding.scrollContent.visibility = View.GONE
                binding.scrollPreview.visibility = View.GONE
                binding.titleContainer.visibility = View.VISIBLE
                binding.rvChecklist.visibility = View.VISIBLE
                updateCategoryChip(viewModel.category.value)
            }
            EditorMode.TEXT_PREVIEW -> {
                val rawContent = binding.etContent.text?.toString() ?: ""
                val cleanedContent = cleanEmptyTaskLines(rawContent)
                if (cleanedContent != rawContent) {
                    binding.etContent.setText(cleanedContent)
                }

                val contentToRender = PreviewCursor.body(cleanedContent, binding.etTitle.text?.toString().orEmpty()).markdown

                renderMarkdownWithLargeCheckboxes(contentToRender)

                binding.titleContainer.visibility = View.GONE
                binding.scrollContent.visibility = View.GONE
                binding.rvChecklist.visibility = View.GONE
                binding.scrollPreview.visibility = View.VISIBLE
                updateCategoryChip(viewModel.category.value)
                hideKeyboard()
            }
            EditorMode.TEXT_EDIT -> {
                binding.scrollPreview.visibility = View.GONE
                binding.rvChecklist.visibility = View.GONE
                binding.titleContainer.visibility = View.VISIBLE
                binding.scrollContent.visibility = View.VISIBLE
                updateCategoryChip(viewModel.category.value)
            }
        }
        requireActivity().invalidateOptionsMenu()
    }

    // =========================================================================
    // Markdown rendering with interactive checkboxes
    // =========================================================================

    private fun applyFontSize() {
        val fontSize = settingsStorage.getEditorFontSize()
        binding.etContent.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSize.editorContentSp)
        binding.tvPreview.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSize.editorContentSp)
        if (::checklistAdapter.isInitialized) {
            checklistAdapter.updateSettings(
                moveCheckedToBottom = settingsStorage.isMoveCheckedToBottom(),
                fontSize = fontSize
            )
        }
    }

    private fun renderMarkdownWithLargeCheckboxes(content: String) {
        val formattedContent = MarkwonFactory.formatChecklistStrikethrough(content)
        val fontSize = settingsStorage.getEditorFontSize()

        val markwon = MarkwonFactory.createForEditor(requireContext(), fontSize.editorCheckboxDp)
        markwon.setMarkdown(binding.tvPreview, formattedContent)

    }

    /**
     * GestureDetector distinguishes deliberate taps from scrolling, long presses and canceled
     * gestures. TextView's click action also permits keyboard/accessibility activation.
     */
    private fun setupPreviewTap() {
        val preview = binding.tvPreview
        var tappedOffset: Int? = null
        preview.setOnClickListener {
            val raw = binding.etContent.text?.toString().orEmpty()
            val cursor = tappedOffset?.let { offset ->
                PreviewCursor.sourceOffset(raw, binding.etTitle.text?.toString().orEmpty(),
                    preview.text.toString(), offset)
            } ?: raw.length
            tappedOffset = null
            enterTextEdit(cursor)
        }
        preview.isFocusable = true
        val detector = GestureDetector(requireContext(), object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (editorMode != EditorMode.TEXT_PREVIEW || !fieldsPopulated || isExitingEditor) return false
                val layout = preview.layout
                if (layout != null && layout.lineCount > 0) {
                    val x = e.x - preview.totalPaddingLeft + preview.scrollX
                    val y = e.y - preview.totalPaddingTop + preview.scrollY
                    if (y >= 0f && y < layout.height) {
                        val line = layout.getLineForVertical(y.toInt())
                        val offset = layout.getOffsetForHorizontal(line, x)
                        val text = preview.text as? Spanned
                        if (text != null) {
                            // Explicitly dispatch only taps inside the actual link, not blank space after a line.
                            val link = text.getSpans(layout.getLineStart(line), layout.getLineEnd(line), ClickableSpan::class.java)
                                .firstOrNull { span ->
                                    val start = maxOf(text.getSpanStart(span), layout.getLineStart(line))
                                    val end = minOf(text.getSpanEnd(span), layout.getLineEnd(line))
                                    start < end && x >= layout.getLineLeft(line) && x <= layout.getLineRight(line) &&
                                        x >= minOf(layout.getPrimaryHorizontal(start), layout.getPrimaryHorizontal(end)) &&
                                        x <= maxOf(layout.getPrimaryHorizontal(start), layout.getPrimaryHorizontal(end))
                                }
                            if (link != null) {
                                link.onClick(preview)
                                return true
                            }
                            if (handleCheckboxTouch(text, layout, line, x)) return true
                        }
                        tappedOffset = offset
                    } else {
                        // A title-only or short note has a full-height blank content area too.
                        tappedOffset = if (y < 0) 0 else preview.text.length
                    }
                } else {
                    tappedOffset = preview.text.length
                }
                preview.performClick()
                return true
            }
        })
        preview.setOnTouchListener { _, event ->
            detector.onTouchEvent(event)
            true
        }
    }

    private fun handleCheckboxTouch(text: Spanned, layout: android.text.Layout, line: Int, x: Float): Boolean {
        val lineStart = layout.getLineStart(line)
        val lineEnd = layout.getLineEnd(line)
        // The checkbox is drawn on the first line of its task, not on wrapped task text.
        val tappedSpan = text.getSpans(lineStart, lineEnd, TaskListSpan::class.java)
            .filter { text.getSpanStart(it) in lineStart until lineEnd }
            .maxByOrNull { text.getSpanStart(it) } ?: return false
        val margin = (settingsStorage.getEditorFontSize().editorCheckboxDp + 16f) * resources.displayMetrics.density
        val textStart = layout.getPrimaryHorizontal(text.getSpanStart(tappedSpan))
        if (!PreviewCursor.inCheckboxMargin(x, textStart, layout.getParagraphDirection(line), margin)) return false
        val allTaskSpans = text.getSpans(0, text.length, TaskListSpan::class.java)
            .sortedBy { text.getSpanStart(it) }
        val index = allTaskSpans.indexOf(tappedSpan)
        if (index < 0) return false
        toggleTaskAtIndex(index)
        return true
    }

    private fun toggleTaskAtIndex(targetIndex: Int) {
        val fullContent = binding.etContent.text?.toString() ?: return
        val taskRegex = Regex("""^(\s*[-*+]\s*\[)([ xX])(\]\s*)(.*)$""", RegexOption.MULTILINE)
        var count = 0

        val newContent = taskRegex.replace(fullContent) { matchResult ->
            if (count == targetIndex) {
                count++
                val prefix = matchResult.groupValues[1]
                val current = matchResult.groupValues[2]
                val suffix = matchResult.groupValues[3]
                val body = matchResult.groupValues[4]
                val isCurrentlyChecked = current.trim().isNotEmpty()
                val trimmed = body.trim()

                if (isCurrentlyChecked) {
                    // Was checked [x] -> uncheck to [ ] and remove ~~strikethrough~~ if present
                    val cleanBody = if (trimmed.startsWith("~~") && trimmed.endsWith("~~") && trimmed.length >= 4) {
                        trimmed.substring(2, trimmed.length - 2).trim()
                    } else {
                        body
                    }
                    "${prefix} $suffix$cleanBody"
                } else {
                    // Was unchecked [ ] -> check to [x] and add ~~strikethrough~~ if enabled
                    val cleanBody = if (trimmed.startsWith("~~") && trimmed.endsWith("~~") && trimmed.length >= 4) {
                        trimmed.substring(2, trimmed.length - 2).trim()
                    } else {
                        body.trim()
                    }
                    if (settingsStorage.isStrikethroughCheckedInMarkdown()) {
                        "${prefix}x$suffix~~$cleanBody~~"
                    } else {
                        "${prefix}x$suffix$cleanBody"
                    }
                }
            } else {
                count++
                matchResult.value
            }
        }

        binding.etContent.setText(newContent)

        persistDraft()
        requireActivity().invalidateOptionsMenu()

        val contentToRender = PreviewCursor.body(newContent, binding.etTitle.text?.toString().orEmpty()).markdown

        renderMarkdownWithLargeCheckboxes(contentToRender)
    }

    // =========================================================================
    // Auto-continue checklist on Enter in Edit mode
    // =========================================================================

    private fun setupTaskListAutoComplete() {
        var isNewlineInserted = false
        var newlinePos = -1

        binding.etContent.addTextChangedListener(
            beforeTextChanged = { _, _, _, _ -> },
            onTextChanged = { s, start, before, count ->
                if (isInsertingTaskPrefix) return@addTextChangedListener
                // Detect when a single newline character was typed or inserted
                if (count == 1 && before == 0 && s?.getOrNull(start) == '\n') {
                    isNewlineInserted = true
                    newlinePos = start
                } else {
                    isNewlineInserted = false
                    newlinePos = -1
                }
            },
            afterTextChanged = { s: Editable? ->
                if (s == null || isInsertingTaskPrefix) return@addTextChangedListener

                if (!isNewlineInserted || newlinePos < 0 || newlinePos >= s.length || s[newlinePos] != '\n') {
                    return@addTextChangedListener
                }

                isNewlineInserted = false
                val pos = newlinePos
                newlinePos = -1

                // Line before newline: from character after preceding '\n' up to pos
                val lineStart = s.lastIndexOf('\n', pos - 1).let { if (it == -1) 0 else it + 1 }
                val lineBefore = s.subSequence(lineStart, pos).toString()

                // Line after newline: from pos + 1 up to next '\n' (or end of text)
                val lineEnd = s.indexOf('\n', pos + 1).let { if (it == -1) s.length else it }
                val lineAfter = s.subSequence(pos + 1, lineEnd).toString()

                val taskRegex = Regex("""^(\s*)[-*]\s*\[[ xX]?\]\s*(.*)$""")
                val emptyTaskRegex = Regex("""^(\s*)[-*]\s*\[[ xX]?\]\s*$""")

                val matchBefore = taskRegex.find(lineBefore)
                val matchAfter = taskRegex.find(lineAfter)

                when {
                    // Case 1: Pressed Enter at the START of an existing checklist item:
                    // e.g. cursor was at "|- [ ] Item 2".
                    // lineBefore is blank (the newly inserted line before Item 2), lineAfter is "- [ ] Item 2".
                    lineBefore.isBlank() && matchAfter != null -> {
                        val indent = matchAfter.groupValues[1]
                        val prefix = "$indent- [ ] "
                        isInsertingTaskPrefix = true
                        s.replace(lineStart, pos, prefix)
                        val targetCursor = lineStart + prefix.length
                        Selection.setSelection(s, targetCursor)
                        binding.etContent.post {
                            binding.etContent.setSelection(targetCursor)
                        }
                        isInsertingTaskPrefix = false
                    }

                    // Case 2: Pressed Enter on an EMPTY checklist item (e.g. "- [ ] " with no text) to exit checklist:
                    matchBefore != null && emptyTaskRegex.matches(lineBefore) && lineAfter.isEmpty() -> {
                        isInsertingTaskPrefix = true
                        s.delete(lineStart, pos)
                        isInsertingTaskPrefix = false
                    }

                    // Case 3: Pressed Enter right after "- [ ] " before existing text (e.g. "- [ ] |Item 2"):
                    // Splits the item into a new empty item above and keeps the item below.
                    matchBefore != null && emptyTaskRegex.matches(lineBefore) && lineAfter.isNotEmpty() -> {
                        val indent = matchBefore.groupValues[1]
                        val prefix = "$indent- [ ] "
                        isInsertingTaskPrefix = true
                        s.insert(pos + 1, prefix)
                        val targetCursor = pos
                        Selection.setSelection(s, targetCursor)
                        binding.etContent.post {
                            binding.etContent.setSelection(targetCursor)
                        }
                        isInsertingTaskPrefix = false
                    }

                    // Case 4: Pressed Enter at the end of (or within) a checklist item with text:
                    // e.g. "- [ ] Item 1|" -> user presses Enter.
                    matchBefore != null -> {
                        val indent = matchBefore.groupValues[1]
                        val prefix = "$indent- [ ] "
                        isInsertingTaskPrefix = true
                        s.insert(pos + 1, prefix)
                        val targetCursor = pos + 1 + prefix.length
                        Selection.setSelection(s, targetCursor)
                        binding.etContent.post {
                            binding.etContent.setSelection(targetCursor)
                        }
                        isInsertingTaskPrefix = false
                    }
                }
            }
        )
    }

    // =========================================================================
    // Observers
    // =========================================================================

    private fun observeUiState() {
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state ->
                    when (state) {
                        is EditorUiState.Loading -> {
                            binding.progressBar.visibility    = View.VISIBLE
                            binding.titleContainer.visibility = View.GONE
                            binding.rowCategory.visibility    = View.GONE
                            binding.scrollContent.visibility  = View.GONE
                            binding.scrollPreview.visibility  = View.GONE
                            binding.rvChecklist.visibility    = View.GONE
                            binding.tvCreated.visibility      = View.GONE
                        }
                        is EditorUiState.Editing -> {
                            binding.progressBar.visibility = View.GONE
                            if (fieldsPopulated) {
                                if (isExitingEditor) {
                                    // Duplicate saves in place. Refresh the actual persisted snapshot
                                    // before accepting input, even if a concurrent edit was retained.
                                    binding.etTitle.setText(viewModel.title.value)
                                    val body = viewModel.content.value
                                    binding.etContent.setText(body)
                                    if (editorMode == EditorMode.CHECKLIST) {
                                        if (ChecklistParser.isPureChecklist(body) || body.isBlank()) {
                                            populateChecklistFromContent(body, focusFirstIfEmpty = false)
                                        } else {
                                            editorMode = EditorMode.TEXT_EDIT
                                        }
                                    }
                                }
                                binding.etTitle.isEnabled = true
                                binding.etContent.isEnabled = true
                                binding.fabFavorite.isEnabled = true
                                binding.fabMore.isEnabled = true
                                checklistAdapter.setEditingEnabled(true)
                                applyMode(editorMode)
                                applyNoteAppearance()
                                if (isExitingEditor && !viewModel.hasChanges(
                                        viewModel.title.value, viewModel.content.value,
                                        viewModel.category.value, viewModel.isFavorite.value
                                    )) {
                                    viewModel.syncBaselineContent(getCurrentContent())
                                }
                                isExitingEditor = false
                            }
                            requireActivity().invalidateOptionsMenu()
                        }
                        is EditorUiState.Saving -> {
                            isExitingEditor = true
                            binding.progressBar.visibility = View.VISIBLE
                            binding.etTitle.isEnabled = false
                            binding.etContent.isEnabled = false
                            binding.fabFavorite.isEnabled = false
                            binding.fabMore.isEnabled = false
                            checklistAdapter.setEditingEnabled(false)
                        }
                        is EditorUiState.Saved  -> {
                            isExitingEditor = true
                            findNavController().popBackStack()
                        }
                        is EditorUiState.Error  -> {
                            binding.progressBar.visibility = View.GONE
                            val text = if (state.messageRes != null) {
                                getString(state.messageRes)
                            } else {
                                state.message ?: getString(R.string.error_generic)
                            }
                            Snackbar.make(binding.root, text, Snackbar.LENGTH_LONG).show()
                            if (fieldsPopulated) {
                                viewModel.resumeEditing()
                            }
                        }
                    }
                }
            }
        }
    }

    private fun observeFieldsOnce() {
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state ->
                    if (state is EditorUiState.Editing && !fieldsPopulated) {
                        fieldsPopulated = true

                        binding.etTitle.setText(restoredSavedTitle ?: viewModel.title.value)
                        val sourceContent = restoredSavedContent ?: viewModel.content.value
                        binding.etContent.setText(sourceContent)
                        val noteId = arguments?.getLong("note_id", -1L) ?: -1L
                        val targetMode = restoredModeName
                            ?.let { name -> runCatching { EditorMode.valueOf(name) }.getOrNull() }
                            ?: when {
                                startAsList -> EditorMode.CHECKLIST
                                ChecklistParser.isPureChecklist(sourceContent) -> EditorMode.CHECKLIST
                                noteId != -1L -> EditorMode.TEXT_PREVIEW
                                else -> EditorMode.TEXT_EDIT
                            }

                        if (targetMode == EditorMode.CHECKLIST) {
                            populateChecklistFromContent(
                                markdown = sourceContent,
                                focusFirstIfEmpty = startAsList && sourceContent.isBlank()
                            )
                        }
                        restoredModeName = null
                        restoredSavedTitle = null
                        restoredSavedContent = null

                        setupTitleInToolbar()
                        applyMode(targetMode)

                        val savedBaseline = restoredBaselineContent
                        if (savedBaseline != null) {
                            viewModel.syncBaselineContent(savedBaseline)
                        } else if (!viewModel.hasRestoredDraft.value && !wasRestoredFromSavedState) {
                            viewModel.syncBaselineContent(getCurrentContent())
                        }
                        restoredBaselineContent = null
                        requireActivity().invalidateOptionsMenu()
                    }
                }
            }
        }
    }

    // =========================================================================
    // Back press / save
    // =========================================================================

    private fun getCurrentContent(): String =
        if (editorMode == EditorMode.CHECKLIST) {
            ChecklistParser.serialize(
                checklistAdapter.getItems(),
                settingsStorage.isStrikethroughCheckedInMarkdown()
            )
        } else {
            cleanEmptyTaskLines(binding.etContent.text?.toString() ?: "")
        }

    private fun setupBackHandler() {
        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    handleExitAttempt()
                }
            }
        )
    }

    private fun handleExitAttempt() {
        if (isExitingEditor) return
        if (!fieldsPopulated) {
            isExitingEditor = true
            findNavController().popBackStack()
            return
        }
        if (viewModel.uiState.value != EditorUiState.Editing) return
        isExitingEditor = true
        viewModel.saveNote(
            titleText = binding.etTitle.text?.toString().orEmpty(),
            contentText = getCurrentContent(),
            categoryText = viewModel.category.value,
            favorite = viewModel.isFavorite.value
        )
    }

    /**
     * Strips empty checklist items (e.g. "- [ ]", "- [ ]  ", "  - [x]") from text.
     */
    private fun cleanEmptyTaskLines(text: String): String {
        val emptyTaskRegex = Regex("""^\s*[-*]\s*\[[ xX]?\]\s*$""")
        return text.lines()
            .filterNot { emptyTaskRegex.matches(it) }
            .joinToString("\n")
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private fun hideKeyboard() {
        val imm = requireContext()
            .getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(binding.root.windowToken, 0)
    }

    override fun onPause() {
        // Rotation, switching apps and dialogs do not close the editor session.
        // Persist a recovery draft, leaving the undo baseline unchanged.
        persistDraft()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_EDITOR_MODE, editorMode.name)
        outState.putString(KEY_SAVED_TITLE, binding.etTitle.text?.toString())
        outState.putString(KEY_SAVED_CONTENT, getCurrentContent())
        if (fieldsPopulated) {
            outState.putString(KEY_BASELINE_CONTENT, viewModel.getBaselineContent())
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        fieldsPopulated = false
        _binding = null
    }

    companion object {
        private const val KEY_EDITOR_MODE = "editor_mode"
        private const val KEY_SAVED_TITLE = "saved_title"
        private const val KEY_SAVED_CONTENT = "saved_content"
        private const val KEY_BASELINE_CONTENT = "baseline_content"
    }
}
