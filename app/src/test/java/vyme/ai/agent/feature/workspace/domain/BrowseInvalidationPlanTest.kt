package vyme.ai.agent.feature.workspace.domain

import vyme.ai.agent.core.watch.ChangeKind
import vyme.ai.agent.core.watch.ChangeRoot
import vyme.ai.agent.core.watch.FileChange
import vyme.ai.agent.core.watch.FileChangeBatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowseInvalidationPlanTest {

    private val root = "/workspace"

    private fun change(path: String, kind: ChangeKind) =
        FileChange(ChangeRoot.WORKSPACE, "/host$path", path, kind)

    @Test
    fun createNewFileInvalidParentDirectory() {
        val plan = planBrowseInvalidation(
            FileChangeBatch(listOf(change("/workspace/src/main.kt", ChangeKind.CREATED))), root
        )
        assertFalse(plan.fullRefresh)
        assertTrue("/workspace/src" in plan.relistDirs)
        assertTrue(plan.dropTrees.isEmpty())
    }

    @Test
    fun modifyFilesInvalidateBothItselfAndTheParentDirectoryAtTheSameTime() {
        val plan = planBrowseInvalidation(
            FileChangeBatch(listOf(change("/workspace/src/main.kt", ChangeKind.MODIFIED))), root
        )
        assertTrue("/workspace/src" in plan.relistDirs)
        assertTrue("/workspace/src/main.kt" in plan.relistDirs)
        assertTrue(plan.dropTrees.isEmpty())
    }

    @Test
    fun deleteDirectoryWholeTreeDiscarded() {
        val plan = planBrowseInvalidation(
            FileChangeBatch(listOf(change("/workspace/build", ChangeKind.DELETED))), root
        )
        assertTrue("/workspace/build" in plan.dropTrees)
        assertTrue("/workspace" in plan.relistDirs)
    }

    @Test
    fun truncateBatchOnlyFullRefresh() {
        val plan = planBrowseInvalidation(
            FileChangeBatch(emptyList(), truncated = true), root
        )
        assertTrue(plan.fullRefresh)
    }

    @Test
    fun rootgitignorebeenChangedReminderToReReadTheRules() {
        val plan = planBrowseInvalidation(
            FileChangeBatch(listOf(change("/workspace/.gitignore", ChangeKind.MODIFIED))), root
        )
        assertTrue(plan.gitignoreTouched)
    }

    @Test
    fun nestedDirectoriesgitignoreNotCountingRootLevel() {
        val plan = planBrowseInvalidation(
            FileChangeBatch(listOf(change("/workspace/sub/.gitignore", ChangeKind.MODIFIED))), root
        )
        assertFalse(plan.gitignoreTouched)
    }

    @Test
    fun emptyBatchPlanIsEmpty() {
        val plan = planBrowseInvalidation(FileChangeBatch(emptyList()), root)
        assertTrue(plan.isEmpty)
    }

    @Test
    fun changesToTheRootPathItselfOnlyInvalidateTheRoot() {
        val plan = planBrowseInvalidation(
            FileChangeBatch(listOf(change("/workspace", ChangeKind.MODIFIED))), root
        )
        assertEquals(setOf("/workspace"), plan.relistDirs)
    }
}
