package com.keepnc.data.settings

import java.time.LocalDate
import java.time.ZoneOffset

/** One reserved, leading V1 HTML comment. */
object NoteColorMetadata {
    private const val OPEN = "<!-- ncnotes:metadata v1"
    private val header = Regex("\\A<!-- ncnotes:metadata v1\\r?\\n([\\s\\S]*?)\\r?\\n-->(?:\\r?\\n){2}")
    private val colorKey = Regex("[a-z0-9_-]{1,32}")
    private val fieldKey = Regex("[a-z][a-z0-9-]{0,63}")
    private val fields = setOf("created-by", "created-at", "modified-at", "reordered-at", "color", "color-at", "order-other", "order-favorite")

    internal data class Parts(
        val body: String, val key: String?,
        val metadata: DocumentMetadata? = null, val unsupported: Boolean = false
    )

    internal fun split(content: String): Parts {
        if (content.startsWith("<!-- ncnotes:metadata")) {
            val match = header.find(content) ?: return Parts(content, null, unsupported = true)
            val values = linkedMapOf<String, String>()
            for (line in match.groupValues[1].split(Regex("\\r?\\n"))) {
                val parts = line.split('=', limit = 2)
                if (parts.size != 2 || !fieldKey.matches(parts[0]) || "--" in parts[1] ||
                    values.put(parts[0], parts[1]) != null) return Parts(content, null, unsupported = true)
            }
            fun time(key: String) = MetadataTime.decode(values[key])
            if (listOf("created-at", "modified-at", "reordered-at", "color-at").any {
                    values[it] != null && values[it] != "unknown" && time(it) == null
                }) return Parts(content, null, unsupported = true)
            val other = SectionOrder.decode(values["order-other"] ?: "auto", false)
                ?: return Parts(content, null, unsupported = true)
            val favorite = SectionOrder.decode(values["order-favorite"] ?: "auto", true)
                ?: return Parts(content, null, unsupported = true)
            val color = values["color"]?.takeUnless { it == "default" }
            if (color != null && !colorKey.matches(color)) return Parts(content, null, unsupported = true)
            val meta = DocumentMetadata(
                createdBy = values["created-by"] ?: "unknown",
                createdAt = time("created-at"),
                modifiedAt = time("modified-at"),
                reorderedAt = time("reordered-at"),
                color = color, colorAt = time("color-at"), other = other, favorite = favorite,
                extra = values.filterKeys { it !in fields }
            )
            return Parts(content.substring(match.range.last + 1), color, meta)
        }
        // Unmanaged Markdown is always ordinary text, including trailing comments.
        return Parts(content, null)
    }

    /** Fill available API dates only when a document is actively being changed. */
    internal fun metadata(parts: Parts, modified: Long? = null, created: Long? = null): DocumentMetadata? {
        if (parts.unsupported) return null
        val previous = parts.metadata ?: DocumentMetadata()
        return previous.copy(
            createdAt = previous.createdAt ?: if ("created-date" in previous.extra) null else created,
            modifiedAt = listOfNotNull(previous.modifiedAt, modified).maxOrNull()
        )
    }

    internal fun write(body: String, metadata: DocumentMetadata): String = buildString {
        append(OPEN).append('\n')
        fun field(key: String, value: String) { append(key).append('=').append(value).append('\n') }
        field("created-by", metadata.createdBy)
        field("created-at", MetadataTime.encode(metadata.createdAt))
        field("modified-at", MetadataTime.encode(metadata.modifiedAt))
        field("reordered-at", MetadataTime.encode(metadata.reorderedAt))
        field("color", metadata.color ?: "default")
        field("color-at", MetadataTime.encode(metadata.colorAt))
        field("order-other", metadata.other.encode())
        field("order-favorite", metadata.favorite.encode())
        metadata.extra.toSortedMap().forEach { (key, value) -> field(key, value) }
        append("-->\n\n").append(body)
    }

    internal fun create(content: String, now: Long, origin: String, accent: CardAccent = CardAccent.DEFAULT): String {
        val parts = split(content)
        val meta = metadata(parts) ?: return content
        val color = accent.key.takeUnless { accent == CardAccent.DEFAULT }
        return write(parts.body, meta.copy(createdBy = origin, createdAt = now, modifiedAt = now,
            color = color ?: meta.color, colorAt = if (color != null) now else meta.colorAt))
    }

