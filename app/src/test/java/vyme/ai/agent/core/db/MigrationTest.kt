package vyme.ai.agent.core.db

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import vyme.ai.agent.feature.agent.data.local.database.AgentDatabase
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Room official migration test (Robolectric, running real Android SQLite on JVM).
 *
 * The JVM of this container (PRoot on the Android host) cannot load Robolectric’s conscrypt native library
 * (UnsatisfiedLinkError, java.library.path points to /data/app, /system and other Android paths),
 * Therefore, [guardEnvironment] is used to skip in non-standard Linux environments - skipping does not count as failure; Real execution on
 * CI (ubuntu x86_64) and ordinary development machine.
 *
 * The schema json of historical versions (8~49) was not exported that year, and [MigrationTestHelper] can only overwrite it.
 * The path of "current version and later"; the continuity/non-duplication of historical paths is determined by [MigrationFilesParseTest] and
 * scripts/check_migrations.py Two-way security.
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {

    private val dbName = "migration-test.db"

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AgentDatabase::class.java
    )

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    companion object {
        @JvmStatic
        @BeforeClass
        fun guardEnvironment() {
            val androidContainer = File("/system").exists() ||
                System.getProperty("java.library.path")?.contains("/data/app") == true
            // In addition to the Android container, as long as the current JVM cannot load the conscrypt native that Robolectric relies on
            // library (such as Windows ARM missing conscrypt_openjdk_jni-windows-aarch_64), also cannot be executed——
            // Judge based on "can it run" rather than "whether it is Android" to avoid non-standard development machines from marking this use case as failure.
            val conscryptLoadable = runCatching {
                // isAvailable() will actually trigger the native library to load and swallow the UnsatisfiedLinkError.
                // Therefore, it is an accurate criterion for "whether Robolectric can be run in the current environment."
                Class.forName("org.conscrypt.Conscrypt")
                    .getMethod("isAvailable")
                    .invoke(null) as Boolean
            }.getOrDefault(false)
            assumeTrue(
                "Robolectric requires a standard Linux/CI environment and can load the conscrypt native library (the current environment does not meet this requirement)",
                !androidContainer && conscryptLoadable
            )
        }
    }

    @Test
    fun open_current_schema_passes_identity_check() {
        helper.createDatabase(dbName, AgentDatabase.SCHEMA_VERSION).close()

        val db = Room.databaseBuilder(context, AgentDatabase::class.java, dbName)
            .addMigrations(*MigrationLoader.loadMigrations(context))
            .build()
        // Opening triggers Room's identity/schema verification. If the entity does not match the migration product, an exception will be thrown.
        db.openHelper.writableDatabase
        db.close()
    }

    /**
     * When new migrations (51+) are added in the future, @AutoMigration/new migrations will be added and the upgrade use cases will be added here:
     * createDatabase(50) → Run the migration array → Assert that the new column/table exists.
     */
}