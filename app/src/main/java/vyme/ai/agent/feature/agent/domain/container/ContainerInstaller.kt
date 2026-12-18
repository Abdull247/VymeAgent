package vyme.ai.agent.feature.agent.domain.container

import android.content.Context
import android.system.Os
import vyme.ai.agent.core.util.FileLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions
import java.util.zip.GZIPInputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * is responsible for installing the Alpine rootfs and PRoot binaries imported into assets into the App private directory.
 *
 * Automatically loads corresponding resources according to the device architecture (ARM/x86). targetSdk is locked 28 before data directory files can be executed (see build.gradle.kts).
 */
@Singleton
class ContainerInstaller @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val containerOsDetector: ContainerOsDetector
) {
    companion object {
        private const val TAG = "ContainerInstaller"
        @Volatile private var docsExtractedSession = false

        /**
         * Extract documents from assets to ~/.vyme/docs (built-in usage guide), supporting classification subdirectories such as guide/ advanced/.
         *
         * Delete the entire directory before extraction: documents are classified by function. Adjusting the classification between versions will change the file path. Only overwriting without cleaning will cause
         * The old file with the same name of the previous version remains in another path, and the AI may read the expired content.
         */
        fun extractDocs(context: Context) {
            if (docsExtractedSession) return
            val destDir = File(File(context.filesDir, "vyme"), "docs")
            runCatching {
                destDir.deleteRecursively()
                destDir.mkdirs()
                extractAssetsRecursive(context, "docs", destDir)
                docsExtractedSession = true
            }.onFailure {
                FileLogger.w(TAG, "Failed to extract built-in documents: ${it.message}", it)
            }
        }

        /**
         * Extract the built-in prompt words from assets to ~/.vyme/prompts/, and fully cover them every time it is started, so that the prompt words will be updated after the App is upgraded.
         *
         * User-defined overrides are placed in ~/.vyme/prompts.custom/ (the same name means override). This method does not touch this directory.
         * Therefore, the fragments rewritten by users will not be overwritten by the upgrade. See [vyme.ai.agent.feature.agent.domain.prompt.SystemPromptProvider].
         */
        fun extractPrompts(context: Context) {
            val destDir = File(File(context.filesDir, "vyme"), "prompts")
            destDir.mkdirs()
            runCatching {
                extractAssetsRecursive(context, "prompts", destDir)
            }.onFailure {
                FileLogger.w(TAG, "Failed to extract built-in prompt words: ${it.message}", it)
            }
        }

        /** Recursively copy the directory under assets to the target directory, supporting subdirectories (such as prompts/agent/, docs/guide/). */
        private fun extractAssetsRecursive(context: Context, assetDir: String, destDir: File) {
            val entries = context.assets.list(assetDir) ?: return
            destDir.mkdirs()
            for (entry in entries) {
                val assetPath = "$assetDir/$entry"
                val destFile = File(destDir, entry)
                try {
                    context.assets.open(assetPath).use { input ->
                        destFile.outputStream().use { output -> input.copyTo(output) }
                    }
                } catch (e: IOException) {
                    // Directory item: assets.open throws IOException on the directory and processes it recursively
                    extractAssetsRecursive(context, assetPath, destFile)
                }
            }
        }

        /**
         * Extract built-in subagent definitions (such as Explore) from assets to ~/.vyme/agents/.
         * If the file already exists, it will not be overwritten to retain the user's modifications and reconstruction options after deletion.
         */
        fun extractAgents(context: Context) {
            val destDir = File(File(context.filesDir, "vyme"), "agents")
            destDir.mkdirs()
            runCatching {
                val entries = context.assets.list("agents") ?: return@runCatching
                for (entry in entries) {
                    val destFile = File(destDir, entry)
                    if (!destFile.exists()) {
                        context.assets.open("agents/$entry").use { input ->
                            destFile.outputStream().use { output -> input.copyTo(output) }
                        }
                    }
                }
            }.onFailure {
                FileLogger.w(TAG, "Failed to extract built-in subagent definition: ${it.message}", it)
            }
        }

        /**
         * Extract built-in scripts (such as panel demo_balance.py) from assets to ~/.vyme/scripts/.
         * If the file already exists, it will not be overwritten to retain the user's modifications.
         */
        fun extractScripts(context: Context) {
            val destDir = File(File(context.filesDir, "vyme"), "scripts")
            destDir.mkdirs()
            runCatching {
                val entries = context.assets.list("vyme/scripts") ?: return@runCatching
                for (entry in entries) {
                    val destFile = File(destDir, entry)
                    if (!destFile.exists()) {
                        context.assets.open("vyme/scripts/$entry").use { input ->
                            destFile.outputStream().use { output -> input.copyTo(output) }
                        }
                        destFile.setExecutable(true, false)
                    }
                }
            }.onFailure {
                FileLogger.w(TAG, "Failed to extract built-in script: ${it.message}", it)
            }
        }

        /**
         * Extract the custom git credential helper from assets to ~/.vyme/git-credential-vyme and assign the executable bit.
         *
         * After the -b binding of [LinuxContainerEngine] is /root/.vyme/git-credential-vyme in the container,
         * is registered as the second credential.helper in `.gitconfig` by the container initialization menu (provision.sh).
         * is ranked after `store` and has not been logged in (double insurance). For detailed helper behavior, see assets/vyme/git-credential-vyme.
         *
         * Extracts at startup, independent of the success or failure of provisioning: when provisioning fails, it does not matter if git is not installed and the helper configuration does not exist;
         * Once git is installed and the configuration is registered, the helper is immediately available. If the extraction fails, only an alarm will not be thrown (the absence of the helper will only cause no pop-up window when not logged in.
         * git can still run naked and report authentication failure, which is not fatal).
         */
        fun extractCredentialHelper(context: Context) {
            val dest = File(File(context.filesDir, "vyme"), "git-credential-vyme")
            runCatching {
                dest.parentFile?.mkdirs()
                context.assets.open("vyme/git-credential-vyme").use { input ->
                    dest.outputStream().use { output -> input.copyTo(output) }
                }
                // Assign executable bit to all users (the proot process runs with App uid, refer to the 0o111 mode of [copyAsset]).
                if (!dest.setExecutable(true, false)) {
                    FileLogger.w(TAG, "setExecutable returns false: ${dest.absolutePath}")
                }
            }.onFailure {
                FileLogger.w(TAG, "Failed to extract git credential helper: ${it.message}", it)
            }
        }

        /**
         * Extract the container initialization dependency installation script from assets to ~/.vyme/provision.sh and assign the executable bit.
         *
         * The -b binding of [LinuxContainerEngine] is /root/.vyme/provision.sh in the container, which is
         * Enter the initialization menu of the terminal for the first time and execute it with `sh` - script according to the package manager
         * (apk/apt-get/dnf/yum/pacman) installs basic packages, and the package list is maintained in the script instead of the code.
         * Extract at startup and overwrite each time (the script is updated with the App version). If the extraction fails, only an alarm will be generated without throwing:
         * When the script is missing, the initialization menu will not appear, and users can manually install basic tools.
         */
        fun extractProvisionScript(context: Context) {
            val dest = File(File(context.filesDir, "vyme"), "provision.sh")
            runCatching {
                dest.parentFile?.mkdirs()
                context.assets.open("vyme/provision.sh").use { input ->
                    dest.outputStream().use { output -> input.copyTo(output) }
                }
                if (!dest.setExecutable(true, false)) {
                    FileLogger.w(TAG, "setExecutable returns false: ${dest.absolutePath}")
                }
            }.onFailure {
                FileLogger.w(TAG, "Failed to extract provision script: ${it.message}", it)
            }
        }

        /**
         * Extract environment tools (`vyme` command + shared library lib/) from assets to ~/.vyme/bin and ~/.vyme/lib and assign executable bit.
         *
         * The -b binding of [LinuxContainerEngine] is /root/.vyme/bin/vyme in the container (in PATH, see
         * buildContainerEnv) and /root/.vyme/lib/ (env-common.sh, android-sdk.sh and scenarios/ subdirectory),
         * allows users to execute `vyme` at any time to install the development environment (scenario-based). Overwritten every time (updated with the App version); only an alarm will be issued if the extraction fails
         * Don’t throw away: When the tool is missing, the container initialization menu (provision.sh) will prompt that it is not ready, and the user can re-extract it by restarting the app.
         */
        fun extractEnvTool(context: Context) {
            runCatching {
                val vyme = File(context.filesDir, "vyme")
                extractDirOverwrite(context, "vyme/bin", File(vyme, "bin"), executable = true)
                extractDirOverwrite(context, "vyme/lib", File(vyme, "lib"), executable = false)
                // AICore (`aic`) engine + templates. Wrapper in bin/aic execs compiler/aic.
                extractDirOverwrite(context, "vyme/compiler", File(vyme, "compiler"), executable = true)
            }.onFailure {
                FileLogger.w(TAG, "Failed to extract environment tools: ${it.message}", it)
            }
        }

        /** Recursively copy a directory under assets to [destDir] (overwrite each time, support subdirectories such as lib/scenarios/); assign executable bit to each file when [executable] is set. */
        private fun extractDirOverwrite(context: Context, assetDir: String, destDir: File, executable: Boolean) {
            val entries = context.assets.list(assetDir) ?: return
            destDir.mkdirs()
            for (entry in entries) {
                val assetPath = "$assetDir/$entry"
                val dest = File(destDir, entry)
                try {
                    context.assets.open(assetPath).use { input ->
                        dest.outputStream().use { output -> input.copyTo(output) }
                    }
                    if (executable && !dest.setExecutable(true, false)) {
                        FileLogger.w(TAG, "setExecutable returns false: ${dest.absolutePath}")
                    }
                } catch (e: IOException) {
                    // Directory item: assets.open throws IOException on the directory and copies recursively (such as lib/scenarios/)
                    extractDirOverwrite(context, assetPath, dest, executable)
                }
            }
        }

        /**
         * The apk branch corresponding to the alpine-rootfs version in assets is used to spell the mirror source address.
         * Fixed v3.21: Consistent with [INSTALL_VERSION] (alpine-3.21.3); this version of apk-tools 2.14 is reliable under proot.
         */
        /**
         * Installed version. +1 when changing rootfs/proot or changing the installation logic to trigger re-decompression.
         * Keep it consistent with the actual Alpine version in assets for troubleshooting.
         */
        private const val INSTALL_VERSION = "alpine-3.21.3-v6"

        /** When deleting rootfs, the progress is called back every time so many entries are deleted (too dense will exhaust the UI status stream). Schema-specific directories within */
        private const val DELETE_PROGRESS_STEP = 2000
    }

    /** assets */
    val ASSET_DIR: String
        get() {
            // Prioritize selecting the corresponding image directory according to the device ABI.
            // But after the release package is split by flavor, the single-architecture package only contains one set of images (armsolo→arm, x86solo→x86):
            // If the package is not in assets (for example, the armsolo package is installed to a device that only reports x86), the following will fallback
            // to the actual existing set to avoid direct crash of open() - whether proot can actually run is determined by the device ABI.
            // But at least the asset search layer will not hang.
            val preferX86 = android.os.Build.SUPPORTED_ABIS.any { it.contains("x86") }
            val first = if (preferX86) "container/x86" else "container/arm"
            val fallback = if (preferX86) "container/arm" else "container/x86"
            return if (assetExists(first)) first else fallback
        }

    /** Lightly detect whether an asset path is entered into the current APK (used for fallback judgment of [ASSET_DIR]) */
    private fun assetExists(path: String): Boolean =
        context.assets.list(path.substringBeforeLast('/'))?.any { it == path.substringAfterLast('/') } == true

    // Deliberately uses the neutral .bin suffix: AGP’s asset merging will automatically decompress and rename .tar.gz/.tgz as an archive.
    // Causes open("...tar.gz") to not find the file when running. .bin lets it be packaged as-is as a normal binary.
    val ASSET_ROOTFS: String get() = "$ASSET_DIR/alpine-rootfs.bin"

    /** rootfs Unzip the root directory */
    val rootfsDir: File
        get() = File(context.filesDir, "rootfs")

    /**
     * AI configuration data root directory (skill command + MCP configuration), fixed in app private filesDir.
     *
     * Deliberately **independent of [rootfsDir]**: rootfs will be completely deleted and reinstalled when the container version is upgraded (see [installRootfsIfNeed]),
     * This directory carries user data and must be retained across upgrades. It is provided by [vyme.ai.agent.feature.agent.domain.container.LinuxContainerEngine]
     * is bound to `/root/.vyme` in the container, so the `/root/.vyme` seen by the AI/terminal actually falls here.
     */
    val vymeDir: File
        get() = File(context.filesDir, "vyme")

    /**
     * The directory where the complete set of proot is located: `lib/<abi>/lib*.so` in the APK is extracted here by the installer (see build.gradle.kts
     * jniLibs sourceSet and useLegacyPackaging). **Cannot change filesDir** - it is the only one in the App directory
     * Where execve is allowed, files under filesDir will be refused execution by W^X in targetSdk 29+.
     */
    private val nativeLibDir: File
        get() = File(context.applicationInfo.nativeLibraryDir)

    /** PRoot executable (Termux build, with statx, dynamically linked to libtalloc/libandroid-shmem) */
    val prootBin: File
        get() = File(nativeLibDir, "libproot.so")

    /** 64/32-bit loader for PRoot (termux proot loader separate, pointed to by PROOT_LOADER/_32). */
    val prootLoader: File
        get() = File(nativeLibDir, "libproot-loader.so")
    val prootLoader32: File
        get() = File(nativeLibDir, "libproot-loader32.so")

    /** proot’s dynamic dependent library directory (libtalloc.so / libandroid-shmem.so), pointed to by LD_LIBRARY_PATH. */
    val prootLibDir: File
        get() = nativeLibDir

    /**
     * Built-in container's PRoot temporary directory (Android does not have /tmp). **Private**: Always use [prootTmpDirFor] when starting a container.
     * Avoid pointing other containers into the built-in rootfs.
     * Placed in /tmp of rootfs (host filesDir/rootfs/tmp): the cache directory will be cleared by the system (after clearing the cache, proot
     * The temporary directory cannot be found (can't canonicalize), and the files directory is stable.
     */
    private val prootTmpDir: File
        get() = File(rootfsDir, "tmp")

    /**
     * [profile] /tmp in its own rootfs, which is the `PROOT_TMP_DIR` of the container.
     *
     * Must be taken according to profile: This is the host path. The rootfs directories of each container are isolated from each other. Tmp that shares the built-in container will be in the built-in rootfs
     * After being reset and deleted, other containers reported can't canonicalize (it is just a coincidence that it can run when the built-in rootfs exists).
     */
    fun prootTmpDirFor(profile: ContainerProfile): File = File(rootfsDirFor(profile), "tmp")

    /** Mark file, the content is the installed version number */
    private val installedMarker: File
        get() = File(rootfsDir, ".installed")

    /** Check whether rootfs is ready to be decompressed according to the current version (proot is installed with the APK and is not in the installation state) */
    fun isInstalled(): Boolean {
        if (!rootfsDir.isDirectory) return false
        val marker = installedMarker
        return marker.exists() && marker.readText().trim() == INSTALL_VERSION
    }

    /**
     * If it is not installed (or the version does not match), unzip and install it from assets. Idempotent and can be called before each command execution.
     *
     * [onProgress] is called back to update [ContainerInitState] during the actual decompression stages; it will not be called for installed fast paths.
     */
    suspend fun installRootfsIfNeed(
        onProgress: (ContainerInitState) -> Unit = {}
    ) = withContext(Dispatchers.IO) {
        if (isInstalled()) {
            FileLogger.d(TAG, "rootfs is already the current version ($INSTALL_VERSION), skip decompression")
            return@withContext
        }

        val startedAt = System.currentTimeMillis()
        FileLogger.i(
            TAG,
            "Start installing container rootfs (version $INSTALL_VERSION, asset=$ASSET_ROOTFS, target=${rootfsDir.absolutePath}," +
                "Parent directory available space = ${usableSpaceMb(rootfsDir.parentFile)}MB)"
        )
        try {
            // If the version does not match, clear the old one to ensure a clean installation (it is very slow to delete a large rootfs, and the progress will be reported to the interface)
            purgeRootfs(rootfsDir, installedMarker) { onProgress(ContainerInitState.CleaningOldRootfs(it)) }
            rootfsDir.mkdirs()
            if (!rootfsDir.isDirectory) FileLogger.e(TAG, "rootfs directory creation failed: ${rootfsDir.absolutePath}")

            val entries = extractRootfs(onProgress)
            configureResolvConf()
            ensureVymePathProfile(rootfsDir)
            prootTmpDir.mkdirs()
            installedMarker.writeText(INSTALL_VERSION)
            FileLogger.i(
                TAG,
                "container rootfs installation completed: $entries entries, taking ${System.currentTimeMillis() - startedAt}ms," +
                    "mark=${installedMarker.absolutePath}"
            )
        } catch (e: Exception) {
            FileLogger.e(
                TAG,
                "Container rootfs installation failed (taking ${System.currentTimeMillis() - startedAt}ms," +
                    "Remaining space=${usableSpaceMb(rootfsDir.parentFile)}MB)",
                e
            )
            throw e
        }
    }

    /** Directory available space (MB), used to determine whether the disk is insufficient when decompression fails; -1 is returned when the path cannot be obtained. */
    private fun usableSpaceMb(dir: File?): Long =
        runCatching { (dir ?: return -1).usableSpace / (1024 * 1024) }.getOrDefault(-1)

    /**
     * Press [profile] to return to the rootfs directory: the built-in one is still [rootfsDir] (does not move), and the customized local image uses filesDir/rootfs_<id>.
     * Remote SSH profile has no local rootfs and returns a placeholder directory (which will not be used/created).
     * Directory isolation—built-in and customized do not share or delete each other. When switching back to built-in, their rootfs remains intact.
     */
    fun rootfsDirFor(profile: ContainerProfile): File =
        if (profile.isBuiltin) rootfsDir
        else File(context.filesDir, "rootfs_${profile.id}")

    /** Custom image's installed flag (independent of the built-in .installed to avoid confusion). */
    private fun customInstalledMarker(profile: ContainerProfile): File =
        File(rootfsDirFor(profile), ".installed_custom")

    /** Press [profile] to determine whether the installation is ready: built-in verification of existing versions, customized local viewing directories and tags, and remote SSH always ready. */
    fun isInstalledFor(profile: ContainerProfile): Boolean =
        when {
            profile.isBuiltin -> isInstalled()
            profile.rootfsSource is RootfsSource.RemoteSsh -> true
            else -> rootfsDirFor(profile).isDirectory && customInstalledMarker(profile).exists()
        }

    /**
     * Press [profile] to decompress and install rootfs. Built-in entire assets process (rootfs/resolv/apk source); customized local image only decompresses
     * tar.gz + write DNS (do not write apk source). Neither automatically installs the package - the basic tool is installed when entering the terminal.
     * The initialization menu (assets/vyme/provision.sh) guides the user to choose installation. Remote SSH profile has no local rootfs and returns directly
     * (The command is executed through [RemoteSshEngine], no local rootfs is required).
     */
    suspend fun installRootfsIfNeed(
        profile: ContainerProfile,
        onProgress: (ContainerInitState) -> Unit = {}
    ) = withContext(Dispatchers.IO) {
        if (isInstalledFor(profile)) return@withContext

        // rootfs will be decompressed again. The container system may change. Clear the old identification cache and re-detect it next time.
        containerOsDetector.clear(profile.id)

        if (profile.isBuiltin) {
            installRootfsIfNeed(onProgress)
            return@withContext
        }

        // Remote SSH profile: No local rootfs to decompress, considered ready.
        if (profile.rootfsSource is RootfsSource.RemoteSsh) return@withContext

        val dest = rootfsDirFor(profile)
        FileLogger.i(TAG, "Install custom container rootfs: ${profile.id} -> ${dest.absolutePath}")
        purgeRootfs(dest, customInstalledMarker(profile)) { onProgress(ContainerInitState.CleaningOldRootfs(it)) }
        dest.mkdirs()

        when (val src = profile.rootfsSource) {
            is RootfsSource.Asset -> context.assets.open("${ASSET_DIR}/${src.path}").use {
                extractRootfsTo(dest, it, CompressedFormat.GZIP, onProgress)
            }
            is RootfsSource.LocalFile -> {
                val uri = android.net.Uri.parse(src.uri)
                val format = if (src.uri.endsWith(".xz") || src.uri.endsWith(".txz"))
                    CompressedFormat.XZ else CompressedFormat.GZIP
                context.contentResolver.openInputStream(uri)?.use {
                    extractRootfsTo(dest, it, format, onProgress)
                } ?: FileLogger.w(TAG, "Failed to open imported rootfs uri: ${src.uri}")
            }
            is RootfsSource.RemoteSsh -> { /* There is no local rootfs, the above has been returned in advance */ }
        }
        configureResolvConf(dest)
        prootTmpDirFor(profile).mkdirs()
        repairRootfsCompatibility(dest)
        customInstalledMarker(profile).writeText("custom")
        FileLogger.i(TAG, "Custom container rootfs installation completed: ${profile.id}")
    }

    /**
     * rootfs compatibility inspection (idempotent, silent on failure): fix known Ubuntu 25.10+ layout issues,
     * And ensure that AICore's bin directory survives the login shell (see [ensureVymePathProfile]).
     * All containers are called uniformly, and the scope is converged by internal existence detection - no changes are made to non-hit containers.
     */
    fun repairRootfsCompatibility(rootfs: File) {
        fixCoreutilsPermissions(rootfs)
        fixNodeGlobEntry(rootfs)
        ensureVymePathProfile(rootfs)
    }

    /**
     * Write `/etc/profile.d/00-vyme-path.sh` and prepend `/root/.vyme/bin` to PATH again.
     *
     * Before installing the basic package, the login shell is Alpine’s busybox `sh`, and the terminal starts it with `ENV=/etc/profile`;
     * Alpine’s `/etc/profile` will first overwrite the PATH injected by the container (including
     * `/root/.vyme/bin`), then source `*.sh` under `/etc/profile.d/`. So just add one line in profile.d,
     * can retrieve `aic`/`vyme` after overwriting - otherwise `vyme` itself will not be visible before the preset environment.
     * If the content exists, it will be skipped (mtime will not be changed), and only an alarm will be issued if the writing fails.
     */
    private fun ensureVymePathProfile(rootfs: File) {
        runCatching {
            val dir = File(rootfs, "etc/profile.d")
            if (!dir.isDirectory && !dir.mkdirs()) {
                FileLogger.w(TAG, "Failed to create profile.d: ${dir.absolutePath}")
                return
            }
            val file = File(dir, "00-vyme-path.sh")
            val content = buildString {
                appendLine("# Vyme: restore the AICore bin dir after /etc/profile resets PATH.")
                appendLine("# Written by the app; safe to delete (it is re-created on next start).")
                appendLine("export PATH=\"/root/.vyme/bin:\$PATH\"")
            }
            if (file.isFile && file.readText() == content) return
            file.writeText(content)
            FileLogger.d(TAG, "Written AICore PATH hook:${file.absolutePath}")
        }.onFailure {
            FileLogger.w(TAG, "Failed to write AICore PATH hook: ${rootfs.absolutePath}", it)
        }
    }

    private fun fixCoreutilsPermissions(rootfs: File) {
        val coreutilsDir = File(rootfs, "usr/lib/cargo/bin/coreutils")
        if (!coreutilsDir.isDirectory) return
        val target = PosixFilePermissions.fromString("rwxr-xr-x")
        var fixed = 0
        fun fix(path: File) {
            runCatching {
                val p = path.toPath()
                if (Files.getPosixFilePermissions(p) != target) {
                    Files.setPosixFilePermissions(p, target)
                    fixed++
                }
            }.onFailure { FileLogger.w(TAG, "Fix coreutils permission failure: ${path.absolutePath}", it) }
        }
        fix(File(rootfs, "usr/lib/cargo"))
        fix(File(rootfs, "usr/lib/cargo/bin"))
        fix(coreutilsDir)
        coreutilsDir.listFiles()?.forEach { fix(it) }
        if (fixed > 0) {
            FileLogger.i(TAG, "Fixed container coreutils permissions: $fixed files (${coreutilsDir.absolutePath})")
        }
    }

    /**
     * Fix Ubuntu 26.04 warehouse packaging bug: node-glob 10.3.6 uses `dist/cjs/src -> .` self-referencing soft link for packaging
     * Flat, the realpath of node 22+ determines ELOOP, and npm reports MODULE_NOT_FOUND when it starts (it has nothing to do with PRoot,
     * Native Ubuntu 26.04 is also affected). Repair under real device layout: change the package.json entry from dist/cjs/src/
     * Changed to refer to dist/cjs/ where the real flattening file is located. Idempotent: If the entrance is normal, it will not move.
     */
    private fun fixNodeGlobEntry(rootfs: File) {
        val candidates = listOf(
            File(rootfs, "usr/share/nodejs/glob/package.json"),
            File(rootfs, "usr/share/node_modules/glob/package.json")
        )
        for (f in candidates) {
            if (!f.isFile) continue
            runCatching {
                val text = f.readText()
                if (text.contains("dist/cjs/src/")) {
                    f.writeText(text.replace("dist/cjs/src/", "dist/cjs/"))
                    FileLogger.i(TAG, "Fixed node-glob entry: ${f.absolutePath}")
                }
            }.onFailure { FileLogger.w(TAG, "Fix node-glob entry failure: ${f.absolutePath}", it) }
        }
    }

    /**
     * Delete the rootfs directory of the custom profile (called when deleting the profile). The built-in rootfs cannot be deleted, and remote SSH does not have a rootfs that can be deleted.
     * [onProgress] Report the number of deleted entries for the interface to display progress.
     */
    suspend fun deleteCustomRootfs(
        profile: ContainerProfile,
        onProgress: (Int) -> Unit = {}
    ) = withContext(Dispatchers.IO) {
        // profile is deleted or mirrored, and the cache is invalidated (rechecked when re-running).
        containerOsDetector.clear(profile.id)
        if (profile.isBuiltin) return@withContext
        if (profile.rootfsSource is RootfsSource.RemoteSsh) return@withContext
        purgeRootfs(rootfsDirFor(profile), customInstalledMarker(profile), onProgress)
    }

    /**
     * Reset the built-in Alpine container: delete its rootfs directory (with .installed / .provisioned tags),
     * Next time [ensureInstalled] will be re-decompressed; when entering the terminal, the installation will be rebooted from the initialization menu. Called by the built-in image "Reset" button.
     */
    suspend fun resetBuiltinRootfs(onProgress: (Int) -> Unit = {}) = withContext(Dispatchers.IO) {
        purgeRootfs(rootfsDir, installedMarker, onProgress)
    }

    /** Press [profile] to uniformly reset rootfs: built-in [resetBuiltinRootfs], customize the local rootfs directory, and remote SSH will not operate without local data. */
    suspend fun resetRootfs(profile: ContainerProfile, onProgress: (Int) -> Unit = {}) {
        if (profile.isBuiltin) {
            resetBuiltinRootfs(onProgress)
            return
        }
        deleteCustomRootfs(profile, onProgress)
    }

    /**
     * Delete a rootfs directory, and [onProgress] reports the cumulative number of deleted entries.
     *
     * Delete [marker] first: The rootfs filled with tools has 100,000-level inodes. It takes dozens of seconds to delete it. In case the process is killed midway, mark
     * is gone. The incomplete directory will no longer be regarded as an installed container by [isInstalledFor]. The next time you enter the container, it will be deleted and then decompressed again.
     */
    private fun purgeRootfs(dir: File, marker: File, onProgress: (Int) -> Unit) {
        if (!dir.exists()) return
        marker.delete()
        val count = deleteTree(dir, 0, onProgress)
        FileLogger.i(TAG, "deleted rootfs ${dir.name} of $count items")
    }

    /**
     * Recursively delete [root], return the cumulative number of deleted entries starting from [startCount], and callback once for every [DELETE_PROGRESS_STEP] item.
     *
     * does not use [File.deleteRecursively]: it is judged by `File.isDirectory` and will follow the symbolic link to drill down - rootfs
     * /bin and /usr/lib are full of symlinks. Following them not only runs through the link target in vain (several times slower on large containers), but also points to its own ancestors.
     * will drill down all the way until the path is too long, not to mention that when the link points outside the rootfs, it will delete data elsewhere. Used here
     * NOFOLLOW_LINKS determines the directory and symbolic links are treated as normal entries unlink.
     */
    private fun deleteTree(root: File, startCount: Int, onProgress: (Int) -> Unit): Int {
        var count = startCount
        val pending = ArrayDeque<File>()
        val dirs = ArrayDeque<File>()
        pending.addLast(root)
        while (pending.isNotEmpty()) {
            val entry = pending.removeLast()
            if (isRealDirectory(entry)) {
                dirs.addLast(entry)
                entry.listFiles()?.forEach { pending.addLast(it) }
            } else if (entry.delete()) {
                count++
                if (count % DELETE_PROGRESS_STEP == 0) onProgress(count)
            }
        }
        // You have to wait until the directory is empty before deleting it: dirs are added to the queue in the order of discovery from shallower to deeper, and are deleted from the end of the queue backwards, that is, first deep and then shallow.
        while (dirs.isNotEmpty()) {
            if (dirs.removeLast().delete()) count++
        }
        onProgress(count)
        return count
    }

    /** Whether it is a real directory: even if the symbolic link points to a directory, it will return false to prevent drilling down with the link when deleting it. */
    private fun isRealDirectory(file: File): Boolean = runCatching {
        Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).isDirectory
    }.getOrDefault(false)

    init {
        CoroutineScope(Dispatchers.IO).launch {
            extractDocs(context)
            extractCredentialHelper(context)
            extractProvisionScript(context)
            extractEnvTool(context)
        }
    }

    /** Extract documents from assets to ~/.vyme/docs (built-in usage guide) */
    fun extractDocs() = extractDocs(context)

    /** Extract git credential helper from assets to ~/.vyme/git-credential-vyme and assign executable bit. */
    fun extractCredentialHelper() = extractCredentialHelper(context)

    /** Extract the container initialization dependency installation script from assets to ~/.vyme/provision.sh and assign the executable bit. */
    fun extractProvisionScript() = extractProvisionScript(context)

    /** Extract environment tools (vyme command + shared library) from assets to ~/.vyme/{bin,lib} and assign executable bit. */
    fun extractEnvTool() = extractEnvTool(context)

    /** Decompress alpine-minirootfs.tar.gz, correctly handle directories/files/symbolic links/hard links and permission bits; return the number of decompressed entries. */
    private fun extractRootfs(onProgress: (ContainerInitState) -> Unit): Int {
        context.assets.open(ASSET_ROOTFS).use { rawIn ->
            return extractRootfsTo(rootfsDir, rawIn, CompressedFormat.GZIP, onProgress)
        }
    }

    /** Image compression format: The built-in Alpine uses gzip, and the user may import gzip or xz. */
    enum class CompressedFormat { GZIP, XZ }

    /**
     * Decompress the tar.gz / tar.xz stream to [destDir], and correctly handle directory/file/symbolic link/hard link and permission bits.
     * The built-in Alpine ([extractRootfs] passes the assets stream) and the user-defined image ([installRootfsIfNeed] passes the content uri stream) are shared.
     */
    fun extractRootfsTo(
        destDir: File,
        input: java.io.InputStream,
        format: CompressedFormat = CompressedFormat.GZIP,
        onProgress: (ContainerInitState) -> Unit = {}
    ): Int {
        var processed = 0
        val startedAt = System.currentTimeMillis()
        val decompressed = when (format) {
            CompressedFormat.GZIP -> GZIPInputStream(input)
            CompressedFormat.XZ -> XZCompressorInputStream(input)
        }
        decompressed.use { decompIn ->
            TarArchiveInputStream(decompIn).use { tarIn ->
                var entry: TarArchiveEntry? = tarIn.nextEntry
                while (entry != null) {
                    extractEntry(destDir, tarIn, entry)
                    processed++
                    onProgress(ContainerInitState.ExtractingRootfs(processed))
                    entry = tarIn.nextEntry
                }
            }
        }
        FileLogger.i(
            TAG,
            "Extracted to ${destDir.absolutePath} Completed: $processed entries, took ${System.currentTimeMillis() - startedAt}ms"
        )
        return processed
    }

    private fun extractEntry(
        destDir: File,
        tarIn: TarArchiveInputStream,
        entry: TarArchiveEntry
    ) {
        val outFile = File(destDir, entry.name)

        // Anti-zip-slip: Make sure the decompression target falls within destDir
        val canonicalRoot = destDir.canonicalPath
        if (!outFile.canonicalPath.startsWith(canonicalRoot + File.separator) &&
            outFile.canonicalPath != canonicalRoot
        ) {
            FileLogger.w(TAG, "Skip out-of-bounds entries: ${entry.name}")
            return
        }

        when {
            entry.isDirectory -> outFile.mkdirs()

            entry.isSymbolicLink -> {
                outFile.parentFile?.mkdirs()
                // The target of the symlink may be a relative/absolute path, created as-is (resolved by proot within the container)
                if (outFile.exists()) outFile.delete()
                runCatching { Os.symlink(entry.linkName, outFile.absolutePath) }
                    .onFailure { FileLogger.w(TAG, "symlink failed ${entry.name} -> ${entry.linkName}: ${it.message}") }
            }

            entry.isLink -> {
                // Hard link: linkName points to another file that has been decompressed in tar
                outFile.parentFile?.mkdirs()
                val target = File(destDir, entry.linkName)
                if (outFile.exists()) outFile.delete()
                runCatching { Os.link(target.absolutePath, outFile.absolutePath) }
                    .onFailure {
                        // degrades to copying to ensure file existence
                        FileLogger.w(TAG, "hardlink failed ${entry.name} -> ${entry.linkName}, copied instead: ${it.message}")
                        runCatching { target.copyTo(outFile, overwrite = true) }
                    }
            }

            entry.isFile -> {
                outFile.parentFile?.mkdirs()
                outFile.outputStream().use { tarIn.copyTo(it) }
                applyMode(outFile, entry.mode)
            }

            else -> FileLogger.d(TAG, "Ignore unsupported entry types: ${entry.name}")
        }
    }

    /** Set the executable bit according to the mode of tar entry (if the owner has x bit, it is open to everyone for execution) */
    private fun applyMode(file: File, mode: Int) {
        val ownerExecutable = (mode and 0b001_000_000) != 0 // 0100
        if (ownerExecutable) {
            file.setExecutable(true, false)
        }
        file.setReadable(true, false)
        // owner write bit
        if ((mode and 0b010_000_000) != 0) file.setWritable(true, false)
    }

    /**
     * Write the DNS in the container, otherwise networking operations such as apk/npm will fail because the domain name cannot be resolved.
     * Use Alibaba Cloud public DNS: Domestic resolution is faster/more stable, 8.8.8.8 will be blocked in some network environments.
     * If it is already a valid configuration (ordinary file and contains nameserver), it will not be moved, respecting the existing settings in the container;
     * Empty files or bad links (Ubuntu/Debian base often links resolv.conf to the systemd-resolved stub, which is not available under PRoot), delete them first and then write them.
     */
    private fun configureResolvConf(rootfs: File = rootfsDir) {
        val etc = File(rootfs, "etc").apply { mkdirs() }
        val conf = File(etc, "resolv.conf")
        if (conf.isFile) {
            runCatching {
                if (conf.readText().contains("nameserver")) {
                    FileLogger.d(TAG, "resolv.conf already has a valid configuration, please leave it unchanged: ${conf.absolutePath}")
                    return
                }
            }
        }
        conf.delete()
        conf.writeText("nameserver 223.5.5.5\nnameserver 223.6.6.6\n")
        FileLogger.i(TAG, "Container DNS configuration has been written: ${conf.absolutePath}")
    }
}
