package com.keepnc.ui.notes

import android.content.ClipData
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Point
import android.graphics.Color
import android.graphics.Typeface
import android.util.TypedValue
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import androidx.core.view.ViewCompat
import com.google.android.material.color.MaterialColors
import com.keepnc.R
import com.keepnc.data.local.NoteEntity
import com.keepnc.data.local.SyncStatus
import com.keepnc.data.repository.PendingFavoriteChange
import com.keepnc.data.settings.BoardOrdering
import com.keepnc.data.settings.FontSizePreset
import com.keepnc.data.settings.CardStyle
import com.keepnc.data.settings.CardAccent
import com.keepnc.data.settings.NoteColorMetadata
import com.keepnc.databinding.ItemNoteCardBinding
import com.keepnc.databinding.ItemNoteSectionBinding
import com.keepnc.ui.MarkwonFactory
import com.keepnc.ui.showCreationDate

/**
 * RecyclerView adapter for the note card grid.
 *
 * Uses synchronous DiffUtil updates so a drag preview is applied before it can be committed,
 * preventing the whole list from flickering on every Room update.
 *
 * Markwon is created once per ViewHolder (via [MarkwonFactory]) and reused for
 * every rebind — creating it per-bind would be wasteful.
 *
 * @param onNoteClick     Invoked when the user taps a card
 * @param onNoteLongClick Invoked on long-press; return true to consume the event
 * @param cardFontSize    Font size preset for card title and content
 */
