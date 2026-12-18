package vyme.ai.agent.feature.workspace.domain

import android.content.Context
import vyme.ai.agent.feature.agent.domain.container.RemoteSshConnection
import vyme.ai.agent.feature.settings.data.repository.ExecutionMode
import vyme.ai.agent.feature.settings.data.repository.ExecutionModeHolder
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * PathHomeResolver: home source (remote/real machine/local/fallback) and ~ prefix expansion.
 * ExecutionModeHolder uses real implementation (pure memory, no Android dependencies), RemoteSshConnection uses mockk to control remoteHome,
 * Context uses mockk to control filesDir (home in ROOT mode of real machine).
 */
class PathHomeResolverTest {

    private val remoteSshConnection: RemoteSshConnection = mockk()

    /** In real machine ROOT mode, home is the App private filesDir (the expected value depends on the platform path separator, which is `C:\data\...` under Windows). */
    private val filesDirFile = File("/data/user/0/vyme.ai.agent")
    private val filesDirPath = filesDirFile.absolutePath
    private val context: Context = mockk {
        every { filesDir } returns filesDirFile
    }

    private fun newResolver(mode: ExecutionMode): PathHomeResolver {
        val holder = ExecutionModeHolder().apply { setMode(mode) }
        return PathHomeResolver(context, holder, remoteSshConnection)
    }

    // ---------- home(): source and rollback ----------

    @Test
    fun home_localMode_containerHomeUnknown_fallsBackToRoot() {
        val resolver = newResolver(ExecutionMode.LOCAL_PROOT)
        every { remoteSshConnection.remoteHome } returns null
        resolver.containerHome = null
        assertEquals("/root", resolver.home())
    }

    @Test
    fun home_localMode_returnsContainerHome() {
        val resolver = newResolver(ExecutionMode.LOCAL_PROOT)
        // Even if the remote home has a value, the local mode will not be used.
        every { remoteSshConnection.remoteHome } returns "/home/remote"
        resolver.containerHome = "/data/container-home"
        assertEquals("/data/container-home", resolver.home())
    }

    @Test
    fun home_remoteMode_remoteHomeUnknown_fallsBackToRoot() {
        val resolver = newResolver(ExecutionMode.REMOTE_SSH)
        every { remoteSshConnection.remoteHome } returns null
        // Even if the local containerHome has a value, the remote mode will not be used.
        resolver.containerHome = "/data/container-home"
        assertEquals("/root", resolver.home())
    }

    @Test
    fun home_remoteMode_returnsRemoteHome() {
        val resolver = newResolver(ExecutionMode.REMOTE_SSH)
        every { remoteSshConnection.remoteHome } returns "/home/dev"
        assertEquals("/home/dev", resolver.home())
    }

    @Test
    fun home_deviceRootMode_returnsAppFilesDir() {
        val resolver = newResolver(ExecutionMode.DEVICE_ROOT)
        // Does not use container/remote home in real machine mode
        every { remoteSshConnection.remoteHome } returns "/home/dev"
        resolver.containerHome = "/root"
        assertEquals(filesDirPath, resolver.home())
        assertEquals("$filesDirPath/.vyme", resolver.vymeRoot())
        assertEquals("$filesDirPath/workspace", resolver.expandHome("~/workspace"))
    }

    // ---------- vymeRoot(): Execution environment AI configuration root ----------

    @Test
    fun vymeRoot_localMode() {
        val resolver = newResolver(ExecutionMode.LOCAL_PROOT)
        resolver.containerHome = "/root"
        assertEquals("/root/.vyme", resolver.vymeRoot())
    }

    @Test
    fun vymeRoot_remoteMode_usesRemoteHome() {
        val resolver = newResolver(ExecutionMode.REMOTE_SSH)
        every { remoteSshConnection.remoteHome } returns "/home/dev/"
        assertEquals("/home/dev/.vyme", resolver.vymeRoot())
    }

    // ---------- expandHome(): ~ Expand ----------

    @Test
    fun expandHome_tildeOnly_returnsHome() {
        val resolver = newResolver(ExecutionMode.LOCAL_PROOT)
        every { remoteSshConnection.remoteHome } returns null
        resolver.containerHome = "/root"
        assertEquals("/root", resolver.expandHome("~"))
    }

    @Test
    fun expandHome_tildeSlash_appendsToHome() {
        val resolver = newResolver(ExecutionMode.LOCAL_PROOT)
        resolver.containerHome = "/root"
        assertEquals("/root/workspace", resolver.expandHome("~/workspace"))
        assertEquals("/root/.vyme/skills", resolver.expandHome("~/.vyme/skills"))
    }

    @Test
    fun expandHome_homeEndsWithSlash_noDoubleSlash() {
        val resolver = newResolver(ExecutionMode.LOCAL_PROOT)
        resolver.containerHome = "/root/"
        assertEquals("/root/x", resolver.expandHome("~/x"))
    }

    @Test
    fun expandHome_remoteMode_usesRemoteHome() {
        val resolver = newResolver(ExecutionMode.REMOTE_SSH)
        every { remoteSshConnection.remoteHome } returns "/home/dev/"
        assertEquals("/home/dev/workspace", resolver.expandHome("~/workspace"))
    }

    @Test
    fun expandHome_otherPaths_unchanged() {
        val resolver = newResolver(ExecutionMode.LOCAL_PROOT)
        resolver.containerHome = "/root"
        assertEquals("/etc/hosts", resolver.expandHome("/etc/hosts"))
        assertEquals("src/Main.kt", resolver.expandHome("src/Main.kt"))
        assertEquals("", resolver.expandHome(""))
        assertEquals("~~/x", resolver.expandHome("~~/x"))
    }
}
