package vyme.ai.agent.feature.agent.domain.prompt

import android.content.Context
import android.content.res.AssetManager
import vyme.ai.agent.feature.agent.domain.container.ContainerInstaller
import vyme.ai.agent.feature.workspace.domain.ProjectVymeRoot
import io.mockk.every
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Parsing/saving/deleting/rearranging four-level source clips: numbering identity, priority, and placement layer.
 *
 * Note: The local layer (`prompts/`) will only be resolved if the corresponding number exists in the built-in ** (see [PromptFragmentCatalog.resolve]),
 * Therefore, let assets expose a built-in file name `10-builtin.md`, and the local file with the same name will take effect.
 */
class PromptFragmentCatalogTest {

    private lateinit var root: File
    private lateinit var vymeDir: File
    private lateinit var workspaceDir: File
    private lateinit var catalog: PromptFragmentCatalog

    private val globalDir get() = File(vymeDir, "prompts.custom")
    private val localDir get() = File(vymeDir, "prompts")
    private val projectDir get() = File(File(workspaceDir, ".vyme"), "prompts.custom")

    @Before
    fun setUp() {
        root = Files.createTempDirectory("prompt-catalog-test").toFile()
        vymeDir = File(root, "vyme").apply { mkdirs() }
        workspaceDir = File(root, "workspace").apply { mkdirs() }
        globalDir.mkdirs()
        localDir.mkdirs()

        val context = mockk<Context>()
        val assets = mockk<AssetManager>()
        every { context.assets } returns assets
        every { assets.list(any()) } returns arrayOf(BUILTIN_NAME)
        val installer = mockk<ContainerInstaller>()
        every { installer.vymeDir } returns vymeDir
        val projectRoot = mockk<ProjectVymeRoot>()
        every { projectRoot.forPath(any()) } returns File(workspaceDir, ".vyme")

        catalog = PromptFragmentCatalog(context, installer, projectRoot)
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun write(dir: File, name: String, content: String): File {
        dir.mkdirs()
        return File(dir, name).apply { writeText(content) }
    }

    @Test
    fun list_Same number_Take the project layer with the highest priority() {
        write(globalDir, "10-g.md", "G")
        write(localDir, BUILTIN_NAME, "L")
        write(projectDir, "10-p.md", "P")

        val fragment = catalog.list(workspaceDir.path).first { it.number == 10 }

        assertEquals(PromptFragmentSource.PROJECT, fragment.source)
        assertEquals("P", fragment.content)
    }

    @Test
    fun list_No project layer_Roll back globally and then roll back locally() {
        write(localDir, BUILTIN_NAME, "L")
        write(globalDir, "10-g.md", "G")
        assertEquals(PromptFragmentSource.GLOBAL, catalog.list(workspaceDir.path).first { it.number == 10 }.source)

        globalDir.listFiles()!!.forEach { it.delete() }
        assertEquals(PromptFragmentSource.LOCAL, catalog.list(workspaceDir.path).first { it.number == 10 }.source)
    }

    @Test
    fun renderStatic_Splice the text in ascending order of numbers() {
        write(globalDir, "30-b.md", "BBB")
        write(globalDir, "10-a.md", "AAA")

        assertEquals("AAA\n\nBBB", catalog.renderStatic(workspaceDir.path))
    }

    @Test
    fun saveOverride_Write to the specified layer and clear the old number() {
        catalog.saveOverride(12, "x", "X", workspaceDir.path, target = PromptFragmentSource.GLOBAL)
        assertTrue(File(globalDir, "12-x.md").isFile)

        catalog.saveOverride(
            20, "x", "X", workspaceDir.path,
            target = PromptFragmentSource.GLOBAL, previousNumber = 12
        )
        assertFalse("The old number should be cleared", File(globalDir, "12-x.md").exists())
        assertTrue(File(globalDir, "20-x.md").isFile)
    }

    @Test
    fun deleteOverride_Remove writable overlay() {
        write(globalDir, "12-x.md", "X")
        assertTrue(catalog.deleteOverride(12, workspaceDir.path))
        assertFalse(File(globalDir, "12-x.md").exists())
    }

    @Test
    fun reorder_Renumber in new order and write to writable layer() {
        write(globalDir, "10-a.md", "A")
        write(globalDir, "30-b.md", "B")

        val original = catalog.list(workspaceDir.path)
        val reversed = original.reversed()
        assertTrue(catalog.reorder(reversed, workspaceDir.path))

        val after = catalog.list(workspaceDir.path)
        assertEquals("B", after.first { it.number == 10 }.content)
        assertEquals("A", after.first { it.number == 30 }.content)
    }

    private companion object {
        /** Built-in filename (number 10) made resolvable by the native layer. */
        const val BUILTIN_NAME = "10-builtin.md"
    }
}
