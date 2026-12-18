package vyme.ai.agent.feature.agent.domain.subagent

import vyme.ai.agent.feature.agent.domain.model.AgentMode
import vyme.ai.agent.testutil.TestFileAccessProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AgentDefinitionParserTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val provider = TestFileAccessProvider()

    /**
     * The path in the resolver contract is the **container path** (POSIX delimiter, see [AgentDefinitionSource] spelled with `"$base/${entry.name}"`),
     * For name rollback, press `/` to get basename. On Windows `absolutePath` If you use a backslash and pass it in directly, you will not be able to get the file name.
     * Here, it is first normalized into a container path.
     */
    private fun parseFile(file: File): AgentDefinition? =
        AgentDefinitionParser.parse(provider, file.absolutePath.replace(File.separatorChar, '/'))

    private fun write(name: String, content: String): File =
        File(tempFolder.root, name).apply { writeText(content) }

    @Test
    fun parse_fullFrontmatter() {
        val file = write(
            "researcher.md",
            """
            ---
            name: researcher
            description: Readonly research
            provider: DeepSeek
            model: deepseek-reasoner
            reasoningEffort: high
            mode: plan
            tools: [readFile, search]
            disallowedTools: [Bash]
            inject: [base, projectRules]
            ---
            You are a research expert.
            """.trimIndent()
        )

        val def = parseFile(file)!!

        assertEquals("researcher", def.name)
        assertEquals("Read-only survey", def.description)
        assertEquals("DeepSeek", def.providerId)
        assertEquals("deepseek-reasoner", def.model)
        assertEquals("high", def.reasoningEffort)
        assertEquals(AgentMode.PLAN, def.mode)
        assertEquals(listOf("readFile", "search"), def.allowedTools)
        assertEquals(listOf("Bash"), def.disallowedTools)
        assertEquals(setOf(InjectPart.BASE, InjectPart.PROJECT_RULES), def.inject)
        assertEquals("You are a research expert.", def.prompt)
    }

    @Test
    fun parse_nameFallsBackToFileName() {
        val def = parseFile(write("coder.md", "---\ndescription: Writing code \n---\nText"))!!

        assertEquals("coder", def.name)
    }

    @Test
    fun parse_defaultsWhenInjectOmitted() {
        val def = parseFile(write("a.md", "---\nname: a\n---\nText"))!!

        assertEquals(AgentDefinition.DEFAULT_INJECT, def.inject)
        assertTrue(def.allowedTools.isEmpty())
        assertTrue(def.disallowedTools.isEmpty())
        assertNull(def.providerId)
        assertNull(def.model)
        assertNull(def.reasoningEffort)
        assertNull(def.mode)
    }

    @Test
    fun parse_injectNoneMeansNoInjection() {
        val def = parseFile(write("a.md", "---\nname: a\ninject: [none]\n---\nText"))!!

        assertTrue(def.inject.isEmpty())
    }

    /** Fall back to the default when all values are illegal, to avoid losing the entire context if you write a wrong word. */
    @Test
    fun parse_invalidInjectFallsBackToDefault() {
        val def = parseFile(write("a.md", "---\nname: a\ninject: [bogus]\n---\ntext"))!!

        assertEquals(AgentDefinition.DEFAULT_INJECT, def.inject)
    }

    @Test
    fun parse_toolsAcceptsCommaSeparatedString() {
        val def = parseFile(
            write("a.md", "---\nname: a\ntools: readFile, search\n---\nText")
        )!!

        assertEquals(listOf("readFile", "search"), def.allowedTools)
    }

    @Test
    fun parse_invalidReasoningEffortIgnored() {
        val def = parseFile(
            write("a.md", "---\nname: a\nreasoningEffort: turbo\n---\ntext")
        )!!

        assertNull(def.reasoningEffort)
        assertNull(def.mode)
    }

    @Test
    fun parse_blankPromptReturnsNull() {
        assertNull(parseFile(write("a.md", "---\nname: a\n---\n   \n")))
    }

    @Test
    fun parse_noFrontmatterTreatsWholeFileAsPrompt() {
        val def = parseFile(write("plain.md", "Only text"))!!

        assertEquals("plain", def.name)
        assertEquals("Only text", def.prompt)
    }

    @Test
    fun scan_onlyTopLevelMarkdownSortedByName() {
        write("b.md", "---\nname: b\n---\nText")
        write("a.md", "---\nname: a\n---\nText")
        write("notes.txt", "Not a definition")
        File(tempFolder.root, "nested").mkdirs()
        File(File(tempFolder.root, "nested"), "c.md").writeText("---\nname: c\n---\nText")

        val defs = AgentDefinitionDirectoryScanner.scan(provider, tempFolder.root.absolutePath)

        assertEquals(listOf("a", "b"), defs.map { it.name })
    }

    @Test
    fun scan_missingRootReturnsEmpty() {
        assertTrue(AgentDefinitionDirectoryScanner.scan(provider, File(tempFolder.root, "not-exists").absolutePath).isEmpty())
    }

    /**
     * Set the page to be saved to disk using serialize, and reading it back must be exactly the same as what was saved;
     * The colons, pound signs, and quotation marks in the description are the hardest hit areas of YAML and are specially put into the measurement data.
     */
    @Test
    fun serialize_roundTripsThroughParse() {
        val text = AgentDefinitionParser.serialize(
            name = "researcher",
            description = "Read-only research: search for location first, then readFile to verify #1 priority, don’t change the file",
            providerId = "deepseek",
            model = "deepseek-reasoner",
            reasoningEffort = "high",
            mode = AgentMode.PLAN,
            allowedTools = listOf("readFile", "search"),
            disallowedTools = listOf("Bash"),
            inject = setOf(InjectPart.BASE, InjectPart.PROJECT_RULES),
            prompt = "You are a research expert. \n\nThe conclusion should be cited with file:line number."
        )

        val def = parseFile(write("researcher.md", text))!!

        assertEquals("researcher", def.name)
        assertEquals("Read-only research: search for location first, then readFile to verify #1 priority, don’t change the file", def.description)
        assertEquals("deepseek", def.providerId)
        assertEquals("deepseek-reasoner", def.model)
        assertEquals("high", def.reasoningEffort)
        assertEquals(AgentMode.PLAN, def.mode)
        assertEquals(listOf("readFile", "search"), def.allowedTools)
        assertEquals(listOf("Bash"), def.disallowedTools)
        assertEquals(setOf(InjectPart.BASE, InjectPart.PROJECT_RULES), def.inject)
        assertEquals("You are a research expert. \n\nThe conclusion should be cited with file:line number.", def.prompt)
    }

    /** A null injection set must be written as [none]: omission will be interpreted as the default injection item, which is exactly the opposite of the user's choice. */
    @Test
    fun serialize_emptyInjectStaysEmptyAfterParse() {
        val text = AgentDefinitionParser.serialize(
            name = "bare",
            description = "",
            providerId = null,
            model = null,
            reasoningEffort = null,
            allowedTools = emptyList(),
            disallowedTools = emptyList(),
            inject = emptySet(),
            prompt = "Only use your own prompt words."
        )

        val def = parseFile(write("bare.md", text))!!

        assertTrue(def.inject.isEmpty())
        assertNull(def.providerId)
        assertNull(def.model)
        assertNull(def.reasoningEffort)
        assertNull(def.mode)
        assertTrue(def.allowedTools.isEmpty())
    }

    @Test
    fun isValidName_rejectsPathSeparatorsAndEmpty() {
        assertTrue(AgentDefinitionRepository.isValidName("researcher"))
        assertTrue(AgentDefinitionRepository.isValidName("Code Review"))
        assertFalse(AgentDefinitionRepository.isValidName(""))
        assertFalse(AgentDefinitionRepository.isValidName("  "))
        assertFalse(AgentDefinitionRepository.isValidName(".."))
        assertFalse(AgentDefinitionRepository.isValidName("a/b"))
        assertFalse(AgentDefinitionRepository.isValidName("a:b"))
        assertFalse(AgentDefinitionRepository.isValidName("a".repeat(41)))
    }
}