class NoteCardAdapter(
    private val onNoteClick: (NoteEntity) -> Unit,
    private val onNoteLongClick: (NoteEntity) -> Boolean,
    private val onFavoriteClick: (NoteEntity) -> Unit,
    var cardFontSize: FontSizePreset = FontSizePreset.DEFAULT,
    var cardStyle: CardStyle = CardStyle.DEFAULT,
    private val canStartDrag: () -> Boolean = { true }
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var committedNotes: List<NoteEntity> = emptyList()
    private var items: List<NoteBoardItem> = emptyList()
    private sealed interface DragPresentation {
        data class Dragging(val sourceId: Long, val valid: Boolean) : DragPresentation
        data object Saving : DragPresentation
    }

    private var dragPresentation: DragPresentation? = null
    private val ghost get() = dragPresentation as? DragPresentation.Dragging

    init { setHasStableIds(true) }

    private var pendingFavorites: Map<Long, PendingFavoriteChange> = emptyMap()

    /** Redraw only the star: do not touch the cards' group membership or order. */
    fun updateFavoritePreviews(changes: Map<Long, PendingFavoriteChange>) {
        val previous = pendingFavorites
        if (previous == changes) return
        pendingFavorites = changes
        items.forEachIndexed { index, item ->
            val id = (item as? NoteBoardItem.Card)?.note?.id ?: return@forEachIndexed
            if (previous[id] != changes[id]) notifyItemChanged(index, FAVORITE_PAYLOAD)
        }
    }

    private var selectedIds: Set<Long> = emptySet()
    fun updateSelection(newSelectedIds: Set<Long>) {
        val oldIds = selectedIds
        if (oldIds == newSelectedIds) return
        selectedIds = newSelectedIds
        items.forEachIndexed { index, item ->
            val note = (item as? NoteBoardItem.Card)?.note ?: return@forEachIndexed
            val wasSelected = note.id in oldIds
            val isSelected = note.id in newSelectedIds
            if (wasSelected != isSelected) {
                notifyItemChanged(index)
            }
        }
    }

    // -----------------------------------------------------------------------
    // ViewHolder
    // -----------------------------------------------------------------------

    inner class NoteViewHolder(private val binding: ItemNoteCardBinding) :
        RecyclerView.ViewHolder(binding.root) {

        // One Markwon instance per ViewHolder — created lazily on first bind
        private val markwon by lazy { MarkwonFactory.createForCard(binding.root.context) }

        private var normalStroke = 0
        private var normalWidth = 0
        private var starForeground = 0
        private var starSecondary = 0
        private var sourceTruncated = false

        init {
            binding.tvContent.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                updatePreviewTruncation()
            }
        }

        private fun updatePreviewTruncation() {
            val content = binding.tvContent
            val layout = content.layout
            val layoutTruncated = content.isVisible && layout != null && layout.lineCount > 0 &&
                (layout.lineCount > content.maxLines ||
                    layout.getLineEnd(minOf(layout.lineCount, content.maxLines) - 1) < content.text.length)
            binding.tvPreviewTruncated.isVisible = sourceTruncated || layoutTruncated
        }

        private fun dp(value: Int): Int =
            (value * binding.root.resources.displayMetrics.density + 0.5f).toInt()

        fun bind(note: NoteEntity) {
            applyCardStyle()
            bindNoteText(note)
            bindStatus(note)
            applyCardColors(note)
            bindInteractions(note)
            normalStroke = binding.root.strokeColor
            normalWidth = binding.root.strokeWidth
            bindDragAppearance(note)
        }

        private fun applyCardStyle() {
            val card = binding.root
            val classic = cardStyle == CardStyle.CLASSIC
            card.radius = dp(cardStyle.radiusDp).toFloat()
            card.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                val gap = dp(cardStyle.gapDp)
                setMargins(gap, gap, gap, gap)
            }
            binding.cardContent.setPadding(dp(cardStyle.paddingDp), dp(cardStyle.paddingDp),
                dp(cardStyle.paddingDp), dp(cardStyle.paddingDp))
            binding.tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, cardFontSize.cardTitleSp + cardStyle.fontBoostSp)
            binding.tvTitle.typeface = Typeface.create(if (classic) "sans-serif-medium" else "sans-serif", if (classic) Typeface.NORMAL else Typeface.BOLD)
            binding.tvContent.setTextSize(TypedValue.COMPLEX_UNIT_SP, cardFontSize.cardContentSp + cardStyle.fontBoostSp)
            binding.tvContent.maxLines = cardStyle.previewLines
            binding.tvContent.setLineSpacing(dp(if (classic) 0 else 2).toFloat(), 1f)
        }

        private fun bindNoteText(note: NoteEntity) {
            // Title — hide when blank so the card looks cleaner
            if (note.title.isBlank()) {
                binding.tvTitle.visibility = View.GONE
            } else {
                binding.tvTitle.visibility = View.VISIBLE
                binding.tvTitle.text = note.title
            }

            // The excerpt reports source truncation; the TextView layout reports visual truncation.
            val preview = note.cardPreview()
            sourceTruncated = preview.truncated
            val formattedExcerpt = MarkwonFactory.formatChecklistStrikethrough(preview.text)
            binding.tvContent.isVisible = formattedExcerpt.isNotBlank()
            if (binding.tvContent.isVisible) {
                markwon.setMarkdown(binding.tvContent, formattedExcerpt)
                // Let the card, rather than Markdown links, receive taps and long presses.
                binding.tvContent.movementMethod = null
                binding.tvContent.isClickable = false
                binding.tvContent.isLongClickable = false
                binding.tvContent.isFocusable = false
            } else {
                binding.tvContent.text = ""
            }
            binding.tvPreviewTruncated.isVisible = sourceTruncated
            binding.tvContent.doOnLayout { updatePreviewTruncation() }
            binding.tvCreated.showCreationDate(BoardOrdering.creationTime(note))

            // Category chip
            if (note.category.isBlank()) {
                binding.tvCategory.visibility = View.GONE
            } else {
                binding.tvCategory.visibility = View.VISIBLE
                binding.tvCategory.text = note.category
            }
        }

        private fun bindStatus(note: NoteEntity) {
            // The star's appearance can change independently of the card's saved favorite group.
            binding.ivFavorite.visibility = View.VISIBLE
            binding.ivFavorite.setOnClickListener { onFavoriteClick(note) }

            // Sync indicator dot — visible when the note has local unsaved changes
            binding.ivSyncIndicator.visibility =
                if (note.syncStatus != SyncStatus.SYNCED) View.VISIBLE else View.GONE
        }

        private fun applyCardColors(note: NoteEntity) {
            val card = binding.root
            // Reset all visual properties on every bind (holders are recycled).
            val selected = note.id in selectedIds
            val dark = (card.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            val accent = NoteColorMetadata.accent(note.content)
            val customAccent = accent != CardAccent.DEFAULT && !selected
            val background = when {
                selected -> MaterialColors.getColor(card, com.google.android.material.R.attr.colorSecondaryContainer)
                customAccent -> Color.parseColor(if (dark) accent.darkHex else accent.lightHex)
                cardStyle == CardStyle.SOFT -> MaterialColors.getColor(card, com.google.android.material.R.attr.colorSurfaceContainerHigh)
                else -> MaterialColors.getColor(card, com.google.android.material.R.attr.colorSurface)
            }
            val foreground = if (selected) MaterialColors.getColor(card, com.google.android.material.R.attr.colorOnSecondaryContainer)
                else if (customAccent) Color.parseColor(CardAccent.customForegroundHex(dark))
                else MaterialColors.getColor(card, com.google.android.material.R.attr.colorOnSurface)
            val secondary = if (selected) foreground
                else if (customAccent) Color.parseColor(CardAccent.customSecondaryHex(dark))
                else MaterialColors.getColor(card, com.google.android.material.R.attr.colorOnSurfaceVariant)
            card.setCardBackgroundColor(background)
            card.strokeWidth = dp(if (selected) 3 else cardStyle.strokeDp)
            card.strokeColor = if (selected) MaterialColors.getColor(card, com.google.android.material.R.attr.colorPrimary)
                else if (customAccent) secondary
                else MaterialColors.getColor(card, com.google.android.material.R.attr.colorOutlineVariant)
            binding.tvTitle.setTextColor(foreground)
            binding.tvContent.setTextColor(secondary)
            binding.tvPreviewTruncated.setTextColor(secondary)
            binding.tvCreated.setTextColor(secondary)
            binding.tvContent.setLinkTextColor(if (customAccent) foreground else MaterialColors.getColor(card, com.google.android.material.R.attr.colorPrimary))
            starForeground = foreground
            starSecondary = secondary
            bindFavoriteAppearance(note)
            card.isSelected = selected
        }

        private fun bindInteractions(note: NoteEntity) {
            val card = binding.root
            binding.root.setOnClickListener { onNoteClick(note) }
            fun onLongPress(): Boolean {
                if (!canStartDrag()) return onNoteLongClick(note)
                // Begin the native drag in the original long-press gesture; no persistent sort mode.
                card.startDragAndDrop(
                    ClipData.newPlainText("Note position", ""),
                    BoardDragShadow(card), BoardDragCard(note.id, note.favorite), 0
                )
                return true
            }
            binding.root.setOnLongClickListener { onLongPress() }
            binding.ivFavorite.setOnLongClickListener { onLongPress() }
        }

        fun bindFavoriteAppearance(note: NoteEntity) {
            val pending = pendingFavorites[note.id]
            val favorite = pending?.target ?: note.favorite
            val star = binding.ivFavorite
            star.setImageResource(if (favorite) R.drawable.ic_star_filled else R.drawable.ic_star_outline)
            star.isSelected = favorite
            star.isEnabled = pending?.committing != true
            star.setColorFilter(if (favorite) starForeground else starSecondary)
            star.contentDescription = star.context.getString(when {
                pending?.committing == true -> R.string.favorite_wait
                pending != null -> R.string.favorite_undo
                favorite -> R.string.favorite_remove
                else -> R.string.favorite_add
            })
        }

        /** A translucent card marks the actual destination (the floating shadow follows the finger). */
        fun bindDragAppearance(note: NoteEntity) {
            val card = binding.root
            val isGhost = note.id == ghost?.sourceId
            val validTarget = isGhost && ghost?.valid == true
            binding.cardContent.alpha = if (isGhost) 0.16f else 1f
            card.strokeColor = if (validTarget)
                MaterialColors.getColor(card, com.google.android.material.R.attr.colorPrimary)
            else normalStroke
            card.strokeWidth = if (validTarget)
                (3 * card.resources.displayMetrics.density + 0.5f).toInt()
            else normalWidth

        }
    }

    // -----------------------------------------------------------------------
    // Adapter overrides
    // -----------------------------------------------------------------------

    fun submitNotes(notes: List<NoteEntity>) {
        committedNotes = notes
        if (dragPresentation == null) replaceItems(buildNoteBoardItems(notes))
    }

    fun snapshotNotes(): List<NoteEntity> = committedNotes

    fun showDragPreview(notes: List<NoteEntity>, sourceId: Long, valid: Boolean) {
        val presentation = DragPresentation.Dragging(sourceId, valid)
        val appearanceChanged = ghost != presentation
        dragPresentation = presentation
        replaceItems(buildNoteBoardItems(notes))
        if (appearanceChanged) notifyGhost(sourceId)
    }

    /** Keep the preview in place while the repository saves; the ghost becomes a normal card. */
    fun acceptDragPreview() {
        val oldGhost = ghost?.sourceId
        dragPresentation = DragPresentation.Saving
        oldGhost?.let(::notifyGhost)
    }

    fun finishDragPreview(original: List<NoteEntity>? = null, savedNotes: List<NoteEntity>? = null) {
        if (dragPresentation == null) return
        // Room may emit its new list just after the save returns. Avoid jumping to the old order.
        if (savedNotes != null && original == committedNotes) committedNotes = savedNotes
        val oldGhost = ghost?.sourceId
        dragPresentation = null
        replaceItems(buildNoteBoardItems(committedNotes))
        oldGhost?.let(::notifyGhost)
    }

    private fun notifyGhost(id: Long) {
        val index = items.indexOfFirst { it is NoteBoardItem.Card && it.note.id == id }
        if (index >= 0) notifyItemChanged(index, DRAG_PAYLOAD)
    }

    private fun replaceItems(next: List<NoteBoardItem>) {
        val previous = items
        if (previous == next) return
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = previous.size
            override fun getNewListSize() = next.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                DiffCallback.areItemsTheSame(previous[oldItemPosition], next[newItemPosition])
            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                DiffCallback.areContentsTheSame(previous[oldItemPosition], next[newItemPosition])
        })
        items = next
        diff.dispatchUpdatesTo(this)
    }

    fun itemAt(position: Int): NoteBoardItem? = items.getOrNull(position)

    fun groupSlotAt(position: Int): Int? = items.groupSlotAt(position)

    fun groupFor(note: NoteEntity): List<NoteEntity> =
        committedNotes.filter { it.favorite == note.favorite }

    fun noteForId(id: Long): NoteEntity? = committedNotes.firstOrNull { it.id == id }

    override fun getItemCount() = items.size

    override fun getItemId(position: Int): Long = when (val item = items[position]) {
        is NoteBoardItem.Card -> item.note.id
        is NoteBoardItem.Header -> if (item.section == NoteSection.FAVORITES) -2L else -3L
    }

    override fun getItemViewType(position: Int): Int =
        if (items[position] is NoteBoardItem.Header) TYPE_HEADER else TYPE_NOTE

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        val holder = if (viewType == TYPE_HEADER) {
            HeaderViewHolder(ItemNoteSectionBinding.inflate(inflater, parent, false))
        } else {
            NoteViewHolder(ItemNoteCardBinding.inflate(inflater, parent, false))
        }
        // Headers span the whole board, so normal notes never fill space left
        // above the separator by a shorter favorite column.
        (holder.itemView.layoutParams as StaggeredGridLayoutManager.LayoutParams).isFullSpan =
            viewType == TYPE_HEADER
        return holder
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val item = items[position]
        when (item) {
            is NoteBoardItem.Card -> (holder as NoteViewHolder).bind(item.note)
            is NoteBoardItem.Header -> (holder as HeaderViewHolder).bind(item)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
        val item = items[position]
        if (holder is NoteViewHolder && item is NoteBoardItem.Card &&
            payloads.isNotEmpty() && payloads.all { it == DRAG_PAYLOAD || it == FAVORITE_PAYLOAD }) {
            if (DRAG_PAYLOAD in payloads) holder.bindDragAppearance(item.note)
            if (FAVORITE_PAYLOAD in payloads) holder.bindFavoriteAppearance(item.note)
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    /** Smaller floating shadow so the destination and moving neighbors remain visible. */
    private class BoardDragShadow(private val card: View) : View.DragShadowBuilder(card) {
        private val scale = 0.84f

        override fun onProvideShadowMetrics(size: Point, touch: Point) {
            size.set((card.width * scale).toInt().coerceAtLeast(1),
                (card.height * scale).toInt().coerceAtLeast(1))
            touch.set(size.x / 2, size.y / 2)
        }

        override fun onDrawShadow(canvas: Canvas) {
            canvas.save()
            canvas.scale(scale, scale)
            val layer = canvas.saveLayerAlpha(0f, 0f, card.width.toFloat(), card.height.toFloat(), 220)
            card.draw(canvas)
            canvas.restoreToCount(layer)
            canvas.restore()
        }
    }

    private class HeaderViewHolder(private val binding: ItemNoteSectionBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(item: NoteBoardItem.Header) {
            binding.tvSectionTitle.setText(when (item.section) {
                NoteSection.FAVORITES -> R.string.notes_favorites
                NoteSection.OTHER -> R.string.notes_other
            })
            binding.sectionDivider.visibility = if (item.separated) View.VISIBLE else View.GONE
            val density = binding.root.resources.displayMetrics.density
            val top = ((if (item.separated) 24 else 8) * density + 0.5f).toInt()
            binding.root.setPadding(
                binding.root.paddingLeft, top, binding.root.paddingRight, binding.root.paddingBottom
            )
            ViewCompat.setAccessibilityHeading(binding.tvSectionTitle, true)
        }
    }

    companion object DiffCallback : DiffUtil.ItemCallback<NoteBoardItem>() {
        private const val DRAG_PAYLOAD = "board-drag-appearance"
        private const val FAVORITE_PAYLOAD = "board-favorite-preview"
        private const val TYPE_HEADER = 1
        private const val TYPE_NOTE = 2

        override fun areItemsTheSame(oldItem: NoteBoardItem, newItem: NoteBoardItem): Boolean =
            when {
                oldItem is NoteBoardItem.Card && newItem is NoteBoardItem.Card ->
                    oldItem.note.id == newItem.note.id
                oldItem is NoteBoardItem.Header && newItem is NoteBoardItem.Header ->
                    oldItem.section == newItem.section
                else -> false
            }

        override fun areContentsTheSame(oldItem: NoteBoardItem, newItem: NoteBoardItem) =
            oldItem == newItem
    }
}
