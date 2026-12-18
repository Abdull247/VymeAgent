package vyme.ai.agent

import android.app.ActivityManager
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.os.Build
import android.os.Process
import androidx.work.Configuration
import androidx.hilt.work.HiltWorkerFactory
import vyme.ai.agent.core.net.AppProxy
import vyme.ai.agent.core.util.AILogger
import vyme.ai.agent.core.util.FileLogger
import net.schmizz.sshj.common.SecurityUtils
import vyme.ai.agent.feature.agent.domain.container.ContainerInstaller
import vyme.ai.agent.feature.agent.domain.mcp.McpManager
import vyme.ai.agent.feature.settings.data.repository.KeepaliveSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.LanguageSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.LogSettingsRepository
import vyme.ai.agent.feature.settings.data.remote.ModelMetadataService
import vyme.ai.agent.feature.terminal.domain.KeepaliveWorker
import vyme.ai.agent.feature.terminal.domain.TerminalKeepaliveService
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class AIEditorApp : Application(), Configuration.Provider {

    companion object {
        const val TAG = "AIEditorApp"
        const val LANG_PREFS = "language_prefs_sync"
        const val LANG_KEY = "language_tag"
        /** The crash stack is passed through the Intent extra. If it exceeds the Binder upper limit, an exception will be thrown and needs to be truncated. */
        const val MAX_CRASH_STACK_CHARS = 50_000
        private const val CRASH_PREFS = "crash_state"
        private const val KEY_CRASH_UI_SHOWING = "crash_ui_showing"
        private const val KEY_LAST_CRASH_TIME = "last_crash_time"
        private const val KEY_CRASH_COUNT = "crash_count"
        /** Continuous crashes within 10 seconds are considered intensive crashes. */
        private const val CRASH_RESET_WINDOW_MS = 10_000L
        /** Intensive crashes reach 3 times and trigger a hard circuit breaker to exit, eliminating an infinite loop. */
        private const val MAX_CONSECUTIVE_CRASHES = 3

        /** Current navigation route (written by MainActivity), brought out with the report when crashing, used to locate the crashed page. */
        @Volatile
        var currentRoute: String? = null

        /** Current workspace mode (local PRoot / remote SSH), brought out with the report when crashing. */
        @Volatile
        var currentWorkspaceMode: String? = null

        /** Reset crash status (called when the main process is running healthily or the user actively restarts from the error page). */
        fun resetCrashState(context: android.content.Context) {
            context.getSharedPreferences(CRASH_PREFS, android.content.Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_CRASH_UI_SHOWING)
                .remove(KEY_CRASH_COUNT)
                .remove(KEY_LAST_CRASH_TIME)
                .apply()
        }

        /** Old alias for backward compatibility, reserved for external calls. */
        fun resetCrashUiFlag(context: android.content.Context) {
            resetCrashState(context)
        }

        /** Compatible with obtaining the current process name. */
        fun getProcessNameCompat(context: android.content.Context): String {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                return Application.getProcessName()
            }
            return runCatching {
                val cmdline = java.io.File("/proc/self/cmdline")
                if (cmdline.exists()) {
                    cmdline.readText().trim().trim { it <= ' ' || it == '\u0000' }
                } else null
            }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: runCatching {
                    val activityThread = Class.forName("android.app.ActivityThread")
                    val method = activityThread.getMethod("currentProcessName")
                    method.invoke(null) as? String
                }.getOrNull()
                ?: context.packageName
        }

        /** Determine whether the current process is a child process dedicated to rendering crash error pages. */
        fun isCrashProcess(context: android.content.Context): Boolean =
            getProcessNameCompat(context).endsWith(":crash")
    }

    override fun attachBaseContext(base: android.content.Context) {
        // The earliest entry: ready log and crash placement before any Hilt injection/business initialization.
        // A crash in early startup (such as Hilt injection chain instantiation @Singleton tool) occurs before FileLogger is initialized.
        // will leave no traces, so the log and global crash handler are placed first in attachBaseContext.
        FileLogger.init(base)
        AILogger.init(base)
        installCrashHandler()
        // Global proxy entry: must be set before any Hilt injection / OkHttpClient construction,
        // Make all HTTP links on the App side (dialogue, MCP, update check, etc.) go through the global/provider proxy as needed.
        // Use base instead of the local context defined below: attachBaseContext stage base is the legal Context.
        AppProxy.applyGlobal(base)
        val tag = base.getSharedPreferences(LANG_PREFS, android.content.Context.MODE_PRIVATE)
            .getString(LANG_KEY, null)
        val locale = when {
            tag.isNullOrBlank() -> java.util.Locale.ENGLISH
            vyme.ai.agent.core.util.LanguageRegistry.isSupported(tag) -> java.util.Locale.forLanguageTag(tag)
            else -> java.util.Locale.ENGLISH
        }
        val config = android.content.res.Configuration(base.resources.configuration)
        config.setLocale(locale)
        super.attachBaseContext(base.createConfigurationContext(config))
    }

    /** Hilt field injection: available after the super call of [onCreate]. */
    @Inject
    lateinit var logSettings: LogSettingsRepository

    /** Background keepalive switch persistence. */
    @Inject
    lateinit var keepaliveSettings: KeepaliveSettingsRepository

    /** WorkManager Worker Factory: Enable @HiltWorker (KeepaliveWorker) to inject dependencies. */
    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    /** MCP Lifecycle Manager: Connect to the configured remote server upon startup. */
    @Inject
    lateinit var mcpManager: McpManager

    /** MCP configuration warehouse: monitors mcp.json for external direct editing upon startup, refreshes the list within seconds and triggers reconnection after changes are made. */
    @Inject
    lateinit var mcpConfigRepository: vyme.ai.agent.feature.agent.domain.mcp.McpConfigRepository

    /** Tool authorization rule warehouse: monitor permissions.json for external direct editing upon startup, and refresh the rules within seconds after changes are made. */
    @Inject
    lateinit var permissionRulesRepository: vyme.ai.agent.feature.agent.domain.permission.PermissionRulesRepository

    /** Skill configuration warehouse: Monitor external changes in the skills directory and skills.json upon startup, and refresh the skill list within seconds of changes. */
    @Inject
    lateinit var skillConfigRepository: vyme.ai.agent.feature.agent.domain.skill.SkillConfigRepository

    /** Old Room git credentials one-time migrater: upon startup, the old table data is written into the git-credentials file and then the table is deleted (the real source has been moved to the file). */
    @Inject
    lateinit var legacyCredentialMigrator: vyme.ai.agent.feature.credentials.data.LegacyCredentialMigrator

    /** Sensitive field encryption migrator: Upon startup, the historical plaintext API Key/password/private key files are encrypted and written back (idempotent). */
    @Inject
    lateinit var secretEncryptionMigrator: vyme.ai.agent.feature.settings.data.SecretEncryptionMigrator

    /** git credential repository: Migrate the old cleartext credential files to the encoded format upon startup. */
    @Inject
    lateinit var fileCredentialRepository: vyme.ai.agent.feature.credentials.data.repository.FileCredentialRepository

    /** A unified pop-up window bridge for three-terminal git lack of credentials: monitor non-login requests sent by the credential helper in the container via file IPC,
     *  Expose StateFlow for global pop-up window backfill and feed back to git. Must be started in the main thread (FileObserver is bound to the main Looper). * /
    @Inject
    lateinit var credentialRequestBridge: vyme.ai.agent.feature.credentials.data.CredentialRequestBridge

    /** Execution mode repository (local PRoot / remote SSH). */
    @Inject
    lateinit var executionModeRepository: vyme.ai.agent.feature.settings.data.repository.ExecutionModeRepository

    /** Application language preference warehouse: persist the language selected by the user for synchronous reading by attachBaseContext. */
    @Inject
    lateinit var languageSettings: LanguageSettingsRepository

    /** Execution mode synchronization cache: read the first frame from DataStore and inject DI at startup. */
    @Inject
    lateinit var executionModeHolder: vyme.ai.agent.feature.settings.data.repository.ExecutionModeHolder

    /** Remote SSH connection manager: Start-up configuration to establish a connection in remote mode. */
    @Inject
    lateinit var remoteSshConnection: vyme.ai.agent.feature.agent.domain.container.RemoteSshConnection

    /** Connection configuration parser for currently active profile: driver reconnection when connection/profile/mode changes. */
    @Inject
    lateinit var activeRemoteConnectionResolver: vyme.ai.agent.feature.agent.domain.container.ActiveRemoteConnectionResolver

    /** Workspace repository: Reload the workspace after successful SSH reconnection. */
    @Inject
    lateinit var workspaceRepository: vyme.ai.agent.feature.workspace.data.repository.WorkspaceRepository

    /** Connect and synchronize repository: Injection to create @Singleton instance early in startup, which internally automatically connects/disconnects the mount following the current workspace. */
    @Inject
    lateinit var remoteRepository: vyme.ai.agent.feature.workspace.domain.repository.RemoteRepository

    /** Model metadata service: Asynchronously pulls the model directory from this warehouse upon startup (12h cache, silent on failure, and full built-in data). */
    @Inject
    lateinit var modelMetadataService: ModelMetadataService

    /** Provider-level proxy registry: Build provider→agent index upon startup for AppProxy to dispatch by target host. */
    @Inject
    lateinit var providerProxyRegistry: vyme.ai.agent.feature.settings.data.repository.ProviderProxyRegistry

    /** Permanent scope: Continuously synchronize the persistent log level to FileLogger. */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        if (isCrashProcess(this)) {
            // The crash error page runs in a separate :crash process.
            // Resolutely not execute super.onCreate() (to avoid triggering Hilt’s @Inject field injection and implicit business class loading),
            // also resolutely does not start the main process business coroutine, database access or resident services, so that the error page has a pure and lightweight rendering environment.
            return
        }
        super.onCreate()
        logDeviceInfo()
        // Attach the provider-level proxy registry to AppProxy (applyGlobal has been completed in attachBaseContext),
        // Afterwards, the provider-specific proxy is assigned according to the target host; when there is no provider configuration, the global proxy is rolled back.
        AppProxy.registerProviderProxyRegistry(providerProxyRegistry)
        // Register the full version of BouncyCastle to put the background IO coroutine to avoid loading a large number of cryptography classes on the main thread and blocking the first screen;
        // Remote SSH connection is performed in appScope, just complete the registration before use.
        appScope.launch(Dispatchers.IO) {
            registerBouncyCastle()
        }
        createNotificationChannels()
        // Start credential request monitoring: cred-req-* written by the credential helper in the container → backfill the global pop-up window → feed git back to continue running.
        credentialRequestBridge.start()
        // ── Non-critical background tasks: Delay execution after the first screen ──
        // JIT compiles giant Composable (AIChatPanel, etc.) during cold start to allocate ~39MB, triggering a GC storm and blocking the main thread.
        // These file decompression/migration/network refresh tasks allocate a large number of temporary objects in the background thread. If they are run at the same time as JIT, GC pressure will be superimposed.
        // Delay 500ms to allow the JIT compilation window to pass first, and first-screen rendering will not be interfered by GC. The tasks themselves are idempotent, and there is no impact if they are delayed by 500ms.
        appScope.launch {
            kotlinx.coroutines.delay(500)
            ContainerInstaller.extractDocs(this@AIEditorApp)
        }
        appScope.launch {
            kotlinx.coroutines.delay(500)
            ContainerInstaller.extractPrompts(this@AIEditorApp)
        }
        appScope.launch {
            kotlinx.coroutines.delay(500)
            ContainerInstaller.extractScripts(this@AIEditorApp)
        }
        appScope.launch {
            kotlinx.coroutines.delay(500)
            ContainerInstaller.extractAgents(this@AIEditorApp)
        }
        appScope.launch {
            kotlinx.coroutines.delay(500)
            legacyCredentialMigrator.migrateIfNeeded()
        }
        appScope.launch {
            kotlinx.coroutines.delay(500)
            secretEncryptionMigrator.migrateIfNeeded()
        }
        appScope.launch {
            kotlinx.coroutines.delay(500)
            fileCredentialRepository.migrateToEncoded()
        }
        appScope.launch {
            kotlinx.coroutines.delay(800)
            modelMetadataService.refreshFromNetworkIfStale()
        }
        appScope.launch {
            kotlinx.coroutines.delay(800)
            vyme.ai.agent.feature.settings.data.local.ProviderPresetLibrary.refreshFromNetworkIfStale(this@AIEditorApp)
        }
        // The persistence level is loaded upon startup and takes effect in real time as the settings page is changed (the only synchronization point).
        appScope.launch {
            logSettings.levelFlow.collectLatest { FileLogger.setMinLevel(it) }
        }
        // Upon startup, the first frame execution mode cache is read from the DataStore to the ExecutionModeHolder synchronously for DI @Provides to read synchronously.
        // Asynchronous reading of the first frame mode is written to ExecutionModeHolder. Delegation layer (DelegatingCommandEngine/DelegatingFileAccess)
        // Each time the method is called, it is forwarded according to holder.currentMode(), which does not depend on the injection timing, so it doesn’t matter if the holder is written a few milliseconds later——
        // The first command/file operation must be after the UI is started, when the holder is already ready.
        // The SSH connection is placed in the background, and failure does not block the UI (the first command will trigger ensureInstalled retry when the connection fails).
        appScope.launch {
            val mode = executionModeRepository.executionModeFlow.first()
            executionModeHolder.setMode(mode)
        }
        // SSH connection supervision is resident (idle when config is empty): Periodic detection, automatic reconnection when disconnected, and reloading the workspace and synchronized documents after successful reconnection.
        appScope.launch {
            remoteSshConnection.startSupervisor(appScope) {
                runCatching { workspaceRepository.initialize() }
                    .onFailure { FileLogger.w(TAG, "Failed to reload workspace after SSH reconnection", it) }
                syncDocsToRemote()
                releaseBuiltinAssetsToRemote()
            }
        }
        // If the connection configuration of the currently active profile changes (edit connection/edit profile/switch profile/switch mode), the connection will be reconnected, and the changed connection will take effect immediately.
        appScope.launch {
            combine(
                activeRemoteConnectionResolver.activeConfigFlow,
                executionModeHolder.mode
            ) { config, mode -> config to mode }.collect { (config, mode) ->
                if (mode != vyme.ai.agent.feature.settings.data.repository.ExecutionMode.REMOTE_SSH) return@collect
                if (config == null || config == remoteSshConnection.config) return@collect
                runCatching {
                    remoteSshConnection.connect(config)
                    // After successful connection, the built-in documents will be synchronized to the remote ~/.vyme/docs/ for AI to review.
                    syncDocsToRemote()
                    releaseBuiltinAssetsToRemote()
                }.onFailure { FileLogger.e(TAG, "SSH connection failed, will retry on first command", it) }
            }
        }
        // "Follow the current workspace" of connection and synchronization is automatically executed by RemoteRepository internally monitoring workspace changes (ready when injection is started):
        // When the workspace is ready/switched, it will automatically disconnect the mounts of non-current workspaces and connect the mounts of the current workspace that have "Automatically connect when the application starts" checked.
        // The only reactor for background keepalive notifications: listening switch, starting and stopping the resident mode of TerminalKeepaliveService.
        // Covers both real-time switching of the settings page and cold start recovery. Disable is only issued when "turning from on to off".
        // Avoid pulling up a service that has never been opened out of thin air in order to close it.
        appScope.launch {
            var last: Boolean? = null
            keepaliveSettings.enabledFlow.distinctUntilChanged().collect { enabled ->
                if (enabled) {
                    TerminalKeepaliveService.enablePersistent(this@AIEditorApp)
                    // WorkManager: Check the survival of the service periodically and automatically start it after being killed.
                    KeepaliveWorker.schedule(this@AIEditorApp)
                } else if (last == true) {
                    TerminalKeepaliveService.disablePersistent(this@AIEditorApp)
                    KeepaliveWorker.cancel(this@AIEditorApp)
                }
                last = enabled
            }
        }
        // Connect to the configured MCP server and register its tools into ToolRegistry (it has its own internal scope, failure will not affect startup).
        mcpManager.start()
        // Permission rules are activated by the App and are permanently subscribed (AI evaluation must read the latest rules at any time); MCP configuration and skill list
        // is instead subscribed to on-demand by the respective consumers (McpManager/Settings page), no need to pull it up here.
        appScope.launch { permissionRulesRepository.startWatching() }
        // Continuously synchronize the workspace mode cache and bring it out with the report when it crashes
        appScope.launch {
            executionModeRepository.executionModeFlow.collect { mode ->
                currentWorkspaceMode = mode.name
            }
        }
        // After 10 seconds of healthy startup of the main process, the continuous crash count and error page display flag will be automatically cleared and the healthy state will be restored.
        appScope.launch {
            kotlinx.coroutines.delay(10_000)
            resetCrashState(this@AIEditorApp)
        }
        // Language switching is managed uniformly by MainActivity’s attachBaseContext + recreate().
        // MainActivity inherits ComponentActivity (not AppCompatActivity),
        // The automatic recreate of AppCompatDelegate.setApplicationLocales does not take effect.
        // If both locales are set at the same time, competition will result in occasional language confusion.
    }

    /** Record device/version information: When the user reports "the container cannot be started on a certain system version", the system and ABI context must first be included in the log. */
    private fun logDeviceInfo() {
        runCatching {
            val versionName = packageManager.getPackageInfo(packageName, 0).versionName
            FileLogger.i(
                TAG,
                "Device information: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}" +
                    "(API ${Build.VERSION.SDK_INT})，ABI=${Build.SUPPORTED_ABIS.joinToString(",")}，" +
                    "targetSdk=${applicationInfo.targetSdkVersion}，nativeLibraryDir=${applicationInfo.nativeLibraryDir}，" +
                    "Version=$versionName"
            )
        }.onFailure { FileLogger.w(TAG, "Failed to record device information", it) }
    }

    /** HiltWorkerFactory: The Worker of @HiltWorker can be injected into the Repository only after it is created by this factory. */
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    /**
     * Read all built-in documents under assets/docs (including guide/advanced/ and other classification subdirectories), and synchronize them to the remote ~/.vyme/docs/ through SSH exec.
     * When AI consults the setup documentation in ~/.vyme/docs/ in remote mode, these files need to exist on the remote server.
     * Called after successful connection and reconnection to ensure that remote documents are updated with the App upgrade. Failures are only logged and the process is not blocked.
     */
    private suspend fun syncDocsToRemote() {
        runCatching {
            val docs = linkedMapOf<String, String>()
            collectAssetDocs("docs", "", docs)
            remoteSshConnection.uploadDocs(docs)
        }.onFailure { FileLogger.w(TAG, "Failed to synchronize built-in documents to remote", it) }
    }

    /**
     * Releases the built-in subagent definition (Explore) and panel example script to remote `~/.vyme/agents`, `~/.vyme/scripts`.
     * Global agents/scripts in remote mode are subject to the remote end. The built-in defaults need to exist on the remote end to be used out of the box; only missing ones are filled and user modifications are not overwritten.
     */
    private suspend fun releaseBuiltinAssetsToRemote() {
        remoteSshConnection.uploadBuiltinFiles("agents", collectAssetBytes("agents"))
        remoteSshConnection.uploadBuiltinFiles("scripts", collectAssetBytes("vyme/scripts"), executable = true)
    }

    /** Collect flat files (name → bytes) in the assets directory. Directory entries are skipped. */
    private fun collectAssetBytes(assetDir: String): Map<String, ByteArray> {
        val out = linkedMapOf<String, ByteArray>()
        assets.list(assetDir)?.forEach { entry ->
            runCatching { assets.open("$assetDir/$entry").use { out[entry] = it.readBytes() } }
                .onFailure { FileLogger.w(TAG, "Failed to read built-in resources: $assetDir/$entry", it) }
        }
        return out
    }

    /** Collect assets documents recursively, and the key is the path relative to docs/ (such as guide/terminal.md). */
    private fun collectAssetDocs(assetDir: String, relativePrefix: String, out: MutableMap<String, String>) {
        val entries = assets.list(assetDir) ?: return
        for (entry in entries) {
            val assetPath = "$assetDir/$entry"
            val relativePath = if (relativePrefix.isEmpty()) entry else "$relativePrefix/$entry"
            try {
                out[relativePath] = assets.open(assetPath).bufferedReader().use { it.readText() }
            } catch (e: java.io.IOException) {
                // Directory item: assets.open throws IOException on the directory and processes it recursively
                collectAssetDocs(assetPath, relativePath, out)
            }
        }
    }

    /** Register the full version of BouncyCastle to replace the cropped version that comes with Android.
     *  sshj 0.38.0 uses X25519 for key exchange. Android’s own BC provider does not contain the X25519 algorithm.
     *  You need to remove the cropped version first and then register the full version of bcprov-jdk18on (sshj transitive dependency) and tell sshj to use it.
     *  Must be completed before any sshj calls. * /
    private fun registerBouncyCastle() {
        // First remove the cropped version of BC that comes with Android, and then register the full version bcprov-jdk18on.
        // Use addProvider instead of insertProviderAt(…, 1): BC only needs to exist in the Provider list for sshj
        // You can find it by name through SecurityUtils.setSecurityProvider("BC"), there is no need to rank it at the highest priority.
        // If it is raised to the 1st position, it will preempt the KeyStore search when OkHttp/Conscrypt initializes the default SSLContext.
        // BC registered the BKS type but did not have a matching default truststore, causing KeyStoreException: BKS not found to be thrown.
        // (shown by crashes on HTTPS requests such as detecting updates). Put it at the end to let the system’s own provider continue to be responsible for TLS.
        java.security.Security.removeProvider("BC")
        java.security.Security.addProvider(org.bouncycastle.jce.provider.BouncyCastleProvider())
        SecurityUtils.setSecurityProvider("BC")
    }

    /**
     * Capture unhandled exceptions: pull up a full-screen error page after placing the order (display crash details, support copying),
     * then kills the process to restart the system and restore the error page.
     *
     * The process must be killed: after the main thread crashes, its Looper is dead. If the process is not killed, the error page window will appear.
     * But onCreate never executes (white screen), and is eventually killed by the system as ANR. AMS detects after killing
     * If the process dies during Activity creation, the process will be automatically restarted and CrashActivity will be restored.
     * Only when the main thread of the new process is healthy can the error page be rendered normally.
     *
     * Anti-recursion: When the error page itself crashes, the disk drop mark is still there, and it is directly returned to the system default processor to avoid infinite restarts.
     */
    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        val isCrash = isCrashProcess(this)
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            val processName = getProcessNameCompat(this)
            FileLogger.e("CRASH", "Thread ${thread.name} Uncaught Exception (Process=$processName)", throwable)
            // Synchronize flush buffer log before crash to prevent the last segment (including errors in this line) from being left in the memory and lost.
            FileLogger.flushSync()

            // 1. If an exception occurs in the :crash process itself: return the system default processor and exit completely, and never pull up the error page again.
            if (isCrash) {
                FileLogger.e(TAG, "An exception occurred in the crash error page process, forcing the process to terminate to avoid recursion.")
                previous?.uncaughtException(thread, throwable)
                Process.killProcess(Process.myPid())
                return@setDefaultUncaughtExceptionHandler
            }

            // 2. The main process crashes: Check the frequency and status of the crash to prevent an infinite loop.
            val prefs = getSharedPreferences(CRASH_PREFS, MODE_PRIVATE)
            val isUiShowing = prefs.getBoolean(KEY_CRASH_UI_SHOWING, false)
            val lastCrashTime = prefs.getLong(KEY_LAST_CRASH_TIME, 0L)
            val now = System.currentTimeMillis()
            val recentCrashCount = if (now - lastCrashTime < CRASH_RESET_WINDOW_MS) {
                prefs.getInt(KEY_CRASH_COUNT, 0) + 1
            } else {
                1
            }
            prefs.edit()
                .putLong(KEY_LAST_CRASH_TIME, now)
                .putInt(KEY_CRASH_COUNT, recentCrashCount)
                .apply()

            // Meltdown protection: The error page is being displayed and crashes, or the crash reaches the threshold in a short period of time.
            if (isUiShowing || recentCrashCount >= MAX_CONSECUTIVE_CRASHES) {
                FileLogger.e(TAG, "triggers crash protection (isUiShowing=$isUiShowing, count=$recentCrashCount), terminates the self-start and leaves it to the system for processing")
                previous?.uncaughtException(thread, throwable)
                Process.killProcess(Process.myPid())
                return@setDefaultUncaughtExceptionHandler
            }

            prefs.edit().putBoolean(KEY_CRASH_UI_SHOWING, true).apply()
            try {
                startActivity(
                    Intent(this, CrashActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        putExtra(CrashActivity.EXTRA_THREAD_NAME, thread.name)
                        putExtra(CrashActivity.EXTRA_STACK, stackTraceOf(throwable))
                        putExtra(CrashActivity.EXTRA_SCREEN, currentRoute)
                        putExtra(CrashActivity.EXTRA_WORKSPACE_MODE, currentWorkspaceMode)
                        putExtra(CrashActivity.EXTRA_MEMORY, memorySummary())
                    }
                )
            } catch (t: Throwable) {
                // Failure to start the error page (such as system restrictions): hand back the default processor to prevent the crash from being swallowed
                FileLogger.e(TAG, "Failed to launch crash error page", t)
                prefs.edit().remove(KEY_CRASH_UI_SHOWING).apply()
                previous?.uncaughtException(thread, throwable)
                return@setDefaultUncaughtExceptionHandler
            }
            Process.killProcess(Process.myPid())
        }
    }

    /**
     * The memory snapshot of the crashed process is brought out with the report. It must be collected in the main process - the error page is run in the :crash independent process.
     * What is read there is only the heap of the reporting process, which is meaningless for locating OOM.
     */
    private fun memorySummary(): String = runCatching {
        val runtime = Runtime.getRuntime()
        val maxMb = runtime.maxMemory() / 1024 / 1024
        val usedMb = (runtime.totalMemory() - runtime.freeMemory()) / 1024 / 1024
        val am = getSystemService(ACTIVITY_SERVICE) as ActivityManager
        val pssMb = runCatching {
            am.getProcessMemoryInfo(intArrayOf(Process.myPid())).firstOrNull()?.totalPss?.toLong()?.div(1024)
        }.getOrNull()
        buildString {
            append("heap ").append(usedMb).append('/').append(maxMb).append("MB")
            if (pssMb != null) append(", PSS ").append(pssMb).append("MB")
            append(", memoryClass ").append(am.memoryClass).append("MB")
            append(", lowRam ").append(am.isLowRamDevice)
        }
    }.getOrDefault("unavailable")

    private fun stackTraceOf(throwable: Throwable): String {
        val sw = java.io.StringWriter()
        throwable.printStackTrace(java.io.PrintWriter(sw))
        val text = sw.toString()
        return if (text.length > MAX_CRASH_STACK_CHARS) {
            text.take(MAX_CRASH_STACK_CHARS) + "\n...[truncated]"
        } else {
            text
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                "terminal_service",
                getString(R.string.notification_channel_terminal_service),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_terminal_service_desc)
                setShowBadge(false)
            }
            notificationManager.createNotificationChannel(channel)

            // Agent completion notification: requires pop-up window + sound, which is different from the silent resident notification of terminal_service.
            val agentChannel = NotificationChannel(
                "agent_complete",
                getString(R.string.notification_channel_agent_complete),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = getString(R.string.notification_channel_agent_complete_desc)
                setShowBadge(false)
            }
            notificationManager.createNotificationChannel(agentChannel)
        }
    }
}
