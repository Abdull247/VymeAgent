package vyme.ai.agent.feature.workspace.domain

import vyme.ai.agent.feature.agent.domain.device.DeviceRootEngine
import java.io.File

/**
 * [DeviceRootFileAccess] Script generation and output analysis for directory enumeration (pure function, no Android dependencies, single testable).
 *
 * Why rewrite: The old implementation is "one su fork + one stat fork for each item" - a directory of 100 items requires about 100 process creations,
 * It takes several seconds to expand the file tree on a large directory. Now a `find -printf` gets back all attributes, and the process creation is reduced from N+1 to 1.
 *
 * Output protocol (`\0` separated between records, `\t` between fields): `type \t size \t mtime \t mode \t name`.
 * Select `\0` because the file name can contain tab characters or even newlines (the old implementation of splitting by line + tab will parse these names incorrectly.
 * This is a known limitation and will be repaired this time); name is the last paragraph, and the internal tabs are re-spelled by the parsing end.
 *
 * Bottom line: `find -printf` relies on toybox/GNU find (toybox of Android 7+ already supports it). Very few builds do not support it
 * The command exits non-zero, the caller falls back to [legacyScript] (old itemized stat semantics), the behavior is unchanged, but it returns to the slow path.
 */
internal object DeviceRootListing {

    /** find version script: If cd fails, the old convention of exit 2 (NoSuchFileException) will be used. */
    fun findScript(real: String): String =
        "cd ${DeviceRootEngine.shellQuote(real)} 2>/dev/null || exit 2; " +
            "find -L . -mindepth 1 -maxdepth 1 -printf '%y\\t%s\\t%T@\\t%m\\t%f\\0'"

    /** Old version of the script (all in all): traverse wildcards after cd, and get size|time|permissions from stat item by item. */
    fun legacyScript(real: String): String =
        "cd ${DeviceRootEngine.shellQuote(real)} 2>/dev/null || exit 2; " +
            "for f in * .[!.]* ..?*; do " +
            "[ -e \"\$f\" ] || [ -L \"\$f\" ] || continue; " +
            "if [ -d \"\$f\" ]; then t=d; elif [ -f \"\$f\" ]; then t=f; else t=o; fi; " +
            "sm=\$(stat -c '%s|%Y|%A' \"\$f\" 2>/dev/null); " +
            "printf '%s\\t%s\\t%s\\n' \"\$t\" \"\${sm:-0|0|-}\" \"\$f\"; " +
            "done"

    /**
     * Parse the output of [findScript]. [real] is the real machine absolute path to the directory, used to backfill [FileEntry.localFile].
     * Illegal records (insufficient fields, empty names) are skipped; statistics of missing fields are given to 0, and permissions are given to "rwx" (consistent with the default of the old implementation).
     */
    fun parseFindOutput(output: String, real: String): List<FileEntry> {
        val out = ArrayList<FileEntry>()
        for (record in output.split('\u0000')) {
            if (record.isEmpty()) continue
            val p1 = record.indexOf('\t')
            val p2 = if (p1 >= 0) record.indexOf('\t', p1 + 1) else -1
            val p3 = if (p2 >= 0) record.indexOf('\t', p2 + 1) else -1
            val p4 = if (p3 >= 0) record.indexOf('\t', p3 + 1) else -1
            if (p1 < 0 || p2 < 0 || p3 < 0 || p4 < 0) continue
            val type = record.substring(0, p1)
            val size = record.substring(p1 + 1, p2).toLongOrNull() ?: 0L
            // %T@ is in the form of "1729165800.0123456789": only round seconds (millisecond precision is sufficient for file trees and file details)
            val mtime = record.substring(p2 + 1, p3).substringBefore('.').toLongOrNull() ?: 0L
            val mode = record.substring(p3 + 1, p4)
            val name = record.substring(p4 + 1)
            if (name.isEmpty()) continue
            out += FileEntry(
                name = name,
                isDirectory = type == "d",
                size = size,
                lastModified = mtime * 1000,
                localFile = File(real, name),
                permissions = permissionsFromOctal(mode)
            )
        }
        return out
    }

    /**
     * Parse the output of [legacyScript] (old format: `type \t size|mtime|perm \t name`, line separated).
     * name can contain tab (the old implementation uses subList to spell it back), and the same semantics are maintained here.
     */
    fun parseLegacyOutput(output: String, real: String): List<FileEntry> {
        return output.lineSequence()
            .filter { it.isNotEmpty() }
            .mapNotNull { line ->
                val parts = line.split('\t')
                if (parts.size < 3) return@mapNotNull null
                val name = parts.subList(2, parts.size).joinToString("\t")
                if (name.isEmpty()) return@mapNotNull null
                val meta = parts[1].split('|')
                FileEntry(
                    name = name,
                    isDirectory = parts[0] == "d",
                    size = meta.getOrNull(0)?.toLongOrNull() ?: 0L,
                    lastModified = (meta.getOrNull(1)?.toLongOrNull() ?: 0L) * 1000,
                    localFile = File(real, name),
                    permissions = meta.getOrNull(2)?.takeIf { it.length >= 4 }?.substring(1, 4) ?: "rwx"
                )
            }
            .toList()
    }

    /**
     * `stat`/`find` octal permission string (such as "644", "40755") → owner bit rwx triple string (such as "rw-").
     * only takes the highest bit (owner) of the last three digits, which is consistent with the semantics of the old implementation of taking `stat -c %A` and then taking the first three digits of `-rwx`;
     * The setuid/sticky and group/other bits are meaningless for displaying the file tree and file details and are not displayed.
     * Returns "rwx" when it cannot be parsed (the root perspective can read, write and execute by default).
     */
    fun permissionsFromOctal(octal: String): String {
        val digits = octal.filter { it.isDigit() }.takeLast(3)
        if (digits.length < 3 || digits.any { it !in '0'..'7' }) return "rwx"
        val v = digits[0] - '0'
        return buildString {
            append(if (v and 4 != 0) 'r' else '-')
            append(if (v and 2 != 0) 'w' else '-')
            append(if (v and 1 != 0) 'x' else '-')
        }
    }
}
