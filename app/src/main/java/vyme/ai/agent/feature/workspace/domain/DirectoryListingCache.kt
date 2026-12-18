package vyme.ai.agent.feature.workspace.domain

import java.util.LinkedHashMap

/**
 * Directory enumeration cache: container path → snapshot of the most recent **successful enumeration** of the directory's entries.
 *
 * Reason for existence: Every reconstruction of the file tree (expand/collapse/file changes/manual refresh) does not have to relistFiles all expanded
 * Directory - one time list in local mode is dozens or hundreds of stat, ROOT mode is one `su` fork + item-by-item stat fork,
 * Remote mode is a network round trip. If you expand a directory and then collapse it and then expand it again, there is no reason to read the contents again.
 *
 * Design Agreement (please read this paragraph first for long-term maintenance):
 * - **Only cache successful results**: Directories that failed to be enumerated will not be cached, they will be retried next time, and the error status will not stick;
 * - **Invalidation is completely event-driven**: This class does not provide TTL, and the correctness depends on the caller calling when the file changes
 *   [invalidate]/[invalidateTree] (see [planBrowseInvalidation]). The cost of missing failures is tree and disk ephemerality
 *   is inconsistent, so the caller must retain an entry pocket that can be manually refreshed in full;
 * - **Capacity limit**: When [maxEntries] is exceeded, the oldest entries will be eliminated in insertion order to prevent unbounded memory growth after the user expands the entire warehouse;
 * - **Thread Safety**: Internal `synchronized`, reading and writing are very fast (nanoseconds), and will not compete with listFiles IO locks.
 *
 * @param maxEntries The maximum number of cached directories; elimination means "discarding the entire directory" without any sub-cascading logic.
 */
class DirectoryListingCache(private val maxEntries: Int = DEFAULT_MAX_ENTRIES) {

    private data class Snapshot(val entries: List<FileEntry>)

    private val lock = Any()

    /** Insertion order LinkedHashMap: delete the oldest one from the beginning when eliminating. */
    private val map = LinkedHashMap<String, Snapshot>(16, 0.75f, false)

    /** Returns a list of entries on a hit; returns null on a miss (the caller is responsible for listFiles backfilling). */
    fun get(path: String): List<FileEntry>? = synchronized(lock) {
        map[path]?.entries
    }

    /** Write successful enumeration results; when the capacity is exceeded, the oldest entries are eliminated. */
    fun put(path: String, entries: List<FileEntry>) = synchronized(lock) {
        map.remove(path)
        map[path] = Snapshot(entries)
        while (map.size > maxEntries) {
            val eldest = map.keys.iterator().next()
            map.remove(eldest)
        }
    }

    /** Invalidate a single directory (its list is reread). It is no-op when the path does not exist. */
    fun invalidate(path: String) = synchronized(lock) {
        if (path.isNotEmpty()) map.remove(path)
    }

    /**
     * Invalid directory and all its descendants (used when the directory is deleted/moved): `path/...` children in the cache are discarded together.
     * Avoid displaying the old sublist after the directory is deleted and rebuilt.
     */
    fun invalidateTree(path: String) = synchronized(lock) {
        if (path.isEmpty()) return@synchronized
        map.remove(path)
        val prefix = "$path/"
        map.keys.iterator().let { iter ->
            while (iter.hasNext()) if (iter.next().startsWith(prefix)) iter.remove()
        }
    }

    /** Clear all (used when switching workspaces or manually refreshing by the user). */
    fun clear() = synchronized(lock) { map.clear() }

    /** The number of currently cached directories (for diagnosis/testing). */
    fun size(): Int = synchronized(lock) { map.size }

    companion object {
        /** Default capacity: Take the order of "number of directories actually expanded by the user", 256 directories × hundreds of entries per directory will not constitute memory pressure. */
        const val DEFAULT_MAX_ENTRIES = 256
    }
}
