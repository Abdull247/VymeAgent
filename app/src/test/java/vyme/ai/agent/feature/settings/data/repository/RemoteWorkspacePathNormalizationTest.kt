package vyme.ai.agent.feature.settings.data.repository

import org.junit.Assert.assertEquals
import org.junit.Test

/** [normalizeRemoteWorkspacePath]: NULL values ​​normalized to historical defaults to [DEFAULT_REMOTE_WORKSPACE_ROOT]. */
class RemoteWorkspacePathNormalizationTest {

    @Test
    fun blank_falls_back_to_default() {
        assertEquals(DEFAULT_REMOTE_WORKSPACE_ROOT, normalizeRemoteWorkspacePath(null, "root"))
        assertEquals(DEFAULT_REMOTE_WORKSPACE_ROOT, normalizeRemoteWorkspacePath("", "root"))
        assertEquals(DEFAULT_REMOTE_WORKSPACE_ROOT, normalizeRemoteWorkspacePath("   ", "root"))
    }

    @Test
    fun legacy_hardcoded_default_is_normalized() {
        assertEquals(DEFAULT_REMOTE_WORKSPACE_ROOT, normalizeRemoteWorkspacePath("/home/root/workspace", "root"))
        assertEquals(DEFAULT_REMOTE_WORKSPACE_ROOT, normalizeRemoteWorkspacePath("/home/dev/workspace", "dev"))
    }

    @Test
    fun tilde_workspace_is_normalized() {
        // ~/workspace is the path occupied by the symbolic link and cannot be used as the workspace root.
        assertEquals(DEFAULT_REMOTE_WORKSPACE_ROOT, normalizeRemoteWorkspacePath("~/workspace", "root"))
    }

    @Test
    fun explicit_path_is_kept() {
        assertEquals("/data/projects", normalizeRemoteWorkspacePath("/data/projects", "root"))
        assertEquals("~/proj", normalizeRemoteWorkspacePath("~/proj", "root"))
        // When the user name does not match, it will not be mistakenly judged as the user's own default value.
        assertEquals("/home/dev/workspace", normalizeRemoteWorkspacePath("/home/dev/workspace", "root"))
    }
}
