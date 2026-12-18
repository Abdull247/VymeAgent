package vyme.ai.agent.feature.git.domain

import vyme.ai.agent.feature.git.domain.model.GitGraph
import vyme.ai.agent.feature.git.domain.model.GitGraphRef
import vyme.ai.agent.feature.git.domain.model.GraphCommit
import vyme.ai.agent.feature.git.domain.model.GraphEdge

/**
 * Submit pure Kotlin parsing and swimlane layout of topology diagram (IDE style). Stateless, no Android dependencies:
 * Input `git log` (with `%P` parent hash) mapped with refs, output [GitGraph] for UI to draw with Canvas.
 */
internal object GitGraphBuilder {

    /** Parsing `git log --pretty=format:%H%x1f%h%x1f%an%x1f%ar%x1f%s%x1f%P%x1f%b` outputs a [GraphCommit] list. * /
    fun parseGraphCommits(raw: String): List<GraphCommit> =
        raw.split('\n').mapNotNull { line ->
            // The fields are separated by 0x1f: the submission information/author name may contain '|' (actual measurement of 7aba60f submission information containing '|' has caused
            // split('|') resolves parents into false parents, and the submission is misjudged as merge and generates ghost lanes).
            val parts = line.removeSuffix("\r").split('\u001f')
            if (parts.size < 6) null
            else {
                val parents = parts[5].split(' ').filter { it.isNotBlank() }
                GraphCommit(parts[0], parts[1], parts[2], parts[3], parts[4], parents = parents, body = parts.getOrNull(6) ?: "")
            }
        }

    /**
     * Recompute swimlane layout and assemble [GitGraph] for complete commit list. [refs] is the full refs-by-commit mapping passed in from the outside,
     * Filter to only entries with loaded submission hash, reducing the amount of data passed to the UI (full amount 3000+ → only dozens of items in the current view).
     */
    fun buildGraph(
        commits: List<GraphCommit>,
        refs: Map<String, List<GitGraphRef>>,
        hasMore: Boolean
    ): GitGraph {
        if (commits.isEmpty()) return GitGraph.EMPTY
        val commitHashes = commits.mapTo(HashSet()) { it.hash }
        val filteredRefs = refs.filterKeys { it in commitHashes }
        val layout = computeLanes(commits)
        return GitGraph(
            commits,
            filteredRefs,
            layout.lanes,
            layout.edges,
            layout.activeTopLanes,
            layout.activeBottomLanes,
            layout.activeLanes,
            layout.maxLane,
            hasMore
        )
    }

