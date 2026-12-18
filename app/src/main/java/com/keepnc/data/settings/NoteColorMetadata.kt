package com.keepnc.data.settings

import org.commonmark.node.HtmlBlock
import org.commonmark.parser.Parser

/**
 * Optional, interoperable card-color metadata. Only a terminal standalone HTML comment
 * in a top-level Markdown block is reserved; never consume examples inside fenced code.
 * Unknown well-formed keys are preserved during ordinary edits for forward compatibility.
 */
object NoteColorMetadata {
    private val suffix = Regex("(?:\\r?\\n){2}<!-- ncnotes:color=([a-z0-9_-]{1,32}) -->[ \\t]*(?:\\r?\\n)*\\z")
    private val parser = Parser.builder().build()

    data class Parts(val body: String, val key: String?)

    fun split(content: String): Parts {
        val match = suffix.find(content) ?: return Parts(content, null)
        val key = match.groupValues[1]
        val last = parser.parse(content).lastChild as? HtmlBlock ?: return Parts(content, null)
        if (last.literal.trim() != marker(key)) return Parts(content, null)
        return Parts(content.substring(0, match.range.first), key)
    }

    fun accent(content: String): CardAccent = CardAccent.fromKey(split(content).key)

    /** Never rewrites any visible content. A non-renderable marker is rejected. */
    fun withAccent(content: String, accent: CardAccent): String? {
        val (body, existing) = split(content)
        if (accent == CardAccent.DEFAULT) return if (existing == null) content else body
        if (existing == accent.key) return content
        // An empty note has no meaningful body and must not be renamed by a metadata line.
        if (body.isBlank()) return null
        val result = append(body, accent.key)
        return result.takeIf { split(it).key == accent.key && split(it).body == body }
    }

    /** Editor text excludes metadata. Keep it even if color synchronization is turned off. */
    fun preserveForEdit(previous: String, edited: String): String {
        val previousKey = split(previous).key ?: return edited
        val editedParts = split(edited)
        if (editedParts.key == previousKey) return edited
        // Do not discard arbitrary user text. If an edit contains an unfinished Markdown block,
        // retain the raw line at the end; it becomes recognized again when the block is closed.
        return append(editedParts.body, previousKey)
    }

    private fun append(body: String, key: String): String = body + "\n\n" + marker(key)
    private fun marker(key: String): String = "<!-- ncnotes:color=$key -->"
}