    /** A conflict copy is a new document, not another reservation of the original's slots. */
    internal fun conflictCopy(content: String, now: Long): String {
        val parts = split(content)
        val meta = metadata(parts) ?: return content
        return write(parts.body, meta.copy(
            createdBy = "android", createdAt = now, modifiedAt = now, reorderedAt = null,
            other = SectionOrder(), favorite = SectionOrder(),
            extra = meta.extra - "created-date"
        ))
    }

    fun accent(content: String): CardAccent = CardAccent.fromKey(split(content).key)
    fun placement(content: String): BoardPlacement? =
        placement(content, false) ?: placement(content, true)

    fun placement(content: String, favorite: Boolean): BoardPlacement? {
        val parts = split(content)
        return metadata(parts)?.order(favorite)?.placement
    }

    internal fun creation(content: String): Long? {
        val meta = metadata(split(content)) ?: return null
        return meta.createdAt ?: meta.extra["created-date"]?.let { date ->
            runCatching { LocalDate.parse(date).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }.getOrNull()
        }
    }

    fun withPlacement(content: String, favorite: Boolean, placement: BoardPlacement?, now: Long = placement?.orderedAt ?: System.currentTimeMillis(), userMoved: Boolean = true, modified: Long? = null, created: Long? = null): String? {
        val parts = split(content)
        val meta = metadata(parts, modified, created) ?: return null
        if (meta.order(favorite).placement == placement) return content
        val revision = maxOf(now, placement?.orderedAt ?: 0L, (meta.order(favorite).revision ?: 0L) + 1)
        val record = SectionOrder(placement?.copy(orderedAt = revision), revision)
        return write(parts.body, meta.withOrder(favorite, record).copy(reorderedAt =
            if (userMoved) maxOf(revision, meta.reorderedAt ?: 0L) else meta.reorderedAt))
    }

    fun withAccent(content: String, accent: CardAccent, modified: Long? = null, created: Long? = null): String? =
        withColorKey(content, accent.key.takeUnless { accent == CardAccent.DEFAULT }, modified = modified, created = created)

    fun withColorKey(content: String, key: String?, now: Long = System.currentTimeMillis(), modified: Long? = null, created: Long? = null): String? {
        val parts = split(content)
        val meta = metadata(parts, modified, created) ?: return null
        if (meta.color == key) return content
        return write(parts.body, meta.copy(color = key, colorAt = maxOf(now, (meta.colorAt ?: 0L) + 1)))
    }

    internal fun preserveForEdit(previous: String, edited: String, now: Long = System.currentTimeMillis(), modified: Long? = null, created: Long? = null): String {
        val old = split(previous)
        val current = split(edited)
        val meta = metadata(old, modified, created) ?: return edited
        return write(current.body, meta.copy(modifiedAt = maxOf(now, (meta.modifiedAt ?: 0L) + 1)))
    }

    internal fun mergeForSync(local: String, remote: String, remoteModified: Long?, metadataOnly: Boolean, preferLocalColor: Boolean = false, remoteCreated: Long? = null,
        mergeColor: Boolean = true, mergeOrder: Boolean = true): String? {
        // A native favorite change does not require understanding or rewriting Markdown.
        if (metadataOnly && !mergeColor && !mergeOrder) return remote
        val localParts = split(local)
        val remoteParts = split(remote)
        val localMeta = metadata(localParts) ?: return null
        val remoteMeta = metadata(remoteParts, remoteModified, remoteCreated) ?: return null
        val merged = localMeta.merge(remoteMeta, preferLocalColor)
        return write(if (metadataOnly) remoteParts.body else localParts.body, merged.copy(
            modifiedAt = if (metadataOnly) remoteMeta.modifiedAt else localMeta.modifiedAt ?: merged.modifiedAt,
            color = if (mergeColor) merged.color else remoteMeta.color,
            colorAt = if (mergeColor) merged.colorAt else remoteMeta.colorAt,
            other = if (mergeOrder) merged.other else remoteMeta.other,
            favorite = if (mergeOrder) merged.favorite else remoteMeta.favorite,
            reorderedAt = if (mergeOrder) merged.reorderedAt else remoteMeta.reorderedAt
        ))
    }
}
