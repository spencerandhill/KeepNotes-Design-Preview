package com.keepnc.ui.notes

import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.util.TypedValue
import androidx.core.view.updateLayoutParams
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import androidx.core.view.ViewCompat
import com.google.android.material.color.MaterialColors
import com.keepnc.R
import com.keepnc.data.local.NoteEntity
import com.keepnc.data.local.SyncStatus
import com.keepnc.data.settings.FontSizePreset
import com.keepnc.data.settings.CardStyle
import com.keepnc.data.settings.CardAccent
import com.keepnc.data.settings.NoteColorMetadata
import com.keepnc.databinding.ItemNoteCardBinding
import com.keepnc.databinding.ItemNoteSectionBinding
import com.keepnc.ui.MarkwonFactory

/**
 * RecyclerView adapter for the note card grid.
 *
 * Uses [ListAdapter] + [DiffUtil.ItemCallback] so only changed cards are redrawn,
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
    var cardFontSize: FontSizePreset = FontSizePreset.DEFAULT,
    var cardStyle: CardStyle = CardStyle.DEFAULT
) : ListAdapter<NoteBoardItem, RecyclerView.ViewHolder>(DiffCallback) {

    private var selectedIds: Set<Long> = emptySet()

    fun updateSelection(newSelectedIds: Set<Long>) {
        val oldIds = selectedIds
        if (oldIds == newSelectedIds) return
        selectedIds = newSelectedIds
        currentList.forEachIndexed { index, item ->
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

        fun bind(note: NoteEntity) {
            val card = binding.root
            val density = card.resources.displayMetrics.density
            fun dp(value: Int) = (value * density + 0.5f).toInt()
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

            // Title — hide when blank so the card looks cleaner
            if (note.title.isBlank()) {
                binding.tvTitle.visibility = View.GONE
            } else {
                binding.tvTitle.visibility = View.VISIBLE
                binding.tvTitle.text = note.title
            }

            // Content excerpt rendered as Markdown (includes task-list checkboxes).
            // Nextcloud Notes stores the title as the first line of content, so we
            // strip it here to avoid showing it twice (the card header already has it).
            val rawExcerpt = note.excerpt
            val excerpt = if (note.title.isNotBlank()) {
                val firstLine = rawExcerpt.substringBefore('\n').trim()
                if (firstLine == note.title.trim()) {
                    rawExcerpt.substringAfter('\n', missingDelimiterValue = "").trimStart('\r', '\n')
                } else rawExcerpt
            } else rawExcerpt

            val formattedExcerpt = MarkwonFactory.formatChecklistStrikethrough(excerpt)

            if (formattedExcerpt.isBlank()) {
                binding.tvContent.visibility = View.GONE
            } else {
                binding.tvContent.visibility = View.VISIBLE
                markwon.setMarkdown(binding.tvContent, formattedExcerpt)
                // Markwon sets LinkMovementMethod which swallows all touch events —
                // remove it so clicks bubble up to the MaterialCardView instead.
                binding.tvContent.movementMethod = null
            }

            // Category chip
            if (note.category.isBlank()) {
                binding.tvCategory.visibility = View.GONE
            } else {
                binding.tvCategory.visibility = View.VISIBLE
                binding.tvCategory.text = note.category
            }

            // Favourite / pin icon
            binding.ivFavorite.visibility = if (note.favorite || classic) View.VISIBLE else View.GONE
            binding.ivFavorite.setImageResource(
                if (note.favorite) R.drawable.ic_star_filled else R.drawable.ic_star_outline
            )

            // Sync indicator dot — visible when the note has local unsaved changes
            binding.ivSyncIndicator.visibility =
                if (note.syncStatus != SyncStatus.SYNCED) View.VISIBLE else View.GONE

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
                else if (customAccent) Color.parseColor(if (dark) "#F4F2EF" else "#202722")
                else MaterialColors.getColor(card, com.google.android.material.R.attr.colorOnSurface)
            val secondary = if (selected) foreground
                else if (customAccent) Color.parseColor(if (dark) "#E2DEDA" else "#35443D")
                else MaterialColors.getColor(card, com.google.android.material.R.attr.colorOnSurfaceVariant)
            card.setCardBackgroundColor(background)
            card.strokeWidth = dp(if (selected) 3 else cardStyle.strokeDp)
            card.strokeColor = if (selected) MaterialColors.getColor(card, com.google.android.material.R.attr.colorPrimary)
                else if (customAccent) secondary
                else MaterialColors.getColor(card, com.google.android.material.R.attr.colorOutlineVariant)
            binding.tvTitle.setTextColor(foreground)
            binding.tvContent.setTextColor(secondary)
            binding.tvContent.setLinkTextColor(if (customAccent) foreground else MaterialColors.getColor(card, com.google.android.material.R.attr.colorPrimary))
            binding.ivFavorite.setColorFilter(foreground)
            card.isSelected = selected

            binding.root.setOnClickListener { onNoteClick(note) }
            binding.root.setOnLongClickListener { onNoteLongClick(note) }
        }
    }

    // -----------------------------------------------------------------------
    // Adapter overrides
    // -----------------------------------------------------------------------

    fun submitNotes(notes: List<NoteEntity>) {
        submitList(buildNoteBoardItems(notes))
    }

    fun noteForId(id: Long): NoteEntity? =
        currentList.asSequence().filterIsInstance<NoteBoardItem.Card>()
            .firstOrNull { it.note.id == id }?.note

    override fun getItemViewType(position: Int): Int =
        if (getItem(position) is NoteBoardItem.Header) TYPE_HEADER else TYPE_NOTE

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_HEADER) {
            HeaderViewHolder(ItemNoteSectionBinding.inflate(inflater, parent, false))
        } else {
            NoteViewHolder(ItemNoteCardBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val item = getItem(position)
        // Set full-span BEFORE StaggeredGridLayoutManager measures the item.
        // This forces the next section to start below every card in the previous one.
        val params = holder.itemView.layoutParams as? StaggeredGridLayoutManager.LayoutParams
            ?: StaggeredGridLayoutManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        params.isFullSpan = item is NoteBoardItem.Header
        holder.itemView.layoutParams = params
        when (item) {
            is NoteBoardItem.Card -> (holder as NoteViewHolder).bind(item.note)
            is NoteBoardItem.Header -> (holder as HeaderViewHolder).bind(item)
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
