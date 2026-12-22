package com.keepnc.ui.editor.checklist

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.Paint
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.keepnc.R
import com.keepnc.data.settings.FontSizePreset
import com.keepnc.databinding.ItemChecklistAddBinding
import com.keepnc.databinding.ItemChecklistCheckedHeaderBinding
import com.keepnc.databinding.ItemChecklistRowBinding
import com.keepnc.ui.editor.EditorNoteColors

/**
 * Interactive Google Keep-style RecyclerView adapter for Markdown checklists.
 *
 * Updates item text in-place without rebinding ViewHolders on every keystroke so
 * EditText cursor position, selection, and IME composition remain uninterrupted.
 */
class ChecklistAdapter(
    private val onContentChanged: () -> Unit,
    private val onStartDrag: (RecyclerView.ViewHolder) -> Unit,
    private val onItemRemoved: (previousItems: List<ChecklistItem>, removedItem: ChecklistItem) -> Unit = { _, _ -> }
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    var compactRows: Boolean = true

    private var items: MutableList<ChecklistItem> = mutableListOf()
    private var rows: MutableList<ChecklistRow> = mutableListOf()

    var moveCheckedToBottom: Boolean = true
        private set
    var fontSize: FontSizePreset = FontSizePreset.DEFAULT
        private set
    var isEditingEnabled: Boolean = true
        private set

    private var noteColors: EditorNoteColors? = null

    private var isCheckedExpanded: Boolean = true
    private var nextGeneratedId: Long = 1L

    private var draggedItemId: Long? = null
    private var draggedSubtree: List<ChecklistItem> = emptyList()

    private var pendingFocusItemId: Long? = null
    private var pendingFocusCursorPos: Int? = null

    init {
        setHasStableIds(true)
    }

    fun allocateId(): Long = nextGeneratedId++

    fun setItems(
        newItems: List<ChecklistItem>,
        moveCheckedToBottom: Boolean,
        fontSize: FontSizePreset = this.fontSize,
        focusItemId: Long? = null,
        focusCursorPos: Int? = null
    ) {
        this.moveCheckedToBottom = moveCheckedToBottom
        this.fontSize = fontSize
        val maxExistingId = newItems.maxOfOrNull { it.id } ?: 0L
        if (nextGeneratedId <= maxExistingId) {
            nextGeneratedId = maxExistingId + 1L
        }
        items = if (moveCheckedToBottom) {
            ChecklistOperations.reorganizeForCheckedSection(newItems).toMutableList()
        } else {
            ChecklistOperations.normalizeIndents(newItems).toMutableList()
        }
        pendingFocusItemId = focusItemId
        pendingFocusCursorPos = focusCursorPos
        rebuildRows()
        notifyDataSetChanged()
    }

    fun updateSettings(moveCheckedToBottom: Boolean, fontSize: FontSizePreset) {
        val orderChanged = this.moveCheckedToBottom != moveCheckedToBottom
        val fontChanged = this.fontSize != fontSize
        this.moveCheckedToBottom = moveCheckedToBottom
        this.fontSize = fontSize
        if (orderChanged) {
            items = if (moveCheckedToBottom) {
                ChecklistOperations.reorganizeForCheckedSection(items).toMutableList()
            } else {
                ChecklistOperations.normalizeIndents(items).toMutableList()
            }
            rebuildRows()
            notifyDataSetChanged()
        } else if (fontChanged) {
            notifyDataSetChanged()
        }
    }

    /** Update appearance only; never reset row text, focus, selection or IME composition. */
    internal fun setNoteColors(colors: EditorNoteColors) {
        if (noteColors == colors) return
        noteColors = colors
        notifyItemRangeChanged(0, itemCount, PAYLOAD_NOTE_COLOR)
    }

    fun setEditingEnabled(enabled: Boolean) {
        if (isEditingEnabled == enabled) return
        isEditingEnabled = enabled
        notifyDataSetChanged()
    }

    fun getItems(): List<ChecklistItem> {
        if (draggedItemId == null || draggedSubtree.isEmpty()) {
            return items.toList()
        }
        val parentIdx = items.indexOfFirst { it.id == draggedItemId }
        if (parentIdx == -1) return items.toList()
        return buildList(items.size + draggedSubtree.size) {
            addAll(items.subList(0, parentIdx + 1))
            addAll(draggedSubtree)
            addAll(items.subList(parentIdx + 1, items.size))
        }
    }

    fun hasCheckedItems(): Boolean = getItems().any { it.isChecked }

    fun toggleItemChecked(itemId: Long) {
        items = ChecklistOperations.toggleChecked(items, itemId, moveCheckedToBottom).toMutableList()
        rebuildRows()
        notifyDataSetChanged()
        onContentChanged()
    }

    fun swipeIndent(itemId: Long, delta: Int): Boolean {
        val updated = if (delta > 0) {
            ChecklistOperations.indentItem(items, itemId)
        } else {
            ChecklistOperations.unindentItem(items, itemId)
        }
        if (updated == items) return false
        items = updated.toMutableList()
        rebuildRows()
        notifyDataSetChanged()
        onContentChanged()
        return true
    }

    fun canIndent(itemId: Long, delta: Int): Boolean {
        val updated = if (delta > 0) {
            ChecklistOperations.indentItem(items, itemId)
        } else {
            ChecklistOperations.unindentItem(items, itemId)
        }
        return updated != items
    }

    fun uncheckAll() {
        val updated = ChecklistOperations.uncheckAll(getItems())
        items = if (moveCheckedToBottom) {
            ChecklistOperations.reorganizeForCheckedSection(updated).toMutableList()
        } else {
            updated.toMutableList()
        }
        rebuildRows()
        notifyDataSetChanged()
        onContentChanged()
    }

    fun deleteCheckedItems(): List<ChecklistItem> {
        val previous = getItems()
        val remaining = ChecklistOperations.deleteChecked(previous)
        items = if (remaining.isEmpty()) {
            mutableListOf(ChecklistItem(id = allocateId(), text = "", isChecked = false, indent = 0))
        } else {
            remaining.toMutableList()
        }
        rebuildRows()
        notifyDataSetChanged()
        onContentChanged()
        return previous
    }

    fun addEmptyItemToActiveEnd(focus: Boolean = true) {
        val newItem = ChecklistItem(id = allocateId(), text = "", isChecked = false, indent = 0)
        val insertIndex = if (moveCheckedToBottom) {
            val firstChecked = items.indexOfFirst { it.indent == 0 && it.isChecked }
            if (firstChecked == -1) items.size else firstChecked
        } else {
            items.size
        }
        items.add(insertIndex, newItem)
        if (focus) {
            pendingFocusItemId = newItem.id
            pendingFocusCursorPos = 0
        }
        rebuildRows()
        notifyDataSetChanged()
        onContentChanged()
    }

    fun getItemAtRow(position: Int): ChecklistItem? =
        (rows.getOrNull(position) as? ChecklistRow.Item)?.item

    // -----------------------------------------------------------------------
    // Drag-and-drop with subtree collapsing
    // -----------------------------------------------------------------------

    fun beginDrag(rowPosition: Int) {
        val row = rows.getOrNull(rowPosition) as? ChecklistRow.Item ?: return
        val parentId = row.item.id
        val itemIndex = items.indexOfFirst { it.id == parentId }
        if (itemIndex == -1) return

        val endIndex = ChecklistOperations.subtreeEndIndex(items, itemIndex)
        draggedItemId = parentId
        if (endIndex > itemIndex + 1) {
            draggedSubtree = items.subList(itemIndex + 1, endIndex).toList()
            repeat(endIndex - (itemIndex + 1)) {
                items.removeAt(itemIndex + 1)
            }
            rebuildRows()
            notifyItemRangeRemoved(rowPosition + 1, draggedSubtree.size)
            notifyItemChanged(rowPosition)
        } else {
            draggedSubtree = emptyList()
        }
    }

    fun canMoveRow(fromPos: Int, toPos: Int): Boolean {
        val fromRow = rows.getOrNull(fromPos) as? ChecklistRow.Item ?: return false
        val toRow = rows.getOrNull(toPos) as? ChecklistRow.Item ?: return false
        if (moveCheckedToBottom) {
            val fromChecked = isItemInCheckedSection(fromRow.item)
            val toChecked = isItemInCheckedSection(toRow.item)
            if (fromChecked != toChecked) return false
        }
        return true
    }

    fun onRowMoved(fromPos: Int, toPos: Int): Boolean {
        if (!canMoveRow(fromPos, toPos)) return false
        val fromRow = rows[fromPos] as ChecklistRow.Item
        val toRow = rows[toPos] as ChecklistRow.Item

        val fromItemIdx = items.indexOfFirst { it.id == fromRow.item.id }
        val toItemIdx = items.indexOfFirst { it.id == toRow.item.id }
        if (fromItemIdx == -1 || toItemIdx == -1) return false

        val movedItem = items.removeAt(fromItemIdx)
        items.add(toItemIdx, movedItem)

        val movedRow = rows.removeAt(fromPos)
        rows.add(toPos, movedRow)

        notifyItemMoved(fromPos, toPos)
        return true
    }

    fun endDrag() {
        val parentId = draggedItemId ?: return
        val subtree = draggedSubtree
        draggedItemId = null
        draggedSubtree = emptyList()

        val parentIdx = items.indexOfFirst { it.id == parentId }
        if (parentIdx != -1) {
            val prevIndent = if (parentIdx > 0) items[parentIdx - 1].indent else -1
            val maxAllowedRoot = minOf(prevIndent + 1, ChecklistConstants.MAX_INDENT)
            val parent = items[parentIdx]
            val clampedRootIndent = parent.indent.coerceIn(0, maxAllowedRoot)
            val delta = clampedRootIndent - parent.indent
            items[parentIdx] = parent.copy(indent = clampedRootIndent)

            if (subtree.isNotEmpty()) {
                val adjustedSubtree = subtree.map { child ->
                    child.copy(
                        indent = (child.indent + delta).coerceIn(0, ChecklistConstants.MAX_INDENT)
                    )
                }
                items.addAll(parentIdx + 1, adjustedSubtree)
            }
        }

        items = if (moveCheckedToBottom) {
            ChecklistOperations.reorganizeForCheckedSection(items).toMutableList()
        } else {
            ChecklistOperations.normalizeIndents(items).toMutableList()
        }
        rebuildRows()
        notifyDataSetChanged()
        onContentChanged()
    }

    private fun isItemInCheckedSection(item: ChecklistItem): Boolean {
        val idx = items.indexOfFirst { it.id == item.id }
        if (idx == -1) return item.isChecked
        var rootIdx = idx
        while (rootIdx > 0 && items[rootIdx].indent > 0) {
            rootIdx--
        }
        return items[rootIdx].isChecked
    }

    // -----------------------------------------------------------------------
    // Row construction
    // -----------------------------------------------------------------------

    private fun rebuildRows() {
        val newRows = mutableListOf<ChecklistRow>()
        val hiddenCount = if (draggedItemId != null) draggedSubtree.size else 0

        if (!moveCheckedToBottom) {
            items.forEach { item ->
                val badge = if (item.id == draggedItemId) hiddenCount else 0
                newRows.add(ChecklistRow.Item(item, badge))
            }
            newRows.add(ChecklistRow.AddItemFooter)
        } else {
            val firstCheckedIdx = items.indexOfFirst { it.indent == 0 && it.isChecked }
            val activeItems = if (firstCheckedIdx == -1) items else items.subList(0, firstCheckedIdx)
            val checkedItems = if (firstCheckedIdx == -1) emptyList() else items.subList(firstCheckedIdx, items.size)

            activeItems.forEach { item ->
                val badge = if (item.id == draggedItemId) hiddenCount else 0
                newRows.add(ChecklistRow.Item(item, badge))
            }
            newRows.add(ChecklistRow.AddItemFooter)

            if (checkedItems.isNotEmpty()) {
                val totalCheckedCount = checkedItems.size +
                    if (draggedItemId != null && checkedItems.any { it.id == draggedItemId }) hiddenCount else 0
                newRows.add(ChecklistRow.CheckedHeader(totalCheckedCount, isCheckedExpanded))
                if (isCheckedExpanded) {
                    checkedItems.forEach { item ->
                        val badge = if (item.id == draggedItemId) hiddenCount else 0
                        newRows.add(ChecklistRow.Item(item, badge))
                    }
                }
            }
        }

        rows = newRows
    }

    // -----------------------------------------------------------------------
    // RecyclerView.Adapter overrides
    // -----------------------------------------------------------------------

    override fun getItemCount(): Int = rows.size

    override fun getItemViewType(position: Int): Int = when (rows[position]) {
        is ChecklistRow.Item -> VIEW_TYPE_ITEM
        is ChecklistRow.AddItemFooter -> VIEW_TYPE_ADD
        is ChecklistRow.CheckedHeader -> VIEW_TYPE_CHECKED_HEADER
    }

    override fun getItemId(position: Int): Long = when (val row = rows[position]) {
        is ChecklistRow.Item -> row.item.id
        is ChecklistRow.AddItemFooter -> ID_ADD_FOOTER
        is ChecklistRow.CheckedHeader -> ID_CHECKED_HEADER
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_TYPE_ITEM -> ItemViewHolder(ItemChecklistRowBinding.inflate(inflater, parent, false))
            VIEW_TYPE_ADD -> AddViewHolder(ItemChecklistAddBinding.inflate(inflater, parent, false))
            VIEW_TYPE_CHECKED_HEADER -> CheckedHeaderViewHolder(
                ItemChecklistCheckedHeaderBinding.inflate(inflater, parent, false)
            )
            else -> error("Unknown viewType: $viewType")
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is ChecklistRow.Item -> (holder as ItemViewHolder).bind(row)
            is ChecklistRow.AddItemFooter -> (holder as AddViewHolder).bind()
            is ChecklistRow.CheckedHeader -> (holder as CheckedHeaderViewHolder).bind(row)
        }
        applyNoteColors(holder)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.all { it === PAYLOAD_NOTE_COLOR }) {
            applyNoteColors(holder)
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    private fun applyNoteColors(holder: RecyclerView.ViewHolder) {
        val colors = noteColors ?: return
        when (holder) {
            is ItemViewHolder -> holder.applyNoteColors(colors)
            is AddViewHolder -> holder.applyNoteColors(colors)
            is CheckedHeaderViewHolder -> holder.applyNoteColors(colors)
        }
    }

    // -----------------------------------------------------------------------
    // Structural item actions from keyboard / buttons
    // -----------------------------------------------------------------------

    private fun insertNewItemAfter(sourceItemId: Long, beforeText: String, afterText: String) {
        val idx = items.indexOfFirst { it.id == sourceItemId }
        if (idx == -1) return
        val source = items[idx]
        items[idx] = source.copy(text = beforeText)

        val newItem = ChecklistItem(
            id = allocateId(),
            text = afterText,
            isChecked = source.isChecked,
            indent = source.indent
        )
        items.add(idx + 1, newItem)
        pendingFocusItemId = newItem.id
        pendingFocusCursorPos = 0
        rebuildRows()
        notifyDataSetChanged()
        onContentChanged()
    }

    private fun handleBackspaceAtStart(itemId: Long) {
        val idx = items.indexOfFirst { it.id == itemId }
        if (idx == -1) return
        val item = items[idx]

        if (item.indent > 0) {
            items = ChecklistOperations.unindentItem(items, itemId).toMutableList()
            pendingFocusItemId = itemId
            pendingFocusCursorPos = 0
            rebuildRows()
            notifyDataSetChanged()
            onContentChanged()
            return
        }

        if (items.size <= 1) return
        if (idx == 0) return

        val prev = items[idx - 1]
        if (moveCheckedToBottom && isItemInCheckedSection(item) != isItemInCheckedSection(prev)) {
            if (item.text.isEmpty()) {
                items.removeAt(idx)
                items = ChecklistOperations.normalizeIndents(items).toMutableList()
                pendingFocusItemId = prev.id
                pendingFocusCursorPos = prev.text.length
                rebuildRows()
                notifyDataSetChanged()
                onContentChanged()
            }
            return
        }

        val joinCursor = prev.text.length
        val mergedText = prev.text + item.text
        items[idx - 1] = prev.copy(text = mergedText)
        items.removeAt(idx)
        items = ChecklistOperations.normalizeIndents(items).toMutableList()
        pendingFocusItemId = prev.id
        pendingFocusCursorPos = joinCursor
        rebuildRows()
        notifyDataSetChanged()
        onContentChanged()
    }

    private fun removeItem(itemId: Long) {
        val idx = items.indexOfFirst { it.id == itemId }
        if (idx == -1) return

        val previousItems = getItems()
        val removedItem = items[idx]

        if (items.size <= 1) {
            items[0] = items[0].copy(text = "", isChecked = false, indent = 0)
            pendingFocusItemId = items[0].id
            pendingFocusCursorPos = 0
        } else {
            val focusTarget = items.getOrNull(idx - 1) ?: items.getOrNull(idx + 1)
            items.removeAt(idx)
            items = ChecklistOperations.normalizeIndents(items).toMutableList()
            pendingFocusItemId = focusTarget?.id
            pendingFocusCursorPos = focusTarget?.text?.length ?: 0
        }
        rebuildRows()
        notifyDataSetChanged()
        onContentChanged()
        onItemRemoved(previousItems, removedItem)
    }

    // -----------------------------------------------------------------------
    // ViewHolders
    // -----------------------------------------------------------------------

    inner class ItemViewHolder(
        private val binding: ItemChecklistRowBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        private var boundItemId: Long = -1L
        private var isBinding = false
        private var textWatcher: TextWatcher? = null

        @SuppressLint("ClickableViewAccessibility")
        fun bind(row: ChecklistRow.Item) {
            val item = row.item
            boundItemId = item.id
            isBinding = true

            textWatcher?.let { binding.etItemText.removeTextChangedListener(it) }
            binding.cbItem.setOnCheckedChangeListener(null)

            val density = binding.root.resources.displayMetrics.density
            val startPadding = ((12 + item.indent * 24) * density).toInt()
            binding.root.setPaddingRelative(
                startPadding,
                binding.root.paddingTop,
                binding.root.paddingEnd,
                binding.root.paddingBottom
            )

            val verticalPadding = ((if (compactRows) 3 else 8) * density + 0.5f).toInt()
            binding.etItemText.setPaddingRelative(binding.etItemText.paddingStart, verticalPadding,
                binding.etItemText.paddingEnd, verticalPadding)
            binding.etItemText.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSize.editorContentSp)
            binding.etItemText.isEnabled = isEditingEnabled
            binding.cbItem.isEnabled = isEditingEnabled
            binding.btnRemoveItem.isEnabled = isEditingEnabled

            if (binding.etItemText.text?.toString() != item.text) {
                binding.etItemText.setText(item.text)
            }

            applyCheckedAppearance(item.isChecked)
            binding.cbItem.isChecked = item.isChecked

            if (row.hiddenChildCount > 0) {
                binding.tvSubtreeBadge.visibility = View.VISIBLE
                binding.tvSubtreeBadge.text = "+${row.hiddenChildCount}"
            } else {
                binding.tvSubtreeBadge.visibility = View.GONE
            }

            binding.btnRemoveItem.visibility =
                if (binding.etItemText.hasFocus() && isEditingEnabled) View.VISIBLE else View.GONE

            binding.etItemText.setOnFocusChangeListener { _, hasFocus ->
                binding.btnRemoveItem.visibility =
                    if (hasFocus && isEditingEnabled) View.VISIBLE else View.GONE
            }

            binding.cbItem.setOnCheckedChangeListener { _, _ ->
                if (!isBinding) {
                    toggleItemChecked(boundItemId)
                }
            }

            binding.btnRemoveItem.setOnClickListener {
                removeItem(boundItemId)
            }

            binding.ivDragHandle.setOnTouchListener { _, event ->
                if (isEditingEnabled && event.actionMasked == MotionEvent.ACTION_DOWN) {
                    onStartDrag(this)
                    true
                } else {
                    false
                }
            }

            binding.etItemText.setOnEditorActionListener { _, actionId, event ->
                val isEnterKey = actionId == EditorInfo.IME_ACTION_NEXT ||
                    (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
                if (isEnterKey) {
                    val currentText = binding.etItemText.text?.toString() ?: ""
                    val cursor = binding.etItemText.selectionStart.coerceIn(0, currentText.length)
                    val before = currentText.substring(0, cursor)
                    val after = currentText.substring(cursor)
                    insertNewItemAfter(boundItemId, before, after)
                    true
                } else {
                    false
                }
            }

            binding.etItemText.setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_DEL &&
                    event.action == KeyEvent.ACTION_DOWN &&
                    binding.etItemText.selectionStart == 0 &&
                    binding.etItemText.selectionEnd == 0
                ) {
                    handleBackspaceAtStart(boundItemId)
                    true
                } else {
                    false
                }
            }

            val watcher = object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (isBinding || s == null) return
                    val current = s.toString()
                    val nlIndex = current.indexOf('\n')
                    if (nlIndex != -1) {
                        val before = current.substring(0, nlIndex)
                        val after = current.substring(nlIndex + 1).replace("\n", " ")
                        isBinding = true
                        s.replace(0, s.length, before)
                        isBinding = false
                        insertNewItemAfter(boundItemId, before, after)
                        return
                    }

                    val idx = items.indexOfFirst { it.id == boundItemId }
                    if (idx != -1 && items[idx].text != current) {
                        items[idx] = items[idx].copy(text = current)
                        rows.indices.firstOrNull { pos ->
                            (rows[pos] as? ChecklistRow.Item)?.item?.id == boundItemId
                        }?.let { rowPos ->
                            val existingRow = rows[rowPos] as ChecklistRow.Item
                            rows[rowPos] = existingRow.copy(item = items[idx])
                        }
                        onContentChanged()
                    }
                }
            }
            textWatcher = watcher
            binding.etItemText.addTextChangedListener(watcher)

            isBinding = false

            if (pendingFocusItemId == item.id) {
                val targetCursor = (pendingFocusCursorPos ?: item.text.length).coerceIn(0, item.text.length)
                pendingFocusItemId = null
                pendingFocusCursorPos = null
                binding.etItemText.post {
                    binding.etItemText.requestFocus()
                    binding.etItemText.setSelection(targetCursor)
                    val imm = ContextCompat.getSystemService(
                        binding.root.context,
                        InputMethodManager::class.java
                    )
                    imm?.showSoftInput(binding.etItemText, InputMethodManager.SHOW_IMPLICIT)
                }
            }
        }

        internal fun applyNoteColors(colors: EditorNoteColors) {
            // An opaque matching row is needed when dragging it above other rows.
            binding.root.setBackgroundColor(colors.background)
            binding.etItemText.setTextColor(colors.foreground)
            binding.etItemText.setHintTextColor(colors.secondary)
            val tint = ColorStateList.valueOf(colors.secondary)
            binding.btnRemoveItem.imageTintList = tint
            binding.ivDragHandle.imageTintList = tint
        }

        private fun applyCheckedAppearance(isChecked: Boolean) {
            if (isChecked) {
                binding.etItemText.paintFlags =
                    binding.etItemText.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
                binding.etItemText.alpha = 0.55f
            } else {
                binding.etItemText.paintFlags =
                    binding.etItemText.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
                binding.etItemText.alpha = 1.0f
            }
        }
    }

    inner class AddViewHolder(
        private val binding: ItemChecklistAddBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        internal fun applyNoteColors(colors: EditorNoteColors) {
            binding.tvAddItem.setTextColor(colors.secondary)
            binding.ivAddItem.imageTintList = ColorStateList.valueOf(colors.secondary)
        }

        fun bind() {
            binding.tvAddItem.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSize.editorContentSp)
            binding.root.isEnabled = isEditingEnabled
            binding.root.setOnClickListener {
                if (isEditingEnabled) {
                    addEmptyItemToActiveEnd(focus = true)
                }
            }
        }
    }

    inner class CheckedHeaderViewHolder(
        private val binding: ItemChecklistCheckedHeaderBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        internal fun applyNoteColors(colors: EditorNoteColors) {
            binding.tvCheckedHeader.setTextColor(colors.secondary)
            binding.ivExpandIcon.imageTintList = ColorStateList.valueOf(colors.secondary)
        }

        fun bind(row: ChecklistRow.CheckedHeader) {
            binding.tvCheckedHeader.text = binding.root.context.getString(
                R.string.checklist_checked_header,
                row.checkedCount
            )
            binding.ivExpandIcon.setImageResource(
                if (row.isExpanded) R.drawable.ic_expand_more else R.drawable.ic_chevron_right
            )
            binding.rowCheckedHeader.setOnClickListener {
                isCheckedExpanded = !isCheckedExpanded
                rebuildRows()
                notifyDataSetChanged()
            }
        }
    }

    companion object {
        private val PAYLOAD_NOTE_COLOR = Any()
        private const val VIEW_TYPE_ITEM = 0
        private const val VIEW_TYPE_ADD = 1
        private const val VIEW_TYPE_CHECKED_HEADER = 2

        private const val ID_ADD_FOOTER = -100L
        private const val ID_CHECKED_HEADER = -200L
    }
}
