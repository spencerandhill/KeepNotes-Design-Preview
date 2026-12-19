package com.keepnc.data.settings

import org.commonmark.node.HtmlBlock
import org.commonmark.parser.Parser

/**
 * Reserved terminal standalone HTML comments. Existing color-only documents remain compatible.
 * Only recognized top-level comments at the end of the document are consumed. Other Markdown,
 * including examples in fenced code, is never interpreted as application metadata.
 */
object NoteColorMetadata {
    private val suffix = Regex("(?:\\r?\\n){2}<!-- ncnotes:(color|order)=([a-z0-9_:,.-]{1,125000}) -->[ \\t]*(?:\\r?\\n)*\\z")
    private val colorKey = Regex("[a-z0-9_-]{1,32}")
    private val parser = Parser.builder().build()
    data class Parts(val body: String, val key: String?, val order: String? = null)

    fun split(content: String): Parts {
        var body = content
        var key: String? = null
        var order: String? = null
        repeat(2) {
            val match = suffix.find(body) ?: return Parts(body, key, order)
            val (type, value) = match.destructured
            if (type == "color" && (key != null || !colorKey.matches(value))) return Parts(body, key, order)
            if (type == "order" && (order != null || !value.startsWith("v"))) return Parts(body, key, order)
            val last = parser.parse(body).lastChild as? HtmlBlock ?: return Parts(body, key, order)
            if (last.literal.trim() != marker(type, value)) return Parts(body, key, order)
            if (type == "color") key = value else order = value
            body = body.substring(0, match.range.first)
        }
        return Parts(body, key, order)
    }

    fun accent(content: String): CardAccent = CardAccent.fromKey(split(content).key)
    fun placement(content: String): BoardPlacement? = BoardPlacement.decode(split(content).order)

    fun placement(content: String, favorite: Boolean): BoardPlacement? =
        BoardPlacements.decode(split(content).order)?.forGroup(favorite)

    /** Change or clear only the reservation in this section, retaining the other section's history. */
    fun withPlacement(content: String, favorite: Boolean, placement: BoardPlacement?): String? {
        val parts = split(content)
        val current = BoardPlacements.decode(parts.order) ?: return null
        val order = current.withGroup(favorite, placement).encode()
        return if (parts.order == order) content else replace(parts.copy(order = order))
    }

    fun withAccent(content: String, accent: CardAccent): String? =
        withColorKey(content, accent.key.takeUnless { accent == CardAccent.DEFAULT })

    fun withColorKey(content: String, key: String?): String? {
        val parts = split(content)
        return if (parts.key == key) content else replace(parts.copy(key = key))
    }

    fun withOrder(content: String, order: String?): String? {
        val parts = split(content)
        return if (parts.order == order) content else replace(parts.copy(order = order))
    }

    private fun replace(parts: Parts): String? {
        if (parts.body.isBlank() && (parts.key != null || parts.order != null)) return null
        val result = append(parts)
        return result.takeIf { split(it) == parts }
    }

    /** Normal editor changes retain both independent metadata fields, including unknown values. */
    fun preserveForEdit(previous: String, edited: String): String {
        val old = split(previous)
        if (old.key == null && old.order == null) return edited
        val current = split(edited)
        val preserved = current.copy(key = old.key ?: current.key, order = old.order ?: current.order)
        return if (preserved == current) edited else append(preserved)
    }

    private fun append(parts: Parts): String = buildString {
        append(parts.body)
        parts.key?.let { append("\n\n"); append(marker("color", it)) }
        parts.order?.let { append("\n\n"); append(marker("order", it)) }
    }

    private fun marker(type: String, value: String) = "<!-- ncnotes:$type=$value -->"
}
