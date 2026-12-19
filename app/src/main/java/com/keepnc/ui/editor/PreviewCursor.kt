package com.keepnc.ui.editor

import kotlin.math.abs

/** Map a tap on rendered Markdown to a nearby insertion point in the unchanged Markdown source. */
internal object PreviewCursor {
    data class Body(val markdown: String, val start: Int)

    fun body(raw: String, title: String): Body {
        val trimmedTitle = title.trim()
        if (trimmedTitle.isNotBlank() && raw.substringBefore('\n').trim() == trimmedTitle) {
            var start = raw.indexOf('\n').let { if (it < 0) raw.length else it + 1 }
            while (start < raw.length && raw[start] == '\n') start++
            return Body(raw.substring(start), start)
        }
        return Body(raw, 0)
    }

    /**
     * Plain text maps exactly. Markdown removes syntax and may reformat whitespace, so prefer a
     * surrounding text anchor and use relative position only when no anchor can be matched.
     * Always return an offset in the original source, not a rewritten or rendered document.
     */
    fun sourceOffset(raw: String, title: String, rendered: String, offset: Int): Int {
        val body = body(raw, title)
        val tap = offset.coerceIn(0, rendered.length)
        if (rendered.isEmpty()) return raw.length
        if (body.markdown == rendered) return body.start + tap
        if (tap == 0) return body.start
        if (tap == rendered.length) return raw.length
        val estimated = (tap.toLong() * body.markdown.length / rendered.length).toInt()
        for (size in listOf(32, 16, 8, 4, 2, 1)) {
            // Delimiters can occur on either side of the cursor; try both sides as well as a centered anchor.
            val ranges = listOf(
                (tap - size / 2).coerceAtLeast(0) to (tap + (size + 1) / 2).coerceAtMost(rendered.length),
                (tap - size).coerceAtLeast(0) to tap,
                tap to (tap + size).coerceAtMost(rendered.length)
            )
            var best: Int? = null
            var bestDistance = Int.MAX_VALUE
            for ((start, end) in ranges) {
                val anchor = rendered.substring(start, end)
                if (anchor.isBlank()) continue
                var match = body.markdown.indexOf(anchor)
                while (match >= 0) {
                    val candidate = match + tap - start
                    val distance = abs(candidate - estimated)
                    if (distance < bestDistance) {
                        bestDistance = distance
                        best = candidate
                    }
                    match = body.markdown.indexOf(anchor, match + 1)
                }
            }
            if (best != null) return body.start + best
        }
        return body.start + estimated
    }

    /** Only the leading checkbox margin is a toggle target; tapping text opens the editor. */
    fun inCheckboxMargin(x: Float, textStart: Float, direction: Int, margin: Float): Boolean {
        val beforeText = (textStart - x) * direction
        return beforeText > 0f && beforeText <= margin
    }
}