    /**
     * Pure Kotlin swim lane allocation algorithm (IDE style topology layout).
     *
     * Maintain the "active swim lane" array `active: Array<String?>`, and each slot records the commit hash currently occupying that column.
     * Process commits from newest to oldest (consistent with git log output):
     * - Find out whether the current submission already occupies a swim lane (its hash is already in active, that is, occupied by the parent reference of a child submission) → reuse the swim lane as the current column.
     * - If it is not occupied, take the leftmost free slot as the new swim lane (this submission is the latest submission of a certain branch and is not referenced by any sub-submission).
     * - Record the currently committed lane.
     * - The column numbers of all non-empty slots in [active] at the moment of the snapshot are [GitGraph.activeLanes] for this commit: these lanes
     *   Continue from the previous row and pass through this row. The UI needs to draw through vertical lines for them to prevent the branch lines from breaking in the middle row.
     * - Process parent submission: If the first parent does not occupy the space, it will reuse the current submitted swim lane (mainline continuation), if it is already in other active swim lanes,
     *   Generate a spanning list edge and release the current swim lane (the main line jumps the column); the remaining parents (the second and subsequent merged) allocate swim lanes respectively——
     *   If the parent is already in an active swim lane, it will be reused, otherwise the leftmost free slot will be used.
     * - If the current commit has no parent (root commit), its swim lane is released.
     * - Generate a [GraphEdge] for each parent at the same time: when the first parent spans columns, it is the outgoing edge (fromLane=current column, toLane=parent column,
     *   lane=current column); when the first parent is in the same column, it is a vertical edge. The remaining parents are merged into edges (fromLane=current column, toLane=parent column,
     *   lane=parent column), merging polylines across columns.
     *
     * The parent submission may not be within the current limit range (the corresponding submission record cannot be found in the hash in active), and the swim lane occupancy is still retained at this time.
     * to maintain connection continuity until it is released by a subsequent commit.
     */
    private fun computeLanes(commits: List<GraphCommit>): GraphLayout {
        val commitMap = commits.associateBy { it.hash }
        val lanes = mutableMapOf<String, Int>()
        val edges = mutableListOf<GraphEdge>()
        val activeTopLanes = mutableMapOf<String, List<Int>>()
        val activeBottomLanes = mutableMapOf<String, List<Int>>()
        val activeLanes = mutableMapOf<String, List<Int>>()
        // Active swim lane: The slot index is the column number, and the value is the commit hash occupying the column (or null=idle).
        val active = mutableListOf<String?>()
        var maxLane = 0

        for (commit in commits) {
            // Whether the current commit has been occupied by the parent reference of a child commit.
            var lane = active.indexOf(commit.hash)
            if (lane < 0) {
                // Not occupied: Take the leftmost free slot.
                lane = active.indexOf(null)
                if (lane < 0) {
                    lane = active.size
                    active.add(commit.hash)
                } else {
                    active[lane] = commit.hash
                }
            }
            if (lane > maxLane) maxLane = lane
            lanes[commit.hash] = lane

            // Active lane in the upper half of the snapshot (0 -> centerY): At this time, the active reaction enters the branch channel above and in front of this node.
            val topSnapshot = active.mapIndexedNotNull { idx, h -> if (h != null) idx else null }
            activeTopLanes[commit.hash] = topSnapshot

            if (commit.parents.isEmpty()) {
                // Root commit: Snapshot the second half after releasing the current swim lane.
                active[lane] = null
                val botSnapshot = active.mapIndexedNotNull { idx, h -> if (h != null) idx else null }
                activeBottomLanes[commit.hash] = botSnapshot
                activeLanes[commit.hash] = botSnapshot
                continue
            }

            // The first parent reuses the current swim lane (mainline continuation).
            val parents = commit.parents
            val firstParent = parents[0]
            val firstParentLane = active.indexOf(firstParent)
            if (firstParentLane >= 0 && firstParentLane != lane) {
                edges.add(GraphEdge(lane, firstParentLane, lane, isMergeIn = false))
                active[lane] = null
            } else {
                edges.add(GraphEdge(lane, lane, lane, isMergeIn = false))
                active[lane] = firstParent
            }

            // The remaining parents (the second and subsequent merged ones): Priority is given to reusing the swim lanes in the active list that can subsequently inherit the parent, otherwise new swim lanes are allocated.
            for (i in 1 until parents.size) {
                val p = parents[i]
                val existing = active.indexOf(p)
                val pLane = if (existing >= 0) {
                    existing
                } else {
                    // Find whether there is a placeholder submission X (not the current column) in active. The parent reference of X directly contains p.
                    // If yes, it means that p is the parent of X and will naturally inherit the column after X is processed. The incoming edge will directly point to the column without preempting active.
                    val reuse = active.indexOfFirst { aHash ->
                        aHash != null && active.indexOf(aHash) != lane && commitMap[aHash]?.parents?.contains(p) == true
                    }
                    if (reuse >= 0) {
                        reuse
                    } else {
                        val free = active.indexOf(null)
                        if (free < 0) {
                            active.add(p)
                            active.size - 1
                        } else {
                            active[free] = p
                            free
                        }
                    }
                }
                if (pLane > maxLane) maxLane = pLane
                edges.add(GraphEdge(lane, pLane, pLane, isMergeIn = true))
            }

            // Active swim lane in the lower half of the snapshot (centerY -> height): the branch channel that leaves this node downward after all parents are allocated.
            val botSnapshot = active.mapIndexedNotNull { idx, h -> if (h != null) idx else null }
            activeBottomLanes[commit.hash] = botSnapshot
            activeLanes[commit.hash] = botSnapshot
        }
        return GraphLayout(lanes, edges, activeTopLanes, activeBottomLanes, activeLanes, maxLane)
    }

    /** Output of [computeLanes]: swim lane map + edge list + active swim lane snapshot per row + maximum column number. */
    private class GraphLayout(
        val lanes: Map<String, Int>,
        val edges: List<GraphEdge>,
        val activeTopLanes: Map<String, List<Int>>,
        val activeBottomLanes: Map<String, List<Int>>,
        val activeLanes: Map<String, List<Int>>,
        val maxLane: Int
    )
}
