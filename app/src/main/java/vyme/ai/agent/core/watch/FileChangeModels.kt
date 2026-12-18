package vyme.ai.agent.core.watch

import vyme.ai.agent.core.util.GitIgnoreMatcher
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Change the listening root to which it belongs: workspace, AI configuration directory (`~/.vyme`), or other host directories specified by the subscriber. */
enum class ChangeRoot { WORKSPACE, VYME, OTHER }

/** Type of single change. Multiple changes to the same path within a batch window will be merged into one. */
enum class ChangeKind { CREATED, MODIFIED, DELETED }

/**
 * A file change. [containerPath] is the container perspective path (seen by AI/terminal) for direct use by consumers;
 * Use [hostPath] for consumers (such as synchronization engines) matched by host paths.
 */
data class FileChange(
    val root: ChangeRoot,
    val hostPath: String,
    val containerPath: String,
    val kind: ChangeKind
)

/**
 * Changes collected within a batch window. [changes] Duplication has been removed by path (the same path only appears once, kind has been merged);
 * [truncated] is true, which means that the details exceed the upper limit of the window and are truncated, and only the signal "there are changes within this range" is guaranteed.
 */
data class FileChangeBatch(
    val changes: List<FileChange>,
    val truncated: Boolean = false
)

/**
 * Subscription-side filtering rules: only affect "whether to enter a certain directory when recursing downwards" and "whether to report events in this directory."
 * The determination is only for the parent path segment, excluding the last segment - additions and deletions of the pruned directory itself will still be reported, and only the parent directory list will see it.
 *
 * deliberately does not contain any built-in ignore list: the pruning basis comes entirely from the subscriber ([ignoredNames] / [extraPatterns])
 * .gitignore ([followGitignore]) with the subscription root.
 */
data class WatchFilter(
    val ignoredNames: Set<String> = emptySet(),
    val extraPatterns: List<String> = emptyList(),
    val followGitignore: Boolean = true
) {
    companion object {
        val DEFAULT = WatchFilter()
    }
}

/** Directory pruning judgment (pure logic, convenient for single testing). */
class IgnoreRules internal constructor(
    private val ignoredNames: Set<String>,
    private val patterns: List<String>
) {
    /** [relativeParts] is the path segment relative to the subscription root (the caller only passes the parent segment, excluding the last segment). */
    fun isIgnoredDir(relativeParts: List<String>): Boolean {
        if (relativeParts.isEmpty()) return false
        if (ignoredNames.isNotEmpty() && relativeParts.any { it in ignoredNames }) return true
        return patterns.isNotEmpty() && GitIgnoreMatcher.isIgnored(patterns, relativeParts)
    }

    companion object {
        fun of(filter: WatchFilter, gitignorePatterns: List<String>): IgnoreRules =
            IgnoreRules(filter.ignoredNames, gitignorePatterns + filter.extraPatterns)
    }
}

/** Only requires UI subscription for the "changed" signal; the batch window has merged dense changes to the same directory into one. */
fun Flow<FileChangeBatch>.asDirtySignal(): Flow<Unit> = map { }

/** Convert the host absolute path to a path segment relative to [root]. The */
internal fun relativePartsOf(root: File, path: File): List<String> {
    val rootPath = root.absolutePath.trimEnd(File.separatorChar)
    val abs = path.absolutePath
    // prefix may be followed by `/` (Android/Linux) or `\` (Windows JVM, such as unit testing), both will be eaten
    val rel = if (abs == rootPath) "" else abs.removePrefix(rootPath).trimStart('/', '\\')
    return rel.split(File.separatorChar, '/').filter { it.isNotEmpty() }
}

/** Read the .gitignore of the subscription root (remove blank lines and comments, remove trailing slashes); if it does not exist or is unreadable, return empty. */
internal fun readGitignorePatterns(root: File): List<String> {
    val file = File(root, ".gitignore")
    if (!file.isFile) return emptyList()
    return runCatching {
        file.readLines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { it.removeSuffix("/") }
    }.getOrDefault(emptyList())
}

/**
 * Directory single-level snapshot: subkey name → tag. The file records mtime+size, and the directory only records the type (the directory's own mtime will follow its internal
 * Changes with additions and deletions, and inclusion in comparison will only be reported repeatedly with the subdirectory's own events).
 */
internal fun snapshotDir(dir: File): Map<String, String> {
    val children = dir.listFiles() ?: return emptyMap()
    val map = HashMap<String, String>(children.size)
    for (child in children) {
        map[child.name] =
            if (child.isDirectory) "d" else "f:${child.lastModified()}:${child.length()}"
    }
    return map
}

/** Compare the before and after snapshots and output the sub-item name → change type. */
internal fun diffSnapshot(
    prev: Map<String, String>,
    now: Map<String, String>
): List<Pair<String, ChangeKind>> {
    if (prev.isEmpty() && now.isEmpty()) return emptyList()
    val out = ArrayList<Pair<String, ChangeKind>>()
    for ((name, value) in now) {
        val old = prev[name]
        when {
            old == null -> out += name to ChangeKind.CREATED
            old != value -> out += name to ChangeKind.MODIFIED
        }
    }
    for (name in prev.keys) {
        if (name !in now) out += name to ChangeKind.DELETED
    }
    return out
}

/** Merge rules when the same path changes multiple times in one window. */
internal fun mergeKind(prev: ChangeKind, next: ChangeKind): ChangeKind = when {
    prev == next -> prev
    (prev == ChangeKind.CREATED && next == ChangeKind.DELETED) ||
        (prev == ChangeKind.DELETED && next == ChangeKind.CREATED) -> ChangeKind.MODIFIED
    else -> next
}