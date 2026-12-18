package vyme.ai.agent.core.db

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Static verification of migration files (pure JVM, does not rely on Robolectric - this container JVM cannot load Robolectric's conscrypt native library).
 *
 * Directly read the migration script on the file system (Gradle single test working directory = module root app/):
 * - Each non-empty script must produce statements after being split by [SqlScriptSplitter] (to prevent parser regression);
 * - The version number is strictly incremental and continuous without duplication (missing files will cause Room to fallback and clear the library);
 * - Aligned with SCHEMA_VERSION of AgentDatabase.kt.
 * CI also uses scripts/check_migrations.py to do git refs level reconciliation (published tag freezing, etc.), which is complementary here.
 */
class MigrationFilesParseTest {

    private val migrationsDir = File("src/main/assets/migrations")
    private val dbSource = File("src/main/java/vyme/ai/agent/feature/agent/data/local/database/AgentDatabase.kt")

    private fun migrationFiles(): List<File> =
        migrationsDir.listFiles { f -> f.name.endsWith(".sql") }?.sortedBy { it.name } ?: emptyList()

    @Test
    fun every_non_blank_script_splits_into_statements() {
        assertTrue("Cannot find migration directory ${migrationsDir.absolutePath}", migrationsDir.isDirectory)
        for (file in migrationFiles()) {
            val script = file.readText()
            if (script.isBlank()) continue // Allows empty migration (for example, only history is recorded on the 35th)
            val stmts = SqlScriptSplitter.split(script)
            assertTrue("${file.name} There is no statement after parsing", stmts.isNotEmpty())
            assertTrue("${file.name} Parse out blank statements", stmts.none { it.isBlank() })
        }
    }

    @Test
    fun versions_are_contiguous_unique_and_match_schema_version() {
        val versions = migrationFiles().mapNotNull { file ->
            Regex("(\\d+)_").find(file.name)?.groupValues?.get(1)?.toInt()
        }.sorted()
        assertTrue("No migration version number was resolved", versions.isNotEmpty())
        assertEquals("The version number must be strictly increasing and consecutive (it is allowed to start from 8, but no missing files are allowed)",
            (versions.first()..versions.last()).toList(), versions)
        val schemaVer = Regex("const val SCHEMA_VERSION = (\\d+)")
            .find(dbSource.readText())?.groupValues?.get(1)?.toInt()
        assertEquals("SCHEMA_VERSION must be equal to the maximum migration version", versions.last(), schemaVer)
    }
}