package vyme.ai.agent.feature.git.domain.model

/**
 * Git submits the topology map domain model. Parsed by [vyme.ai.agent.feature.git.domain.GitRepository.graph]
 * `git log` (with `%P` parent hash) and `git for-each-ref` output and figure out the swimlane layout in pure Kotlin,
 * allows the UI to use Canvas to draw IDE-style branch colored connections. Pure data, no Android dependencies.
 */

/**
 * A submission record (for topology diagram). Add [parents] based on [GitCommit]: parent commit hash list,
 * One is a normal commit, two are merge commits, and empty is the root commit. Topological connections and swim lane assignments depend on this field.
 */
data class GraphCommit(
    val hash: String,
    val shortHash: String,
    val author: String,
    val date: String,
    val message: String,
    /** Submit the text (the paragraph after the message, if there is no text, it will be an empty string). */
    val body: String = "",
    /** Complete hash list of parent commits (in order of git output, first parent is the main line). */
    val parents: List<String>
) {
    /** Whether it is a merge commit (≥2 parent commits). Used to draw merged nodes. */
    val isMerge: Boolean get() = parents.size >= 2
}

/**
 * A reference (branch or tag) pointing to a commit. Used to mark branch names next to topology map nodes and color the branches.
 */
data class GitGraphRef(
    val name: String,
    /** true=local/remote branch, false=tag. */
    val isBranch: Boolean,
    /** Whether it is the branch where the current HEAD is located (only local branches may be true). */
    val isCurrent: Boolean,
    /** Whether it is a remote branch (under refs/remotes). */
    val isRemote: Boolean
)

/**
 * A connection line: from the swim lane where [fromLane] is located to the swim lane where [toLane] is located, corresponding to the parent-child relationship between two adjacent submissions.
 * Those in the same column are vertical lines, and those across columns are bifurcated/merged polylines. The color is mapped to the palette by the swim lane number, and the table is looked up when rendering the UI.
 */
data class GraphEdge(
    val fromLane: Int,
    val toLane: Int,
    /** The lane number to which this edge belongs (determines the color): the outgoing edge (fork) takes [fromLane] (the column of the commit that initiated the fork),
     *  Take [toLane] for the incoming edge (the merged branch line merges into it) (the parent branch line inherits the main color of its branch). * /
    val lane: Int,
    /** true=Merge into the edge (the parent branch merges into this submission from below, and draws the lower half of Bezier);
     *  false=Outside (this submission branches to the parent and draws the lower half of Bezier). * /
    val isMergeIn: Boolean
)

/**
 * Overall view of the topology map.
 *
 * @property commits A list of commits sorted by time from newest to oldest.
 * @property refs Each commit hash → list of refs (branch/tag) pointing to it, used for node side annotations.
 * @property lanes Each submission hash → the column number of its swim lane (starting from 0).
 * @property edges All connections between adjacent submissions (including forked/merged cross-swim lane edges), flat and ordered, generated in the order of submissions.
 * @property activeLanes Each commit hash → This line requires a list of active swim lane column numbers (including the column where this commit is located) running through vertical lines.
 *   Swim lanes that do not belong to this submission but are crossed by a branch are also listed in this column. The UI draws vertical lines accordingly to avoid breaks.
 * @property maxLane The maximum lane column number, which determines the Canvas width.
 * @property hasMore Whether there are older commits that can be loaded in pages. After the first batch of loading and writing operations are refreshed, it is determined whether the number of items returned in this batch reaches the page size;
 *   When the UI scrolls to the end, it is decided whether to trigger the next page. False at the end of history.
 */
data class GitGraph(
    val commits: List<GraphCommit>,
    val refs: Map<String, List<GitGraphRef>>,
    val lanes: Map<String, Int>,
    val edges: List<GraphEdge>,
    val activeTopLanes: Map<String, List<Int>>,
    val activeBottomLanes: Map<String, List<Int>>,
    val activeLanes: Map<String, List<Int>>,
    val maxLane: Int,
    val hasMore: Boolean = false
) {
    companion object {
        val EMPTY = GitGraph(emptyList(), emptyMap(), emptyMap(), emptyList(), emptyMap(), emptyMap(), emptyMap(), 0, false)
    }
}
