package vyme.ai.agent.feature.agent.domain.skill

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkillRelevanceMatcherTest {

    private fun skill(name: String, description: String) =
        Skill(name = name, description = description, instructions = "body")

    private val rootSkills = listOf(
        skill("root-toolkit", "Special process for executing commands, flashing and rescuing bricks as root"),
        skill("pdf-report", "Render Markdown into PDF report")
    )

    @Test
    fun matchesOnNameAndDescriptionTerms() {
        val hint = SkillRelevanceMatcher.buildHint(rootSkills, "My phone has become bricked. Please help me save it. Root is required.")
        assertNotNull(hint)
        assertTrue(hint!!.contains("root-toolkit"))
        assertFalse("unrelated skill should not appear", hint.contains("pdf-report"))
        assertTrue(hint.contains("loadSkill"))
        assertTrue(hint.contains("ignore this block"))
    }

    @Test
    fun unrelatedInput_returnsNull() {
        assertNull(SkillRelevanceMatcher.buildHint(rootSkills, "The weather is nice today, let’s chat casually"))
    }

    @Test
    fun slashCommandInput_returnsNull() {
        // A `/skill-name` slash command already injects the skill body this turn; no loadSkill hint.
        assertNull(SkillRelevanceMatcher.buildHint(rootSkills, "/root-toolkit save brick"))
    }

    @Test
    fun emptySkillsOrBlankInput_returnsNull() {
        assertNull(SkillRelevanceMatcher.buildHint(emptyList(), "Save Brick"))
        assertNull(SkillRelevanceMatcher.buildHint(rootSkills, "   "))
    }

    @Test
    fun capsAtThreeSkills() {
        val skills = (1..10).map { skill("skill-$it", "Universal brick-saving root process instructions") }
        val hint = SkillRelevanceMatcher.buildHint(skills, "Save brick and root")
        assertNotNull(hint)
        val listed = hint!!.lines().filter { it.startsWith("- skill-") }
        assertEquals(3, listed.size)
    }

    @Test
    fun longDescriptionInHint_isTruncated() {
        val skills = listOf(skill("verbose", "Save Brick Flash Machine" + "x".repeat(300)))
        val hint = SkillRelevanceMatcher.buildHint(skills, "Save the brick and flash the phone")
        assertNotNull(hint)
        val line = hint!!.lines().first { it.startsWith("- verbose") }
        // Line = "- verbose: " (11 chars) + description truncated to 120 chars + ellipsis
        assertTrue("long description should truncate: ${line.length}", line.length <= 132)
        assertTrue(line.endsWith("…"))
    }

    @Test
    fun singleDescriptionHit_isNotEnough() {
        // A single description bigram (e.g. a high-frequency word like "file") is below MIN_SCORE.
        val skills = listOf(skill("file-ops", "General process for reading and writing files and directories"))
        assertNull(SkillRelevanceMatcher.buildHint(skills, "Take a look at this file"))
    }
}
