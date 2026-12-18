package vyme.ai.agent.feature.agent.domain.container

import android.content.ContextWrapper
import vyme.ai.agent.feature.settings.data.repository.ExecutionMode
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Rootfs deletion behavior when resetting a container.
 *
 * Regression point: Reset once deleted rootfs recursively on the main thread. The container filled with tools had 100,000-level inodes, and the interface froze for tens of seconds until ANR.
 * Now the deletion is performed in the IO thread and the progress is reported; the marked files are deleted first, and the process is killed midway without leaving a container with "valid marking and incomplete content".
 */
class ContainerInstallerResetTest {

    private val root = File(System.getProperty("java.io.tmpdir"), "installer-test-${System.nanoTime()}")
    private val filesDir = File(root, "files").apply { mkdirs() }
    private val cacheDir = File(root, "cache").apply { mkdirs() }
    private val context = FakeContext(filesDir, cacheDir)
    private val osDetector = ContainerOsDetector(context)
    private val installer = ContainerInstaller(context, osDetector)

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun resetRootfs_Builtin_container_Directory_has_been_completely_deleted_when_returning() = runTest {
        val rootfs = fakeRootfs(File(filesDir, "rootfs"), ".installed")

        installer.resetRootfs(ContainerProfile.BUILTIN_ALPINE)

        assertFalse("Rootfs must have been deleted when returning from reset", rootfs.exists())
        assertFalse(installer.isInstalled())
    }

    @Test
    fun resetRootfs_Report_the_number_of_deleted_entries() = runTest {
        fakeRootfs(File(filesDir, "rootfs"), ".installed")
        val reported = mutableListOf<Int>()

        installer.resetRootfs(ContainerProfile.BUILTIN_ALPINE) { reported += it }

        // rootfs itself + usr + usr/bin + busybox; the installation mark is deleted before deletion and is not counted.
        assertEquals(4, reported.last())
    }

    @Test
    fun resetRootfs_custom_container_Just_delete_your_own_directory_and_clear_the_system_cache() = runTest {
        val custom = localProfile("custom-1")
        val customRootfs = fakeRootfs(File(filesDir, "rootfs_custom-1"), ".installed_custom")
        val builtinRootfs = fakeRootfs(File(filesDir, "rootfs"), ".installed")
        osDetector.cacheOs("custom-1", "ubuntu")

        installer.resetRootfs(custom)

        assertFalse(customRootfs.exists())
        assertTrue("cannot connect to the built-in rootfs", builtinRootfs.exists())
        assertNull("rootfs has been deleted, and the system identification cache will be invalidated together.", osDetector.cachedOs("custom-1"))
    }

    @Test
    fun resetRootfs_remoteSSHcontainer_Do_not_touch_local_directories_with_the_same_name() = runTest {
        val remote = ContainerProfile(
            id = "custom-2",
            name = "Remote",
            rootfsSource = RootfsSource.RemoteSsh("conn-1", "/home/u/workspace"),
            shellPath = null,
            isBuiltin = false,
            mode = ExecutionMode.REMOTE_SSH
        )
        val strayDir = fakeRootfs(File(filesDir, "rootfs_custom-2"), ".installed_custom")

        installer.resetRootfs(remote)

        assertTrue("The remote profile does not have local rootfs and no local directories should be deleted.", strayDir.exists())
    }

    @Test
    fun resetRootfs_Return_silently_if_directory_does_not_exist() = runTest {
        installer.resetRootfs(localProfile("custom-3"))

        assertFalse(File(filesDir, "rootfs_custom-3").exists())
    }

    @Test
    fun resetRootfs_Delete_to_link_target_without_following_symbolic_link() = runTest {
        val outside = File(root, "outside").apply { mkdirs() }
        val keep = File(outside, "important.txt").apply { writeText("keep me") }
        val rootfs = fakeRootfs(File(filesDir, "rootfs"), ".installed")
        Files.createSymbolicLink(File(rootfs, "mnt").toPath(), outside.toPath())

        installer.resetRootfs(ContainerProfile.BUILTIN_ALPINE)

        assertFalse(rootfs.exists())
        assertTrue("The directory pointed to by the symbolic link cannot be deleted subsequently.", outside.exists())
        assertEquals("keep me", keep.readText())
    }

    @Test
    fun prootTmpDirFor_Isolate_by_container_Resetting_the_builtin_temporary_directory_does_not_affect_custom_containers() = runTest {
        val custom = localProfile("custom-4")
        fakeRootfs(File(filesDir, "rootfs_custom-4"), ".installed_custom")
        File(filesDir, "rootfs_custom-4/tmp").mkdirs()
        fakeRootfs(File(filesDir, "rootfs"), ".installed")
        File(filesDir, "rootfs/tmp").mkdirs()

        installer.resetRootfs(ContainerProfile.BUILTIN_ALPINE)

        // PROOT_TMP_DIR was fixed to take the tmp of the built-in rootfs. Resetting the built-in containers will cause all containers to report can't canonicalize.
        val customTmp = installer.prootTmpDirFor(custom)
        assertEquals(File(filesDir, "rootfs_custom-4/tmp"), customTmp)
        assertTrue("The PROOT_TMP_DIR of the custom container cannot disappear when the built-in container is reset", customTmp.isDirectory)
    }

    private fun localProfile(id: String) = ContainerProfile(
        id = id,
        name = id,
        rootfsSource = RootfsSource.LocalFile("file:///tmp/$id.tar.gz"),
        shellPath = null,
        isBuiltin = false
    )

    /** Create a hierarchical fake rootfs with installation tags. */
    private fun fakeRootfs(dir: File, marker: String): File {
        File(dir, "usr/bin").mkdirs()
        File(dir, "usr/bin/busybox").writeText("bin")
        File(dir, marker).writeText("alpine-3.21.3-v6")
        return dir
    }

    private class FakeContext(private val files: File, private val cache: File) : ContextWrapper(null) {
        override fun getFilesDir(): File = files
        override fun getCacheDir(): File = cache
    }
}
