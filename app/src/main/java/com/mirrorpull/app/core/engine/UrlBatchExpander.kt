package com.mirrorpull.app.core.engine

/**
 * Pure-JVM helper for extracting HTTP/HTTPS URLs from pasted/shared text and expanding
 * aria2-style numeric batch ranges such as:
 *   https://example.com/archive.part[01-05].rar
 *   https://example.com/img_[1-10:2].jpg
 */
object UrlBatchExpander {

    private const val MAX_EXPANDED_PER_PATTERN = 50
    private val URL_REGEX = Regex("""https?://[^\s<>"']+""")
    private val RANGE_REGEX = Regex("""\[(\d+)-(\d+)(?::(\d+))?]""")

    /**
     * Parses multi-line user input (or raw clipboard text) into a clean, deduplicated list of URLs,
     * expanding any `[start-end]` or `[start-end:step]` numeric ranges.
     */
    fun expandInput(raw: String): List<String> {
        val results = linkedSetOf<String>()
        raw.lineSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .forEach { line ->
                val matches = URL_REGEX.findAll(line).map { it.value.trimEnd(',', ';', ')') }.toList()
                val candidates = if (matches.isNotEmpty()) matches else listOf(line)
                candidates.forEach { url ->
                    if (url.startsWith("http://") || url.startsWith("https://")) {
                        results.addAll(expandPattern(url))
                    }
                }
            }
        return results.toList()
    }

    fun expandPattern(url: String): List<String> {
        val match = RANGE_REGEX.find(url) ?: return listOf(url)
        val startStr = match.groupValues[1]
        val endStr = match.groupValues[2]
        val stepStr = match.groupValues[3]

        val start = startStr.toIntOrNull() ?: return listOf(url)
        val end = endStr.toIntOrNull() ?: return listOf(url)
        val step = (stepStr.toIntOrNull() ?: 1).coerceAtLeast(1)
        if (end < start) return listOf(url)

        val padWidth = if (startStr.startsWith("0") && startStr.length > 1) startStr.length else 0
        val out = mutableListOf<String>()
        var v = start
        while (v <= end && out.size < MAX_EXPANDED_PER_PATTERN) {
            val formatted = if (padWidth > 0) v.toString().padStart(padWidth, '0') else v.toString()
            out += url.replaceRange(match.range, formatted)
            v += step
        }
        return out.ifEmpty { listOf(url) }
    }

    fun containsHttpUrl(text: String?): Boolean =
        !text.isNullOrBlank() && URL_REGEX.containsMatchIn(text)
}
