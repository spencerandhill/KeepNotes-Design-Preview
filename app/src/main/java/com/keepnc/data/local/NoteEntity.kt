package com.keepnc.data.local

import androidx.room.Entity
import androidx.room.Ignore
import androidx.room.PrimaryKey
import androidx.room.TypeConverters
import com.keepnc.data.settings.NoteColorMetadata

/**
 * Room database entity representing one note.
 *
 * [id]         — local database ID (auto-generated)
 * [serverId]   — Nextcloud server ID; null until the note is first pushed to the server
 * [title]      — note title (may be empty)
 * [content]    — full note body in Markdown
 * [category]   — Nextcloud category string (empty = uncategorized)
 * [favorite]   — pinned/starred flag (like Google Keep's pin)
 * [modified]   — Unix timestamp (seconds) of last modification
 * [etag]       — server ETag for conflict detection
 * [syncStatus] — tracks whether the note needs syncing (see [SyncStatus])
 */
@Entity(tableName = "notes")
@TypeConverters(Converters::class)
data class NoteEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val serverId: Long? = null,
    val title: String = "",
    val content: String = "",
    val category: String = "",
    val favorite: Boolean = false,
    val modified: Long = 0L,
    val etag: String? = null,
    val syncStatus: SyncStatus = SyncStatus.DIRTY,
    // Native file creation time (Unix seconds), if supplied by Nextcloud.
    val created: Long? = null,
    // Baseline of the last server document before a pending edit. No duplicate Markdown.
    val editBaseRevision: String? = null,
    val editBaseFavorite: Boolean? = null
) {
    /** Bounded Markdown for cards; the full document is never modified. */
    @get:Ignore
    val excerpt: String get() = cardPreview().text

    internal fun cardPreview(): NoteExcerpt {
        val trimmed = NoteColorMetadata.split(content).body.trim()
        if (trimmed.isEmpty()) return NoteExcerpt("", false)

        // Strip a duplicate title before counting preview lines.
        val text = if (title.isNotBlank() && trimmed.substringBefore('\n').trim() == title.trim()) {
            trimmed.substringAfter('\n', missingDelimiterValue = "").trimStart('\r', '\n')
        } else {
            trimmed
        }

        val lines = text.lineSequence().take(11).toList()
        val candidate = lines.take(10).joinToString("\n")
        if (candidate.length <= 1000) return NoteExcerpt(candidate, lines.size > 10)

        // Prefer a complete line or word, without splitting a Unicode surrogate pair.
        val prefix = candidate.take(1000).let { if (it.last().isHighSurrogate()) it.dropLast(1) else it }
        val lastNewline = prefix.lastIndexOf('\n')
        val excerpt = if (lastNewline > 100) prefix.substring(0, lastNewline)
            else prefix.substringBeforeLast(' ')
        return NoteExcerpt(excerpt, true)
    }
}

internal data class NoteExcerpt(val text: String, val truncated: Boolean)
