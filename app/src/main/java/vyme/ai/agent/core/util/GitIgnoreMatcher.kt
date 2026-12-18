package vyme.ai.agent.core.util

/**
 * gitignore style path matching (moderate implementation, no complete specification analysis):
 * - `*.ext`: Match files/directories with the same name extension at any level;
 * - `**` Wildcard prefix: starting at any level;
 * - Multi-segment pattern (such as `build/*.log`): match anywhere in the path segment sequence;
 * - leading `/` anchor: When [anchored] is true and there is no `**/` prefix, the pattern must start matching from the root path segment; When
 *   is false, it is treated conservatively as non-anchored (it is better to ignore more than to ignore it due to parsing failure).
 * Matching is based on the complete path segment sequence, and the caller needs to pass in the path segment relative to the workspace root.
 */
object GitIgnoreMatcher {

    /** Hits in any mode are ignored. */
    fun isIgnored(patterns: List<String>, parts: List<String>, anchored: Boolean = false): Boolean =
        patterns.any { matches(it, parts, anchored) }

    fun matches(pattern: String, parts: List<String>, anchored: Boolean = false): Boolean {
        var p = pattern.trim().trimEnd('/').trimStart('/')
        if (p.isEmpty()) return false
        // Double star wildcard prefix: starting at any level (anchored is ignored at this time, `**/` itself is non-anchored semantics)
        val recursive = p.startsWith("**/")
        if (recursive) p = p.removePrefix("**/")
        if (p.isEmpty()) return false
        // *.ext file pattern: match file names at any level
        if (p.startsWith("*.") && '/' !in p) {
            val ext = p.removePrefix("*.")
            return parts.any { it.endsWith(ext) }
        }
        val segs = p.split('/')
        if (segs.size > parts.size) return false
        val starts = if (anchored && !recursive) 0..0 else 0..(parts.size - segs.size)
        return starts.any { start ->
            segs.indices.all { i -> segMatch(segs[i], parts[start + i]) }
        }
    }

    /** Single segment matching: `**` and `*` wildcard segment, exact segment. */
    private fun segMatch(pattern: String, segment: String): Boolean {
        if (pattern == "**") return true
        if ('*' !in pattern) return pattern == segment
        // Handwriting escape: regular special characters plus backslash, `*` is directly expanded to `.*`.
        // (Regex.escape returns \Q...\E literal form in Kotlin 2.x, wildcards can no longer be expanded through replace)
        val escaped = buildString {
            for (ch in pattern) {
                if (ch == '*') append(".*")
                else if (ch in ".+?()[]{}\\^$|") append('\\').append(ch)
                else append(ch)
            }
        }
        return Regex("^$escaped$").matches(segment)
    }
}
