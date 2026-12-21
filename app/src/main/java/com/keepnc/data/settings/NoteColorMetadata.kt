package com.keepnc.data.settings

import java.time.LocalDate
import org.commonmark.node.HtmlBlock
import org.commonmark.parser.Parser

/**
 * One reserved, leading HTML comment. The legacy trailing v1/v2 comments are read
 * for migration; all new writes use the leading v3 block.
 */
object NoteColorMetadata {
    private const val OPEN = "<!-- ncnotes:metadata v3"
    private val header = Regex("\\A<!-- ncnotes:metadata v3\\r?\\n([\\s\\S]*?)\\r?\\n-->(?:\\r?\\n){2}")
    private val suffix = Regex("(?:\\r?\\n){2}<!-- ncnotes:(color|order)=([a-z0-9_:,.-]{1,125000}) -->[ \\t]*(?:\\r?\\n)*\\z")
    private val colorKey = Regex("[a-z0-9_-]{1,32}")
    private val fieldKey = Regex("[a-z][a-z0-9-]{0,63}")
    private val parser = Parser.builder().build()
    private val fields = setOf("created-by", "created-at", "modified-at", "reordered-at", "color", "color-at", "order-other", "order-favorite")

    internal data class Parts(
        val body: String, val key: String?, val order: String? = null,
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
            // Expose old-format reservations only to legacy migration helpers.
            val legacy = BoardPlacements(
                other.placement?.takeIf { it.orderedAt == null },
                favorite.placement?.takeIf { it.orderedAt == null }
            ).encode()
            return Parts(content.substring(match.range.last + 1), color, legacy, meta)
        }
        var body = content
        var key: String? = null
        var order: String? = null
        repeat(2) {
            val match = suffix.find(body) ?: return Parts(body, key, order)
            val (type, value) = match.destructured
            if (type == "color" && (key != null || !colorKey.matches(value))) return Parts(body, key, order)
            if (type == "order" && (order != null || !value.startsWith("v"))) return Parts(body, key, order)
            val last = parser.parse(body).lastChild as? HtmlBlock ?: return Parts(body, key, order)
            if (last.literal.trim() != "<!-- ncnotes:$type=$value -->") return Parts(body, key, order)
            if (type == "color") key = value else order = value
            body = body.substring(0, match.range.first)
        }
        return Parts(body, key, order)
    }

    /** Legacy documents may have a real creation date in a simple YAML front matter block. */
    private fun creationField(body: String): String? {
        val front = Regex("\\A---\\r?\\n([\\s\\S]*?)\\r?\\n---(?:\\r?\\n|$)").find(body) ?: return null
        val line = Regex("(?m)^(?:created|created-at|created_at|creationDate):[ \\t]*([^\\r\\n]+)").find(front.groupValues[1])
            ?: return null
        return line.groupValues[1].trim().trim('"', '\'')
    }

    internal fun knownCreation(body: String): Long? = MetadataTime.decode(creationField(body))

    /** A date without a time zone is kept as a calendar date, not a fictional instant. */
    private fun knownCreationDate(body: String): String? = creationField(body)?.let { raw ->
        runCatching { LocalDate.parse(raw).toString() }.getOrNull()
    }

    internal fun metadata(parts: Parts, modified: Long? = null, created: Long? = null): DocumentMetadata? {
        if (parts.unsupported) return null
        val calendarDate = knownCreationDate(parts.body)
        val dateField = calendarDate?.let { mapOf("created-date" to it) }.orEmpty()
        val previous = parts.metadata
        val hasCalendarDate = calendarDate != null || previous?.extra?.containsKey("created-date") == true
        val creation = previous?.createdAt ?: knownCreation(parts.body) ?: if (hasCalendarDate) null else created
        if (previous != null) {
            return previous.copy(
                createdAt = creation,
                modifiedAt = listOfNotNull(previous.modifiedAt, modified).maxOrNull(),
                extra = dateField + previous.extra
            )
        }
        val placements = BoardPlacements.decode(parts.order) ?: return null
        return DocumentMetadata(
            createdAt = creation,
            modifiedAt = modified,
            color = parts.key,
            other = SectionOrder(placements.other),
            favorite = SectionOrder(placements.favorite),
            extra = dateField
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

    internal fun initialize(content: String, modified: Long?, created: Long? = null): String? {
        val parts = split(content)
        val meta = metadata(parts, modified, created) ?: return null
        return if (meta == parts.metadata) content else write(parts.body, meta)
    }

    internal fun create(content: String, now: Long, origin: String): String {
        val parts = split(content)
        val meta = metadata(parts) ?: return content
        return write(parts.body, meta.copy(createdBy = origin, createdAt = now, modifiedAt = now))
    }

    fun accent(content: String): CardAccent = CardAccent.fromKey(split(content).key)
    fun placement(content: String): BoardPlacement? =
        placement(content, false) ?: placement(content, true)

    fun placement(content: String, favorite: Boolean): BoardPlacement? {
        val parts = split(content)
        return metadata(parts)?.order(favorite)?.placement
    }

    internal fun creation(content: String): Long? = metadata(split(content))?.createdAt

    fun withPlacement(content: String, favorite: Boolean, placement: BoardPlacement?, now: Long = placement?.orderedAt ?: System.currentTimeMillis(), userMoved: Boolean = true): String? {
        val parts = split(content)
        val meta = metadata(parts) ?: return null
        if (meta.order(favorite).placement == placement) return content
        val revision = maxOf(now, placement?.orderedAt ?: 0L, (meta.order(favorite).revision ?: 0L) + 1)
        val record = if (placement?.orderedAt == null && placement != null) SectionOrder(placement)
            else SectionOrder(placement?.copy(orderedAt = revision), revision)
        return write(parts.body, meta.withOrder(favorite, record).copy(reorderedAt =
            if (userMoved) maxOf(revision, meta.reorderedAt ?: 0L) else meta.reorderedAt))
    }

    fun withAccent(content: String, accent: CardAccent): String? =
        withColorKey(content, accent.key.takeUnless { accent == CardAccent.DEFAULT })

    fun withColorKey(content: String, key: String?, now: Long = System.currentTimeMillis()): String? {
        val parts = split(content)
        val meta = metadata(parts) ?: return null
        if (meta.color == key) return content
        return write(parts.body, meta.copy(color = key, colorAt = maxOf(now, (meta.colorAt ?: 0L) + 1)))
    }

    /** Accept legacy records for migration and compatibility tests. */
    fun withOrder(content: String, order: String?): String? {
        val parts = split(content)
        val meta = metadata(parts) ?: return null
        val positions = BoardPlacements.decode(order) ?: return null
        return write(parts.body, meta.copy(other = SectionOrder(positions.other), favorite = SectionOrder(positions.favorite)))
    }

    internal fun preserveForEdit(previous: String, edited: String, now: Long = System.currentTimeMillis(), modified: Long? = null): String {
        val old = split(previous)
        val current = split(edited)
        val meta = metadata(old, modified) ?: return if (old.order != null && !old.unsupported)
            current.body + (old.key?.let { "\n\n<!-- ncnotes:color=$it -->" } ?: "") + "\n\n<!-- ncnotes:order=${old.order} -->"
            else edited
        return write(current.body, meta.copy(modifiedAt = maxOf(now, (meta.modifiedAt ?: 0L) + 1)))
    }

    internal fun mergeForSync(local: String, remote: String, remoteModified: Long?, metadataOnly: Boolean, preferLocalColor: Boolean = false, remoteCreated: Long? = null,
        mergeColor: Boolean = true, mergeOrder: Boolean = true): String? {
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
