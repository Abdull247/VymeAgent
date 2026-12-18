package vyme.ai.agent.feature.agent.domain.skill

import vyme.ai.agent.testutil.TestFileAccessProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * [TestFileAccessProvider] that simulates the real machine ROOT channel semantics: the header read is truncated and returned by maxBytes
 * (corresponding to `head -c` of ROOT), and counts the calls of "head read/full text read/full text batch read" respectively.
 * Used to assert the cost level of loadSkill’s exact path.
 */
private class CountingFileAccessProvider(
    private val delegate: TestFileAccessProvider = TestFileAccessProvider()
) : vyme.ai.agent.feature.workspace.domain.FileAccessProvider by delegate {

    var headReadCalls = 0
    var fullReadCalls = 0
    var batchReadCalls = 0

    override fun readFile(path: String): String {
        fullReadCalls++
        return delegate.readFile(path)
    }

    override fun readFiles(paths: List<String>): Map<String, String> {
        batchReadCalls++
        return delegate.readFiles(paths)
    }

    override fun readFileHeads(paths: List<String>, maxBytes: Int): Map<String, String> {
        headReadCalls++
        val out = LinkedHashMap<String, String>(paths.size)
        for (p in paths) {
            runCatching { delegate.readFile(p) }.onSuccess { out[p] = it.take(maxBytes) }
        }
        return out
    }
}

/**
 * [SkillDirectoryScanner.locateAndRead] (loadSkill precise loading path) behavior and overhead test.
 *
 * Background: Old implementation loadInstructions = listSkills() full scan - read the full text of each skill under the ROOT channel once,
 * When there are 118 skills, a single loadSkill is su fork + all the text goes through the pipeline more than ten times, and ANR/crashback occurs directly on the main thread.
 * Newly implemented read-only file header matching frontmatter name, and only the full text of the file is read after hitting.
 */
class SkillDirectoryScannerLocateTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val provider = CountingFileAccessProvider()

    private fun writeSkill(dirName: String, content: String): File {
        val dir = File(tempFolder.root, dirName).apply { mkdirs() }
        return File(dir, "SKILL.md").apply { writeText(content) }
    }

    private val root: String get() = tempFolder.root.absolutePath

    @Test
    fun locate_matchesFrontmatterNameAndReadsOnlyOneFullFile() {
        // 5 skills, the text is large enough (8K cannot fit in the head), ensuring that the head can read ≠ the full text
        repeat(5) { i ->
            writeSkill("skill-$i", "---\nname: skill-$i\ndescription: d$i\n---\n" + "Positive".repeat(20_000))
        }

        val instructions = SkillDirectoryScanner.locateAndRead(provider, root, "skill-3")

        assertTrue(instructions != null && instructions.contains("Positive"))
        assertEquals("The text should only read the full text of the hit file once", 1, provider.fullReadCalls + provider.batchReadCalls)
        assertEquals("The head should be read in one batch", 1, provider.headReadCalls)
    }

    @Test
    fun locate_matchesByDirNameWhenFrontmatterNameMissing() {
        writeSkill("dir-only-skill", "---\ndescription: None name field \n---\nText")

        val instructions = SkillDirectoryScanner.locateAndRead(provider, root, "dir-only-skill")

        assertEquals("Text", instructions)
        assertEquals(1, provider.headReadCalls)
    }

    @Test
    fun locate_nameInFrontmatterWinsOverDirectoryName() {
        // The directory name is inconsistent with the frontmatter name: it must be hit by the frontmatter name (same semantics as scan)
        writeSkill("dir-a", "---\nname: real-name\n---\nText A")

        assertNull(SkillDirectoryScanner.locateAndRead(provider, root, "dir-a"))
        assertEquals("Text A", SkillDirectoryScanner.locateAndRead(provider, root, "real-name"))
    }

    @Test
    fun locate_caseInsensitive() {
        writeSkill("mixed-case", "---\nname: Mixed-Case\n---\nText")

        assertEquals("Text", SkillDirectoryScanner.locateAndRead(provider, root, "mixed-CASE"))
    }

    @Test
    fun locate_prefersSkillMdOverClaudeMd() {
        val dir = File(tempFolder.root, "dual").apply { mkdirs() }
        File(dir, "SKILL.md").writeText("---\nname: dual\n---\nSKILL Text")
        File(dir, "CLAUDE.md").writeText("---\nname: dual\n---\nCLAUDE text")

        assertEquals("SKILL Text", SkillDirectoryScanner.locateAndRead(provider, root, "dual"))
    }

    @Test
    fun locate_nestedDirectories() {
        val nested = File(tempFolder.root, "repo/skills/nested-skill").apply { mkdirs() }
        File(nested, "SKILL.md").writeText("---\nname: nested-skill\n---\nNested text")

        assertEquals("Nested text", SkillDirectoryScanner.locateAndRead(provider, root, "nested-skill"))
    }

    @Test
    fun locate_missingSkillReturnsNull() {
        writeSkill("exists", "---\nname: exists\n---\nText")

        assertNull(SkillDirectoryScanner.locateAndRead(provider, root, "not-exists"))
    }

    @Test
    fun locate_truncatedFrontmatterFallsBackToDirNameThenFullParse() {
        // The end mark of frontmatter exceeds the 8K header window: the header parsing cannot get the name (fallback directory name),
        // Only through full-text analysis can we get the real frontmatter name - both loading paths must return the text.
        val longDesc = "Draw".repeat(9_000)
        writeSkill(
            "deep-dir",
            "---\ndescription: \"$longDesc\"\nname: deep-name\n---\nreal text"
        )

        // Load by frontmatter name: Header cannot be matched → Fall back to full scan and still hit (equivalent to the old behavior)
        assertEquals("Real text", SkillDirectoryScanner.locateAndRead(provider, root, "deep-name"))
        // Load by directory name: Head hit → Read full text Return to text
        assertEquals("Real text", SkillDirectoryScanner.locateAndRead(provider, root, "deep-dir"))
    }

    @Test
    fun locate_emptyRootReturnsNull() {
        assertNull(SkillDirectoryScanner.locateAndRead(provider, root, "any"))
    }

    @Test
    fun locate_readFailureOnOneFileDoesNotBreakOthers() {
        writeSkill("broken", "---\nname: broken\n---\n") // Empty text, still parsable
        writeSkill("good", "---\nname: good\n---\nGood text")

        assertEquals("Good text", SkillDirectoryScanner.locateAndRead(provider, root, "good"))
    }
}
