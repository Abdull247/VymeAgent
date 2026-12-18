package vyme.ai.agent.feature.workspace.domain

import vyme.ai.agent.core.watch.ChangeKind
import vyme.ai.agent.core.watch.FileChangeBatch

/**
 * Planned impact of a batch of file changes on [DirectoryListingCache].
 *
 * @property relistDirs Directory that needs to be re-read (no need to rebuild the tree when the collection is empty and [fullRefresh] is false).
 * @property dropTrees Directories that need to be dropped along with the descendant cache (delete - the directory may be deleted and rebuilt, the sublist can be deceiving).
 * @property fullRefresh When the details are truncated/batch cannot be parsed: only the "changed" signal is guaranteed, and the caller should clear the entire cache and rebuild.
 * @property gitignoreTouched root `.gitignore` was modified: the caller needs to discard the parsed ignore rule cache.
 */
data class BrowseInvalidation(
    val relistDirs: Set<String> = emptySet(),
    val dropTrees: Set<String> = emptySet(),
    val fullRefresh: Boolean = false,
    val gitignoreTouched: Boolean = false
) {
    val isEmpty: Boolean
        get() = !fullRefresh && relistDirs.isEmpty() && dropTrees.isEmpty() && !gitignoreTouched
}

/**
 * Translate [FileChangeBatch] into [BrowseInvalidation] (pure function, convenient for single testing).
 *
 * Rules and Reasons:
 * - When changing the path **P's parent directory** must be relisted - adding/deleting/renaming files changes the list of parent directories;
 * - **P itself** is also rearranged: under single-layer inotify semantics, P is a direct child of the subscription directory. If P is a directory, its internal changes
 *   arrives in the form of P's own changes (MODIFIED). Only by rearranging P can the expanded subtree be refreshed; the file path is a cheap idle;
 * - **DELETED directory** The entire tree is lost in the cache: after the path is deleted, all descendants in the cache are invalidated, and after the directory with the same name is rebuilt
 *   The sub-content may be completely different (paste overlay and checkout all fall into this category), and it is not enough to lose yourself;
 * - **truncated batch** details are truncated ([FileChangeBatch.truncated]), losing the basis for judgment one by one, and can only be cleared in full;
 * - **`<root>/.gitignore`** Reminds the caller to reread the ignore rule (the tree filters nodes by it) when touched.
 *
 * @param batch A batch window in the monitoring center.
 * @param rootPath Workspace container root path (used to identify whether `.gitignore` refers to the root level).
 */
fun planBrowseInvalidation(batch: FileChangeBatch, rootPath: String): BrowseInvalidation {
    if (batch.truncated) return BrowseInvalidation(fullRefresh = true)
    val relist = LinkedHashSet<String>()
    val drop = LinkedHashSet<String>()
    var gitignoreTouched = false
    val gitignorePath = "$rootPath/.gitignore"
    for (change in batch.changes) {
        val p = change.containerPath
        val parent = p.substringBeforeLast('/', "")
        if (parent.isNotEmpty()) relist.add(parent)
        if (p.isNotEmpty()) relist.add(p)
        if (change.kind == ChangeKind.DELETED) drop.add(p)
        if (p == gitignorePath) gitignoreTouched = true
    }
    return BrowseInvalidation(
        relistDirs = relist,
        dropTrees = drop,
        fullRefresh = false,
        gitignoreTouched = gitignoreTouched
    )
}
