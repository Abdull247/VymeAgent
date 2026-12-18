package vyme.ai.agent.core.util

/**
 * Line-level text diffing (LCS). Used to change old_string→new_string of edit_file once
 * Rendered into a "+Added/-Deleted/Context" difference view, similar to Claude's diff display.
 *
 * Unified text format: Column 0 of each line is the mark bit (`+` Add / `-` Delete / ` ` Context),
 * The rest is the original line content. In this way, even if the code itself starts with +/-, there will be no ambiguity - only the first column will be used as a mark when parsing.
 * The remaining substring(1) is the original text.
 */
object LineDiff {

    enum class LineType { ADD, REMOVE, CONTEXT }

    data class DiffLine(val type: LineType, val text: String)

    /** Calculate the row-level difference of [oldText] → [newText]. */
    fun diff(oldText: String, newText: String): List<DiffLine> {
        val a = oldText.split("\n")
        val b = newText.split("\n")
        val n = a.size
        val m = b.size

        // LCS length table: dp[i][j] = the longest common subsequence length of a[i..] and b[j..].
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                dp[i][j] = if (a[i] == b[j]) {
                    dp[i + 1][j + 1] + 1
                } else {
                    maxOf(dp[i + 1][j], dp[i][j + 1])
                }
            }
        }

        val out = ArrayList<DiffLine>(n + m)
        var i = 0
        var j = 0
        while (i < n && j < m) {
            when {
                a[i] == b[j] -> { out.add(DiffLine(LineType.CONTEXT, a[i])); i++; j++ }
                dp[i + 1][j] >= dp[i][j + 1] -> { out.add(DiffLine(LineType.REMOVE, a[i])); i++ }
                else -> { out.add(DiffLine(LineType.ADD, b[j])); j++ }
            }
        }
        while (i < n) { out.add(DiffLine(LineType.REMOVE, a[i])); i++ }
        while (j < m) { out.add(DiffLine(LineType.ADD, b[j])); j++ }
        return out
    }

    /** is rendered as unified text: each line starts with `+`/`-`/` `. */
    fun toUnified(oldText: String, newText: String): String =
        diff(oldText, newText).joinToString("\n") { line ->
            when (line.type) {
                LineType.ADD -> "+${line.text}"
                LineType.REMOVE -> "-${line.text}"
                LineType.CONTEXT -> " ${line.text}"
            }
        }
}
