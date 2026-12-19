package vyme.ai.agent

import vyme.ai.agent.feature.agent.domain.model.AppMode
import vyme.ai.agent.feature.agent.presentation.component.FileBrowserDialog
import android.content.ClipData
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Surface
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import vyme.ai.agent.core.theme.AIEditorTheme
import vyme.ai.agent.core.theme.AppThemePreset
import vyme.ai.agent.core.ui.BetaWatermark
import vyme.ai.agent.core.ui.ImageSource
import vyme.ai.agent.core.ui.ImageViewerHost
import vyme.ai.agent.core.ui.ImageViewerRequest
import vyme.ai.agent.core.ui.LocalImageViewer
import vyme.ai.agent.core.ui.PAGE_MOTION_MS
import vyme.ai.agent.core.ui.VerticalSplitHandle
import vyme.ai.agent.core.ui.drawerWidth
import vyme.ai.agent.core.ui.isExpandedWidth
import vyme.ai.agent.core.ui.pageEnter
import vyme.ai.agent.core.ui.pageExit
import vyme.ai.agent.core.ui.rememberImageViewerState
import vyme.ai.agent.core.ui.rememberViewerDecodeSpec
import vyme.ai.agent.feature.agent.presentation.AIAgentViewModel
import vyme.ai.agent.feature.agent.presentation.AgentAttachment
import vyme.ai.agent.feature.agent.presentation.component.AIChatPanel
import vyme.ai.agent.feature.agent.presentation.component.ChatDrawerContent
import vyme.ai.agent.feature.agent.presentation.component.chatImageLoader
import vyme.ai.agent.feature.agent.presentation.component.openSentAttachment
import vyme.ai.agent.feature.editor.presentation.CodeEditorScreen
import vyme.ai.agent.feature.editor.presentation.EditorFileTreeHost
import vyme.ai.agent.feature.browser.presentation.BrowserScreen
import vyme.ai.agent.feature.git.presentation.GitViewModel
import vyme.ai.agent.feature.credentials.presentation.component.CredentialScreen
import vyme.ai.agent.feature.git.presentation.component.GitScreen
import vyme.ai.agent.feature.onboarding.data.OnboardingStatus
import vyme.ai.agent.feature.onboarding.domain.OnboardingCoordinator
import vyme.ai.agent.feature.onboarding.domain.OnboardingStateHolder
import vyme.ai.agent.feature.onboarding.domain.OnboardingStep
import vyme.ai.agent.feature.onboarding.presentation.LocalOnboardingTargetRegistry
import vyme.ai.agent.feature.onboarding.presentation.OnboardingOverlay
import vyme.ai.agent.feature.onboarding.presentation.OnboardingTargetRegistry
import vyme.ai.agent.feature.settings.data.repository.KeepaliveSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.AppThemeMode
import vyme.ai.agent.feature.settings.data.repository.BackgroundSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.ScreenOnSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.ThemeSettingsRepository
import vyme.ai.agent.feature.settings.presentation.SettingsViewModel
import vyme.ai.agent.feature.settings.presentation.FetchState
import vyme.ai.agent.feature.settings.presentation.UpdateCheckUiState
import vyme.ai.agent.feature.settings.presentation.component.githubReleaseUrl
import vyme.ai.agent.feature.settings.presentation.component.SettingsScreen
import vyme.ai.agent.feature.settings.presentation.component.UpdateCheckDialog
import vyme.ai.agent.feature.settings.presentation.component.decodeBackgroundBitmap
import vyme.ai.agent.feature.settings.presentation.component.openUrl
import vyme.ai.agent.feature.settings.presentation.component.settingsPageBackground
import vyme.ai.agent.feature.terminal.domain.TerminalKeepaliveService
import vyme.ai.agent.feature.terminal.presentation.TerminalViewModel
import vyme.ai.agent.feature.terminal.presentation.component.TerminalScreen
import vyme.ai.agent.feature.workspace.presentation.WorkspaceViewModel
import vyme.ai.agent.feature.workspace.presentation.component.CreateAndroidProjectScreen
import vyme.ai.agent.feature.workspace.presentation.component.ProjectTypeScreen
import vyme.ai.agent.feature.workspace.presentation.component.ProjectsScreen
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import vyme.ai.agent.R

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    /** is used to restore the resident keep-alive notification in the foreground during cold start (the startup of App.onCreate may be blocked by background FGS restrictions). */
    @Inject
    lateinit var keepaliveSettings: KeepaliveSettingsRepository

    @Inject
    lateinit var themeSettings: ThemeSettingsRepository

    @Inject
    lateinit var backgroundSettings: BackgroundSettingsRepository

    /** Screen always-on switch: Only constrains the screen in the foreground of the App, and the system automatically disables it when switching to the background. */
    @Inject
    lateinit var screenOnSettings: ScreenOnSettingsRepository

    /** Language preference: read synchronously to apply locale when attachBaseContext, recreate when changed. When the */
    @Inject
    lateinit var languageSettings: vyme.ai.agent.feature.settings.data.repository.LanguageSettingsRepository

    /** App returns to the foreground, if SSH is disconnected in remote mode, a reconnection will be triggered. */
    @Inject
    lateinit var remoteSshConnection: vyme.ai.agent.feature.agent.domain.container.RemoteSshConnection

    @Inject
    lateinit var executionModeHolder: vyme.ai.agent.feature.settings.data.repository.ExecutionModeHolder

    /** Three-terminal (UI/AI Bash/interactive terminal) git unified pop-up bridge for lack of credentials: monitor the file IPC request of the helper after AIEditorApp is started. */
    @Inject
    lateinit var credentialRequestBridge: vyme.ai.agent.feature.credentials.data.CredentialRequestBridge

    /** The progress of the first boot boot is persisted. */
    @Inject
    lateinit var onboardingRepository: vyme.ai.agent.feature.onboarding.data.OnboardingRepository

    @Inject
    lateinit var browserManager: vyme.ai.agent.feature.agent.domain.tool.browser.BrowserManager

    /** Performance Sampler: After manually opening the performance panel, press the routing attribute module to do long-term occupancy analysis. */
    @Inject
    lateinit var perfMonitor: vyme.ai.agent.core.perf.PerfMonitor

    override fun attachBaseContext(newBase: android.content.Context) {
        // Synchronize the language selected by the application user before creating the Activity to ensure that cold start also takes effect.
        // Hilt has not been injected yet and is read directly from SharedPreferences synchronously.
        val tag = newBase.getSharedPreferences("language_prefs_sync", android.content.Context.MODE_PRIVATE)
            .getString("language_tag", null)
        val locale = when {
            tag.isNullOrBlank() -> java.util.Locale.ENGLISH
            vyme.ai.agent.core.util.LanguageRegistry.isSupported(tag) -> java.util.Locale.forLanguageTag(tag)
            else -> java.util.Locale.ENGLISH
        }
        val config = android.content.res.Configuration(newBase.resources.configuration)
        config.setLocale(locale)
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }

    @Suppress("DEPRECATION") // Global update application resources locale, createConfigurationContext cannot be replaced
    override fun onCreate(savedInstanceState: Bundle?) {
        // Revert from cold boot splash screen theme to app main theme
        setTheme(R.style.Theme_Vyme)
        // Draw under the system status bar/navigation bar to integrate the application background and the system bar (eliminate separated color blocks).
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        // Off-screen WebView hides the host: Delays mounting until the first frame to avoid layout traversal during onCreate from being superimposed on the first screen.
        // WebView is actually created when the browser page is opened for the first time. hiddenHost only provides the onAttachedToWindow environment for it, and there is no impact if it is delayed by 200ms.
        lifecycleScope.launch {
            kotlinx.coroutines.delay(200)
            val hiddenHost = android.widget.FrameLayout(this@MainActivity).apply {
                layoutParams = android.view.ViewGroup.LayoutParams(1, 1)
                alpha = 0.001f
                translationX = -10000f
            }
            findViewById<android.view.ViewGroup>(android.R.id.content)?.addView(hiddenHost)
            browserManager.attachHiddenHost(hiddenHost)
        }
        // Monitor language preference changes, update Application/Activity locale and rebuild.
        lifecycleScope.launch {
            languageSettings.languageFlow.drop(1).distinctUntilChanged().collect { tag ->
                // Synchronously update the Configuration of the Application context to ensure that the
                // Resources (such as context.getString in ViewModel) can also get the correct locale.
                val app = applicationContext
                val locale = when {
                    tag.isNullOrBlank() -> java.util.Locale.ENGLISH
                    vyme.ai.agent.core.util.LanguageRegistry.isSupported(tag) -> java.util.Locale.forLanguageTag(tag)
                    else -> java.util.Locale.ENGLISH
                }
                val config = android.content.res.Configuration(app.resources.configuration)
                config.setLocale(locale)
                app.resources.updateConfiguration(config, app.resources.displayMetrics)
                recreate()
            }
        }
        // The screen is always on: the window flag only constrains the screen when the activity is visible, and the system automatically releases it when it retreats to the background, without manual release.
        lifecycleScope.launch {
            screenOnSettings.enabledFlow.collect { enabled ->
                if (enabled) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }
        // API 30+: Switch to ADJUST_NOTHING globally, and rememberImeBottomInset() takes over the keyboard padding.
        // must be set uniformly at the Activity level, and cannot be saved/restored in each composable——
        // New and old pages coexist during the NavHost transition animation. Dispose and restore softInputMode of the old page will trigger window re-layout and cause a white screen.
        if (Build.VERSION.SDK_INT >= 30) {
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        }
        setContent {
            // Theme is collected before the content gate so the splash screen already uses the
            // selected theme. No light placeholder is drawn at all: the window background and the
            // splash share one colour, so a cold start never flashes white.
            val themeMode by themeSettings.themeModeFlow.collectAsStateWithLifecycle(initialValue = AppThemeMode.AUTO)
            val themePresetId by themeSettings.themePresetIdFlow.collectAsStateWithLifecycle(initialValue = null)
            val dynamicColor by themeSettings.dynamicColorFlow.collectAsStateWithLifecycle(initialValue = false)
            val systemDarkTheme = isSystemInDarkTheme()
            val darkTheme = when (themeMode) {
                AppThemeMode.AUTO -> systemDarkTheme
                AppThemeMode.DARK -> true
                AppThemeMode.LIGHT -> false
            }
            val view = LocalView.current
            SideEffect {
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !darkTheme
                controller.isAppearanceLightNavigationBars = !darkTheme
            }

            LaunchedEffect(darkTheme) {
                browserManager.setAppDarkTheme(darkTheme)
            }

            // ──Delay first frame loading──
            // During cold start, JIT needs to compile giant Composables such as AIChatPanel, ChatInputBar, etc.
            // Compile allocation ~39MB → Trigger GC storm → The main thread is blocked for 150-950ms.
            // The splash screen is the only thing on screen for the first ~3 s, so JIT can warm the hot
            // path behind it and the heavy chat tree mounts without a visible hitch.
            var contentReady by remember { androidx.compose.runtime.mutableStateOf(false) }
            // Survives rotation: the splash must not replay on a configuration change.
            var splashDone by androidx.compose.runtime.saveable.rememberSaveable {
                androidx.compose.runtime.mutableStateOf(false)
            }
            LaunchedEffect(Unit) {
                androidx.compose.runtime.withFrameNanos { }
                kotlinx.coroutines.delay(200)
                contentReady = true
            }

            AIEditorTheme(
                darkTheme = darkTheme,
                preset = AppThemePreset.findById(themePresetId),
                dynamicColor = dynamicColor
            ) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    // Global custom background image: superimposed on all page content (watermark effect), with adjustable transparency.
                    // Does not intercept touch events; pop-up windows (Dialog independent windows) are not affected by hierarchy.
                    val bgPath by backgroundSettings.imagePathFlow.collectAsStateWithLifecycle(initialValue = null)
                    val bgAlpha by backgroundSettings.alphaFlow.collectAsStateWithLifecycle(initialValue = BackgroundSettingsRepository.DEFAULT_ALPHA)
                    Box(modifier = Modifier.fillMaxSize()) {
                        if (contentReady) {
                        AppNavigation(
                            onboardingRepository = onboardingRepository,
                            perfMonitor = perfMonitor
                        )
                        // Global credentials pop-up window: Covers all pages. If the command line git lacks credentials, it will pop up on any page.
                        vyme.ai.agent.feature.credentials.presentation.component.GlobalCredentialDialogHost(
                            bridge = credentialRequestBridge
                        )
                        if (bgPath != null && bgAlpha > 0f) {
                            val screen = LocalView.current
                            val bitmap by produceState<ImageBitmap?>(initialValue = null, bgPath) {
                                value = kotlinx.coroutines.withContext(Dispatchers.IO) {
                                    decodeBackgroundBitmap(
                                        bgPath!!,
                                        screen.width.coerceAtLeast(1),
                                        screen.height.coerceAtLeast(1)
                                    )
                                }
                            }
                            bitmap?.let {
                                Image(
                                    bitmap = it,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .alpha(bgAlpha)
                                )
                            }
                        }
                        // beta package global watermark, placed on the top layer, does not intercept touches.
                        BetaWatermark()
                        }
                        if (!splashDone) {
                            vyme.ai.agent.core.ui.splash.VymeSplashScreen(
                                onFinished = { splashDone = true }
                            )
                        }
                    }
                }
            }
        }

        // is in the foreground at this time, and starting the foreground service must be allowed: if the user has turned on resident keepalive, add a notification.
        lifecycleScope.launch {
            if (keepaliveSettings.isEnabled()) {
                TerminalKeepaliveService.enablePersistent(this@MainActivity)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // When remote mode returns to the foreground, if SSH is disconnected, reconnection will be triggered immediately without waiting for supervisor polling.
        if (executionModeHolder.currentMode() == vyme.ai.agent.feature.settings.data.repository.ExecutionMode.REMOTE_SSH) {
            lifecycleScope.launch {
                runCatching { remoteSshConnection.tryReconnectIfDisconnected() }
            }
        }
    }

    override fun onDestroy() {
        browserManager.detachHiddenHost()
        super.onDestroy()
    }

}

/** The default width ratio of the right column of the large screen, as well as the upper and lower limits of the drag column - leave at least 30% width on both sides. */
private const val DEFAULT_PANE_SPLIT = 0.5f
private const val MIN_PANE_SPLIT = 0.3f
private const val MAX_PANE_SPLIT = 0.7f

/**
 * Root navigation container.
 *
 * [ModalNavigationDrawer] is placed **outside** the [NavHost], making the life cycle of the Drawer independent of page switching.
 *
 * The page transition is unified through [pageEnter] / [pageExit].
 *
 * **Note**: The terminal page hosts the native TerminalView. Historically, enabling transition has resulted in "a white screen on the sidebar immediately after exiting the terminal"——
 * During the transition period, the old and new pages coexisted, and the old page dispose switched softInputMode back to adjustResize to trigger window re-layout.
 * The rendering pipeline is interrupted after opening animation overlay with Drawer. This path has been uniformly set by onCreate with softInputMode and
 * `rememberImeBottomInset` Hold the empty onDispose; if the white screen reappears, first downgrade the terminal routing transition to None to eliminate suspicion.
 *
 * The ViewModel is raised to this level of creation so that the Drawer content and the AIChatPanel share the same instance.
 */
/** Nav route -> perf panel module name. The editor route carries query params, so match by prefix. */
private fun perfModuleOf(route: String?): String = when {
    route == null -> "other"
    route == "projects" -> "projects"
    route == "chat" -> "chat"
    route.startsWith("editor") -> "editor"
    route == "terminal" -> "terminal"
    route == "browser" -> "browser"
    route == "git" || route == "credentials" -> "git"
    route == "settings" -> "settings"
    else -> "other"
}

@Composable
fun AppNavigation(
    onboardingRepository: vyme.ai.agent.feature.onboarding.data.OnboardingRepository,
    perfMonitor: vyme.ai.agent.core.perf.PerfMonitor
) {
    val navController = rememberNavController()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    // Used to determine the current route: Drawer gesture is only allowed on the chat page.
    val currentBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = currentBackStackEntry?.destination?.route

    // records the current route to the global, and the crash report uses it to locate the crash page.
    LaunchedEffect(currentRoute) {
        AIEditorApp.currentRoute = currentRoute
        // Performance sampling is assigned to modules according to routes, and is used for module-level occupancy analysis by the performance panel.
        perfMonitor.setModule(perfModuleOf(currentRoute))
    }

    // Activity-level ViewModel - Drawer and AIChatPanel share the same instance.
    val agentViewModel: AIAgentViewModel = hiltViewModel()
    val settingsViewModel: SettingsViewModel = hiltViewModel()
    val workspaceViewModel: WorkspaceViewModel = hiltViewModel()

    // ── First boot boot──
    val onboardingStateHolder = remember { OnboardingStateHolder() }
    val onboardingUiState by onboardingStateHolder.state.collectAsStateWithLifecycle()
    val onboardingRegistry = remember { OnboardingTargetRegistry() }
    val onboardingScope = rememberCoroutineScope()
    val onboardingCoordinator = remember {
        OnboardingCoordinator(
            stateHolder = onboardingStateHolder,
            onPersist = { status ->
                onboardingRepository.markStatus(status)
            },
            scope = onboardingScope
        )
    }
    // Startup judgment: IN_PROGRESS activates booting.
    LaunchedEffect(Unit) {
        val status = onboardingRepository.status()
        onboardingCoordinator.initialize(status ?: OnboardingStatus.IN_PROGRESS)
    }

    // Automatically check for updates: asynchronous detection when entering the homepage (switch is on and at most once a day, silent on failure)
    LaunchedEffect(Unit) {
        settingsViewModel.checkUpdate(manual = false)
    }

    // When the sidebar is open, the system return key first closes the sidebar.
    BackHandler(enabled = drawerState.isOpen) {
        scope.launch { drawerState.close() }
    }

    // Data required for the sidebar.
    val currentWorkspace by workspaceViewModel.current.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(currentWorkspace) {
        // When the remote mode connection is not ready, currentWorkspace is null and setWorkspace is not triggered to avoid empty paths igniting session loading.
        val path = currentWorkspace?.path ?: return@LaunchedEffect
        agentViewModel.setWorkspace(path)
    }

    val sessions by agentViewModel.sessions.collectAsStateWithLifecycle()
    val appMode by agentViewModel.appMode.collectAsStateWithLifecycle()
    val currentSessionId by agentViewModel.currentSessionId.collectAsStateWithLifecycle()
    val agentStates by agentViewModel.agentStates.collectAsStateWithLifecycle()
    val awaitingPermissionSessionIds by agentViewModel.awaitingPermissionSessionIds.collectAsStateWithLifecycle()
    val subSessionsByParent by agentViewModel.subSessionsByParent.collectAsStateWithLifecycle()
    val expandedPaths by agentViewModel.expandedPaths.collectAsStateWithLifecycle()
    val expandingPath by agentViewModel.expandingPath.collectAsStateWithLifecycle()
    val fileOpPaths by agentViewModel.fileOpPaths.collectAsStateWithLifecycle()
    val browseState by agentViewModel.browseState.collectAsStateWithLifecycle()
    val browseClipboard by agentViewModel.browseClipboard.collectAsStateWithLifecycle()
    val pasteConflict by agentViewModel.pasteConflict.collectAsStateWithLifecycle()
    val chatSearchQuery by agentViewModel.chatSearchQuery.collectAsStateWithLifecycle()
    val chatSearchState by agentViewModel.chatSearchState.collectAsStateWithLifecycle()

    // ── Export Session: SAF Save File──
    var pendingExportSessionId by remember { mutableStateOf<String?>(null) }
    var pendingImportParent by remember { mutableStateOf<String?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val clipboard = LocalClipboard.current
    val sessionExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val sessionId = pendingExportSessionId
        if (uri != null && sessionId != null) {
            scope.launch {
                val os = withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri) }
                if (os != null) {
                    agentViewModel.exportSession(sessionId, os) { success ->
                        Toast.makeText(
                            context,
                            context.getString(if (success) R.string.chat_export_session_done else R.string.chat_export_session_failed),
                            if (success) Toast.LENGTH_SHORT else Toast.LENGTH_LONG
                        ).show()
                    }
                } else {
                    Toast.makeText(context, context.getString(R.string.chat_export_session_failed), Toast.LENGTH_LONG).show()
                }
                pendingExportSessionId = null
            }
        } else {
            pendingExportSessionId = null
        }
    }
    val importFilesLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        val parent = pendingImportParent
        pendingImportParent = null
        if (parent != null && uris.isNotEmpty()) {
            agentViewModel.importBrowseFiles(parent, uris, context) { ok ->
                if (!ok) toastFileOpFailed(context, R.string.file_browser_import_failed)
            }
        }
    }
    val importFolderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        val parent = pendingImportParent
        pendingImportParent = null
        if (parent != null && uri != null) {
            agentViewModel.importBrowseFolder(parent, uri, context) { ok ->
                if (!ok) toastFileOpFailed(context, R.string.file_browser_import_failed)
            }
        }
    }

    // ──Large screen (tablet landscape and above) layout──
    val expanded = isExpandedWidth()
    // The permanent sidebar is only open on the chat page: the terminal/editor/settings are all full-screen pages, which are squeezed by the sidebar and become difficult to use.
    // The permanent sidebar only looks at the window width: it only expands on the chat page, and will slide back when switching to other pages (see sidebarWidth below).
    val permanentDrawer = expanded

    // Refresh the file list when the sidebar appears: the local mode takes into account inotify leak events, and the remote mode relies entirely on it without inotify.
    // You cannot directly stare at drawerState.isOpen: the permanent sidebar of a large screen does not go away. ModalNavigationDrawer, drawerState is always Closed.
    // In such large screen remote mode, the file tree can only be refreshed manually using the button. Change to "sidebar visible": use a narrow window to see if the drawer is open.
    // Use the large screen to see if it stops on the chat page (the sidebar only expands on the chat page).
    val sidebarVisible = if (permanentDrawer) currentRoute == "chat" else drawerState.isOpen
    LaunchedEffect(sidebarVisible) {
        if (sidebarVisible) agentViewModel.refreshBrowse()
    }

    // Right column workbench: editor/terminal/Git and chat are side by side under the large screen, and the narrow window still takes the full-screen route.
    var paneKind by rememberSaveable { mutableStateOf(WorkbenchPaneKind.NONE) }
    var paneEditorPath by rememberSaveable { mutableStateOf("") }
    var paneEditorLine by rememberSaveable { mutableIntStateOf(0) }
    var paneSplit by rememberSaveable { mutableFloatStateOf(DEFAULT_PANE_SPLIT) }

    // When the right column is opened, press the return key to close it first. Limited chat page: The right column of other pages is not rendered, and return events cannot be swallowed there.
    BackHandler(
        enabled = expanded && currentRoute == "chat" &&
            paneKind != WorkbenchPaneKind.NONE && !drawerState.isOpen
    ) {
        paneKind = WorkbenchPaneKind.NONE
    }

    // Open a file: on wide screens inside the right workbench pane, on narrow screens via the
    // fullscreen editor route.
    val openFile: (String, Int, Boolean) -> Unit = { filePath, line, fromDrawer ->
        if (expanded) {
            paneEditorPath = filePath
            paneEditorLine = line
            paneKind = WorkbenchPaneKind.EDITOR
            // The permanent sidebar does not need closing; with a modal drawer (tablet portrait
            // etc.) the drawer should collapse after a file is picked.
            if (!permanentDrawer) scope.launch { drawerState.close() }
        } else {
            scope.launch { drawerState.close() }
            navController.navigate(
                "editor?path=${android.net.Uri.encode(filePath)}&line=$line&drawer=$fromDrawer"
            ) {
                // Reuse the editor entry when it is already on top so stacked destinations do not
                // pile up duplicated editor screens.
                launchSingleTop = true
            }
        }
    }

    // Tapping a file in the tree: images go to the built-in fullscreen viewer, APKs to the system
    // installer, everything else to the editor.
    var showFiles by rememberSaveable { mutableStateOf(false) }
    val drawerImageViewerState = rememberImageViewerState()
    val drawerDecodeSpec = rememberViewerDecodeSpec()
    val drawerImageLoad = remember(agentViewModel.fileAccess, drawerDecodeSpec) {
        chatImageLoader(agentViewModel.fileAccess, drawerDecodeSpec.maxEdge, drawerDecodeSpec.maxPixels)
    }
    val openTreeEntry: (String) -> Unit = { path ->
        val name = path.trimEnd('/').substringAfterLast('/')
        val ext = name.substringAfterLast('.', "").lowercase()
        when {
            ext in PREVIEWABLE_IMAGE_EXTS -> drawerImageViewerState.show(
                ImageViewerRequest(listOf(ImageSource.ContainerPath(path)), name)
            )
            ext in INSTALLABLE_APK_EXTS -> scope.launch {
                openSentAttachment(
                    context,
                    AgentAttachment(
                        fileName = name,
                        containerPath = path,
                        localPath = "",
                        mimeType = APK_MIME_TYPE,
                        sizeBytes = 0L,
                        isImage = false
                    ),
                    agentViewModel.fileAccess
                )
            }
            else -> {
                showFiles = false
                openFile(path, 0, true)
            }
        }
    }

    // Shared file-tree data and actions for the editor's standard navigation drawer. Same sources
    // as the chat sidebar, so both stay in sync no matter where a file is opened from.
    val editorFileTreeHost = EditorFileTreeHost(
        browseState = browseState,
        expandedPaths = expandedPaths,
        expandingPath = expandingPath,
        fileOpPaths = fileOpPaths,
        clipboard = browseClipboard,
        pasteConflict = pasteConflict,
        onToggleExpand = { agentViewModel.toggleExpand(it) },
        onOpenFile = openTreeEntry,
        onRefreshBrowse = { agentViewModel.refreshBrowse() },
        onCreateFile = { parent, name ->
            agentViewModel.createBrowseFile(parent, name) { ok ->
                if (!ok) toastFileOpFailed(context, R.string.file_browser_create_failed)
            }
        },
        onCreateFolder = { parent, name ->
            agentViewModel.createBrowseFolder(parent, name) { ok ->
                if (!ok) toastFileOpFailed(context, R.string.file_browser_create_failed)
            }
        },
        onRenameEntry = { path, newName ->
            agentViewModel.renameBrowseEntry(path, newName) { ok ->
                if (!ok) toastFileOpFailed(context, R.string.file_browser_rename_failed)
            }
        },
        onDeleteEntry = { path ->
            agentViewModel.deleteBrowseEntry(path) { ok ->
                if (!ok) toastFileOpFailed(context, R.string.file_browser_delete_failed)
            }
        },
        onCopyEntry = { path, name -> agentViewModel.copyBrowseEntry(path, name) },
        onCutEntry = { path, name -> agentViewModel.cutBrowseEntry(path, name) },
        onPasteEntry = { targetDir, onResult ->
            agentViewModel.pasteBrowseEntry(targetDir, onResult)
        },
        onPasteOverwrite = { agentViewModel.pasteBrowseEntryOverwrite() },
        onCancelPasteOverwrite = { agentViewModel.clearPasteConflict() },
        onClearClipboard = { agentViewModel.clearBrowseClipboard() },
        onImportFiles = { parent ->
            pendingImportParent = parent
            importFilesLauncher.launch(arrayOf("*/*"))
        },
        onImportFolder = { parent ->
            pendingImportParent = parent
            importFolderLauncher.launch(null)
        },
        onCopyPath = { path ->
            scope.launch {
                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("file-path", path)))
                Toast.makeText(context, context.getString(R.string.git_toast_path_copied), Toast.LENGTH_SHORT).show()
            }
        }
    )

    // Terminal / Git: on wide screens they toggle inside the workbench pane, on narrow screens
    // they become fullscreen routes.
    val openWorkbench: (WorkbenchPaneKind) -> Unit = { target ->
        if (expanded) {
            paneKind = if (paneKind == target) WorkbenchPaneKind.NONE else target
        } else {
            val route = when (target) {
                WorkbenchPaneKind.TERMINAL -> "terminal"
                WorkbenchPaneKind.GIT -> "git"
                WorkbenchPaneKind.BROWSER -> "browser"
                else -> "chat"
            }
            navController.navigate(route)
        }
    }

    // Sidebar body: the modal drawer and the permanent wide-screen sidebar share it, avoiding a
    // few dozen duplicated parameters in two places.
    val drawerBody: @Composable () -> Unit = {
        val workspaces by workspaceViewModel.workspaces.collectAsStateWithLifecycle()
        val currentEnvironment by workspaceViewModel.environment.collectAsStateWithLifecycle()
        val instaboxReady by workspaceViewModel.instaboxReady.collectAsStateWithLifecycle()
        val e2bReady by workspaceViewModel.e2bReady.collectAsStateWithLifecycle()
        val closeDrawer: () -> Unit = {
            if (!permanentDrawer) scope.launch { drawerState.snapTo(DrawerValue.Closed) }
        }
        ChatDrawerContent(
            workspaces = workspaces,
            currentWorkspaceName = currentWorkspace?.name,
            onSelectWorkspace = { name ->
                agentViewModel.stopAllAndCloseTerminal()
                workspaceViewModel.selectWorkspace(name)
            },
            onProjectMenuOpened = { workspaceViewModel.refreshAvailability() },
            hasRunningSessions = { agentViewModel.hasRunningSessionsInCurrentWorkspace() },
            onOpenProjects = {
                closeDrawer()
                if (!navController.popBackStack("projects", false)) navController.navigate("projects")
            },
            onOpenEditor = { closeDrawer(); openFile("", 0, false) },
            onOpenGit = { closeDrawer(); openWorkbench(WorkbenchPaneKind.GIT) },
            onOpenTerminal = { closeDrawer(); openWorkbench(WorkbenchPaneKind.TERMINAL) },
            selectedEnvironment = currentEnvironment,
            instaboxReady = instaboxReady,
            e2bReady = e2bReady,
            onSelectEnvironment = { workspaceViewModel.selectEnvironment(it) },
            onOpenRemoteEnvironments = {
                closeDrawer()
                navController.navigate("settings")
            },
            onNewChat = { agentViewModel.newSession(); closeDrawer() },
            appMode = appMode,
            onAppModeChange = { agentViewModel.setAppMode(it) },
            sessions = sessions,
            currentSessionId = currentSessionId,
            agentStates = agentStates,
            awaitingPermissionSessionIds = awaitingPermissionSessionIds,
            subSessionsByParent = subSessionsByParent,
            browseState = browseState,
            expandedPaths = expandedPaths,
            expandingPath = expandingPath,
            fileOpPaths = fileOpPaths,
            clipboard = browseClipboard,
            pasteConflict = pasteConflict,
            onToggleExpand = { agentViewModel.toggleExpand(it) },
            onOpenFile = openTreeEntry,
            onRefreshBrowse = { agentViewModel.refreshBrowse() },
            onCreateFile = { parent, name ->
                agentViewModel.createBrowseFile(parent, name) { ok ->
                    if (!ok) toastFileOpFailed(context, R.string.file_browser_create_failed)
                }
            },
            onCreateFolder = { parent, name ->
                agentViewModel.createBrowseFolder(parent, name) { ok ->
                    if (!ok) toastFileOpFailed(context, R.string.file_browser_create_failed)
                }
            },
            onRenameEntry = { path, newName ->
                agentViewModel.renameBrowseEntry(path, newName) { ok ->
                    if (!ok) toastFileOpFailed(context, R.string.file_browser_rename_failed)
                }
            },
            onDeleteEntry = { path ->
                agentViewModel.deleteBrowseEntry(path) { ok ->
                    if (!ok) toastFileOpFailed(context, R.string.file_browser_delete_failed)
                }
            },
            onCopyEntry = { path, name ->
                agentViewModel.copyBrowseEntry(path, name)
            },
            onCutEntry = { path, name ->
                agentViewModel.cutBrowseEntry(path, name)
            },
            onPasteEntry = { targetDir, onResult ->
                agentViewModel.pasteBrowseEntry(targetDir, onResult)
            },
            onClearClipboard = { agentViewModel.clearBrowseClipboard() },
            onImportFiles = { parent ->
                pendingImportParent = parent
                importFilesLauncher.launch(arrayOf("*/*"))
            },
            onImportFolder = { parent ->
                pendingImportParent = parent
                importFolderLauncher.launch(null)
            },
            onCopyPath = { path ->
                scope.launch {
                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("file-path", path)))
                    Toast.makeText(context, context.getString(R.string.git_toast_path_copied), Toast.LENGTH_SHORT).show()
                }
            },
            onPasteOverwrite = { agentViewModel.pasteBrowseEntryOverwrite() },
            onCancelPasteOverwrite = { agentViewModel.clearPasteConflict() },
            onSelect = {
                agentViewModel.selectSession(it.id)
                if (!permanentDrawer) scope.launch { drawerState.close() }
            },
            onDelete = { agentViewModel.deleteSession(it.id) },
            onDeleteSessions = { agentViewModel.deleteSessions(it) },
            onRename = { session, title -> agentViewModel.renameSession(session.id, title) },
            onTogglePin = { agentViewModel.togglePinSession(it.id) },
            onExport = { session ->
                pendingExportSessionId = session.id
                val safeTitle = session.title.replace(Regex("[^\\w\\u4e00-\\u9fa5\\-]"), "_")
                sessionExportLauncher.launch("vyme-session-$safeTitle-${System.currentTimeMillis()}.tar.gz")
            },
            onNavigateToSettings = {
                navController.navigate("settings")
                if (!permanentDrawer) scope.launch { drawerState.snapTo(DrawerValue.Closed) }
            },
            searchQuery = chatSearchQuery,
            searchState = chatSearchState,
            onSearchQueryChange = { agentViewModel.updateChatSearchQuery(it) },
            onClearSearch = { agentViewModel.clearChatSearch() },
            onOpenSearchHit = { hit ->
                agentViewModel.openChatSearchHit(hit)
                if (!permanentDrawer) scope.launch { drawerState.close() }
            }
        )
    }

    // Main body (NavHost): on wide screens it sits to the right of the Row; on narrow windows it goes into the modal drawer container.
    val navBody: @Composable () -> Unit = {
        NavHost(
            navController = navController,
            // Open straight into the conversation. The project/workspace picker stays reachable
            // from the drawer (onOpenProjects) and from the chat header.
            startDestination = "chat",
            // During the transition period, the exit page will move to the left out of its own area, and will be drawn to the left permanent session sidebar if not clamped on a large screen.
            modifier = Modifier.fillMaxSize().clipToBounds(),
            enterTransition = { pageEnter(forward = true) },
            exitTransition = { pageExit(forward = true) },
            popEnterTransition = { pageEnter(forward = false) },
            popExitTransition = { pageExit(forward = false) }
        ) {
            composable("projects") {
                ProjectsScreen(
                    onOpenProject = {
                        navController.navigate("chat") { launchSingleTop = true }
                    },
                    onCreateProject = { navController.navigate("project-type") },
                    onOpenSettings = { navController.navigate("settings") },
                    hasRunningSessions = { agentViewModel.hasRunningSessionsInCurrentWorkspace() },
                    onSwitchConfirmed = { agentViewModel.stopAllAndCloseTerminal() },
                    viewModel = workspaceViewModel
                )
            }
            composable("chat") {
                // LocalUriHandler is covered in the chat area: Markdown link clicks are dispatched by this handler by default.
                // File path-like links (without scheme or file://) are blocked to jump to the editor, and the rest (http/https, etc.) still use the system browser.
                val defaultUriHandler = androidx.compose.ui.platform.LocalUriHandler.current
                val fileUriHandler = remember(defaultUriHandler, expanded) {
                    FileAwareUriHandler(defaultUriHandler) { filePath, line ->
                        openFile(filePath, line, false)
                    }
                }
                val paneOpen = expanded && paneKind != WorkbenchPaneKind.NONE
                // When dragging the handle, the displacement pixels must be converted into column proportions, so note down the actual measured width of the container.
                var rowWidthPx by remember { mutableIntStateOf(0) }
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .onSizeChanged { rowWidthPx = it.width }
                ) {
                    Box(modifier = Modifier.weight(if (paneOpen) paneSplit else 1f)) {
                        CompositionLocalProvider(
                            androidx.compose.ui.platform.LocalUriHandler provides fileUriHandler
                        ) {
                            AIChatPanel(
                                viewModel = agentViewModel,
                                settingsViewModel = settingsViewModel,
                                workspaceViewModel = workspaceViewModel,
                                onOpenDrawer = { scope.launch { drawerState.open() } },
                                onCreateProject = { navController.navigate("project-type") },
                                showMenuButton = !permanentDrawer,
                                onNavigateToGit = { openWorkbench(WorkbenchPaneKind.GIT) },
                                onNavigateToBrowser = { openWorkbench(WorkbenchPaneKind.BROWSER) },
                                onNavigateToNetwork = { navController.navigate("network") },
                                onOpenFiles = { showFiles = true },
                                onNavigateToCredentials = { navController.navigate("credentials") },
                                onNavigateToSettings = { navController.navigate("settings") },
                                onAppConfigurations = { navController.navigate("app-config") },
                                onBuildApk = { navController.navigate("build-apk") },
                                terminalActive = paneOpen && paneKind == WorkbenchPaneKind.TERMINAL,
                                gitActive = paneOpen && paneKind == WorkbenchPaneKind.GIT,
                                browserActive = paneOpen && paneKind == WorkbenchPaneKind.BROWSER,
                                onboardingStep = if (onboardingUiState.active) onboardingUiState.step else null,
                                onSelectModelInOnboarding = {
                                    if (onboardingUiState.active && onboardingUiState.step == OnboardingStep.SIMULATE_CHOOSE_MODEL) {
                                        onboardingCoordinator.nextStep()
                                    }
                                },
                                onDismissModelSheetInOnboarding = {
                                    if (onboardingUiState.active && onboardingUiState.step == OnboardingStep.SIMULATE_CHOOSE_MODEL) {
                                        onboardingCoordinator.goToStep(OnboardingStep.OPEN_MODEL_PICKER)
                                    }
                                }
                            )
                        }
                    }
                    if (paneOpen) {
                        VerticalSplitHandle(
                            onDragDelta = { dx ->
                                if (rowWidthPx > 0) {
                                    paneSplit = (paneSplit + dx / rowWidthPx)
                                        .coerceIn(MIN_PANE_SPLIT, MAX_PANE_SPLIT)
                                }
                            }
                        )
                        WorkbenchPaneContent(
                            kind = paneKind,
                            editorPath = paneEditorPath,
                            editorLine = paneEditorLine,
                            onClose = { paneKind = WorkbenchPaneKind.NONE },
                            onOpenFile = { path -> openFile(path, 0, false) },
                            modifier = Modifier.weight(1f - paneSplit)
                        )
                    }
                }
            }
            composable("project-type") {
                ProjectTypeScreen(
                    onNavigateToAndroidDetails = { navController.navigate("android-project") },
                    onCreated = {
                        navController.navigate("chat") {
                            launchSingleTop = true
                            popUpTo("projects") { inclusive = false }
                        }
                    },
                    onNavigateBack = { navController.popBackStack() },
                    onSwitchConfirmed = { agentViewModel.stopAllAndCloseTerminal() }
                )
            }
            composable("android-project") {
                CreateAndroidProjectScreen(
                    onNavigateBack = { navController.popBackStack() },
                    onCreated = {
                        navController.navigate("chat") {
                            launchSingleTop = true
                            popUpTo("projects") { inclusive = false }
                        }
                    },
                    onSwitchConfirmed = { agentViewModel.stopAllAndCloseTerminal() }
                )
            }
            composable("settings") {
                // Reuse Activity-level settingsViewModel (created and init at the top of MainActivity),
                // Avoid creating another NavBackStackEntry-level instance and repeatedly running init and 9-way flow subscription when entering the settings page.
                // This is the main reason why the sidebar click setting is "stuck".
                SettingsScreen(
                    viewModel = settingsViewModel,
                    onNavigateBack = {
                        val fromChat = navController.previousBackStackEntry?.destination?.route == "chat"
                        navController.popBackStack()
                        if (!expanded && fromChat) scope.launch { drawerState.open() }
                    },
                    onStopAllAndCloseTerminal = { agentViewModel.stopAllAndCloseTerminal() },
                    onRerunOnboarding = {
                        // "Rerun Boot" from the settings page: clear the status and return to in_progress, activate the boot and return to the chat page.
                        scope.launch {
                            onboardingRepository.resetToInProgress()
                            onboardingCoordinator.resetAndStart()
                            navController.navigate("chat") {
                                popUpTo("chat") { inclusive = false }
                            }
                        }
                    },
                    onboardingStep = onboardingUiState.step.takeIf { onboardingUiState.active },
                    onOnboardingModelAdded = {
                        if (onboardingUiState.active && onboardingUiState.step == OnboardingStep.SIMULATE_FETCH_DIALOG) {
                            navController.popBackStack()
                            onboardingCoordinator.nextStep()
                        }
                    },
                    onOnboardingDismissFetchDialog = {
                        if (onboardingUiState.active && onboardingUiState.step == OnboardingStep.SIMULATE_FETCH_DIALOG) {
                            onboardingCoordinator.goToStep(OnboardingStep.PROVIDER_FETCH_MODELS)
                        }
                    }
                )
            }
            composable("terminal") { entry ->
                val terminalViewModel: TerminalViewModel = hiltViewModel()
                TerminalScreen(
                    viewModel = terminalViewModel,
                    onNavigateBack = {
                        // You may still receive clicks during the exit period, and the chat homepage that has become the current page cannot pop up.
                        if (navController.currentBackStackEntry === entry) {
                            navController.popBackStack()
                        }
                    }
                )
            }
            composable("browser") {
                val browserViewModel: vyme.ai.agent.feature.browser.presentation.BrowserViewModel = hiltViewModel()
                BrowserScreen(
                    browserManager = browserViewModel.browserManager,
                    onNavigateBack = { navController.popBackStack() }
                )
            }
            composable("network") {
                val networkViewModel: vyme.ai.agent.feature.network.presentation.NetworkRequestViewModel = hiltViewModel()
                vyme.ai.agent.feature.network.presentation.NetworkRequestScreen(
                    viewModel = networkViewModel,
                    onNavigateBack = { navController.popBackStack() }
                )
            }
            composable("git") {
                val gitViewModel: GitViewModel = hiltViewModel()
                GitScreen(
                    viewModel = gitViewModel,
                    onNavigateToCredentials = { navController.navigate("credentials") },
                    onNavigateBack = { navController.popBackStack() },
                    onOpenFile = { path -> openFile(path, 0, false) }
                )
            }
            composable("credentials") {
                val credentialViewModel: vyme.ai.agent.feature.credentials.presentation.CredentialViewModel = hiltViewModel()
                CredentialScreen(
                    viewModel = credentialViewModel,
                    onNavigateBack = { navController.popBackStack() }
                )
            }
            composable("app-config") {
                vyme.ai.agent.feature.workspace.presentation.component.AppConfigScreen(
                    workspacePath = currentWorkspace?.path,
                    onNavigateBack = { navController.popBackStack() }
                )
            }
            composable("build-apk") {
                vyme.ai.agent.feature.workspace.presentation.component.BuildApkScreen(
                    workspacePath = currentWorkspace?.path,
                    onNavigateBack = { navController.popBackStack() }
                )
            }
            composable(
                route = "editor?path={path}&line={line}&drawer={drawer}",
                arguments = listOf(
                    navArgument("path") {
                        type = NavType.StringType
                        defaultValue = ""
                    },
                    navArgument("line") {
                        type = NavType.IntType
                        defaultValue = 0
                    },
                    navArgument("drawer") {
                        type = NavType.BoolType
                        defaultValue = false
                    }
                )
            ) { entry ->
                // Entering from the sidebar file tree reopens the drawer on back (otherwise every
                // read file would force re-pulling the drawer); from chat links, back returns to
                // chat without reopening the drawer.
                val openDrawerOnBack = entry.arguments?.getBoolean("drawer") ?: false
                CodeEditorScreen(
                    path = entry.arguments?.getString("path").orEmpty(),
                    initialLine = entry.arguments?.getInt("line") ?: 0,
                    fileTreeHost = editorFileTreeHost,
                    onBack = {
                        navController.popBackStack()
                        if (openDrawerOnBack && !expanded) showFiles = true
                    }
                )
            }
        }
    }

    CompositionLocalProvider(
        LocalOnboardingTargetRegistry provides onboardingRegistry,
        LocalImageViewer provides drawerImageViewerState
    ) {
    Box(modifier = Modifier.fillMaxSize()) {
    // The picture clicked in the file tree goes to this viewer; the chat panel comes with one, and the two layers do not affect each other.
    ImageViewerHost(state = drawerImageViewerState, load = drawerImageLoad)
    FileBrowserDialog(
        visible = showFiles,
        onDismiss = { showFiles = false },
        browseState = browseState,
        expandedPaths = expandedPaths,
        expandingPath = expandingPath,
        fileOpPaths = fileOpPaths,
        clipboard = browseClipboard,
        pasteConflict = pasteConflict,
        onToggleExpand = { agentViewModel.toggleExpand(it) },
        onOpenFile = openTreeEntry,
        onRefreshBrowse = { agentViewModel.refreshBrowse() },
        onCreateFile = { parent, name ->
            agentViewModel.createBrowseFile(parent, name) { ok ->
                if (!ok) toastFileOpFailed(context, R.string.file_browser_create_failed)
            }
        },
        onCreateFolder = { parent, name ->
            agentViewModel.createBrowseFolder(parent, name) { ok ->
                if (!ok) toastFileOpFailed(context, R.string.file_browser_create_failed)
            }
        },
        onRenameEntry = { path, newName ->
            agentViewModel.renameBrowseEntry(path, newName) { ok ->
                if (!ok) toastFileOpFailed(context, R.string.file_browser_rename_failed)
            }
        },
        onDeleteEntry = { path ->
            agentViewModel.deleteBrowseEntry(path) { ok ->
                if (!ok) toastFileOpFailed(context, R.string.file_browser_delete_failed)
            }
        },
        onCopyEntry = { path, name -> agentViewModel.copyBrowseEntry(path, name) },
        onCutEntry = { path, name -> agentViewModel.cutBrowseEntry(path, name) },
        onPasteEntry = { targetDir, onResult ->
            agentViewModel.pasteBrowseEntry(targetDir, onResult)
        },
        onPasteOverwrite = { agentViewModel.pasteBrowseEntryOverwrite() },
        onCancelPasteOverwrite = { agentViewModel.clearPasteConflict() },
        onClearClipboard = { agentViewModel.clearBrowseClipboard() },
        onImportFiles = { parent ->
            pendingImportParent = parent
            importFilesLauncher.launch(arrayOf("*/*"))
        },
        onImportFolder = { parent ->
            pendingImportParent = parent
            importFolderLauncher.launch(null)
        },
        onCopyPath = { path ->
            scope.launch {
                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("file-path", path)))
                Toast.makeText(context, context.getString(R.string.git_toast_path_copied), Toast.LENGTH_SHORT).show()
            }
        }
    )
    if (expanded) {
        // Large screen does not include ModalNavigationDrawer: the sidebar is always on the left, and the scrim/gesture/anchor points of the drawer are completely useless here.
        // The sidebar is only expanded on the chat page: the settings page itself has two columns of "menu + details", and a layer of conversation sidebar is placed outside it to form three columns.
        // The width is tweened instead of directly added or deleted, otherwise the width of the right area will suddenly change, and it will flash obviously when cutting pages;
        // The duration and page transition take the same value, and the two animations end at the same time.
        val sidebarWidth by animateDpAsState(
            targetValue = if (currentRoute == "chat") drawerWidth() else 0.dp,
            animationSpec = tween(durationMillis = PAGE_MOTION_MS),
            label = "sidebar-width"
        )
        // After the sidebar is completely retracted, the entire subtree leaves the combination. You need to use SaveableStateHolder to catch the internal state.
        // Otherwise, every time you come back from the settings page, the tab will jump back to "session" and the scroll position of the file tree will be lost.
        val sidebarStateHolder = rememberSaveableStateHolder()
        Row(modifier = Modifier.fillMaxSize()) {
            if (sidebarWidth > 0.dp) {
                Box(
                    modifier = Modifier
                        .width(sidebarWidth)
                        .fillMaxHeight()
                        .clipToBounds()
                ) {
                    // The content is rendered according to the full width and then cropped: the internal layout of the sidebar is not rearranged during the collapsing process.
                    Box(
                        modifier = Modifier
                            .width(drawerWidth())
                            .fillMaxHeight()
                    ) {
                        sidebarStateHolder.SaveableStateProvider("chat-sidebar") {
                            drawerBody()
                        }
                    }
                }
                VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            Box(modifier = Modifier.weight(1f)) {
                navBody()
            }
        }
    } else {
        ModalNavigationDrawer(
            drawerState = drawerState,
            // Gesture slide-out is only enabled on chat pages; other pages are prohibited (but can always be closed when opened).
            gesturesEnabled = currentRoute == "chat" || drawerState.isOpen,
            drawerContent = {
                ModalDrawerSheet(
                    drawerShape = androidx.compose.foundation.shape.RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp),
                    drawerContainerColor = settingsPageBackground(),
                    drawerTonalElevation = 0.dp,
                    windowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
                    modifier = Modifier.width(drawerWidth())
                ) {
                    drawerBody()
                }
            }
        ) {
            navBody()
        }
    }

    // Check update pop-up window (global host: automatic detection is shared with manual checking on the about page, covering all pages)
    val updateCheckState by settingsViewModel.updateCheckState.collectAsStateWithLifecycle()
    if (updateCheckState != UpdateCheckUiState.Idle) {
        val version = remember {
            runCatching {
                context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "unknown"
            }.getOrDefault("unknown")
        }
        UpdateCheckDialog(
            state = updateCheckState,
            currentVersion = version,
            onDismiss = { settingsViewModel.dismissUpdateCheck() },
            onOpenRelease = { tag ->
                openUrl(context, githubReleaseUrl(tag))
                settingsViewModel.dismissUpdateCheck()
            }
        )
    }

    // Start the boot overlay for the first time (covering all routes, staying on the top layer throughout the entire process, and the page switching transition is smooth and never flickers).
    if (onboardingUiState.active) {
        OnboardingOverlay(
            stateHolder = onboardingStateHolder,
            coordinator = onboardingCoordinator,
            registry = onboardingRegistry,
            onNextStep = {
                val step = onboardingStateHolder.state.value.step
                when (step) {
                    OnboardingStep.OPEN_SIDEBAR -> {
                        scope.launch { drawerState.open() }
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.ENTER_SETTINGS -> {
                        navController.navigate("settings")
                        scope.launch { drawerState.snapTo(DrawerValue.Closed) }
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.CONFIG_PROVIDER -> {
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.PROVIDER_ADD -> {
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.PROVIDER_CONFIG_INFO -> {
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.PROVIDER_FETCH_MODELS -> {
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.SIMULATE_FETCH_DIALOG -> {
                        val current = settingsViewModel.providers.value.firstOrNull()
                        if (current != null && current.models.isEmpty()) {
                            settingsViewModel.saveProvider(current.copy(models = listOf("deepseek-v4-flash")))
                        }
                        navController.popBackStack()
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.OPEN_MODEL_PICKER -> {
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.SIMULATE_CHOOSE_MODEL -> {
                        val current = settingsViewModel.providers.value.firstOrNull()
                        if (current != null && current.models.isNotEmpty()) {
                            agentViewModel.setSessionProviderModel(current.id, current.effectiveModel.ifEmpty { current.models.first() })
                        }
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.SEND_MESSAGE -> {
                        onboardingCoordinator.complete()
                    }
                }
            },
            onTargetClick = {
                val step = onboardingStateHolder.state.value.step
                when (step) {
                    OnboardingStep.OPEN_SIDEBAR -> {
                        scope.launch { drawerState.open() }
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.ENTER_SETTINGS -> {
                        navController.navigate("settings")
                        scope.launch { drawerState.snapTo(DrawerValue.Closed) }
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.CONFIG_PROVIDER -> {
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.PROVIDER_ADD -> {
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.PROVIDER_CONFIG_INFO -> {
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.PROVIDER_FETCH_MODELS -> {
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.SIMULATE_FETCH_DIALOG -> {
                        val current = settingsViewModel.providers.value.firstOrNull()
                        if (current != null && current.models.isEmpty()) {
                            settingsViewModel.saveProvider(current.copy(models = listOf("deepseek-v4-flash")))
                        }
                        navController.popBackStack()
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.OPEN_MODEL_PICKER -> {
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.SIMULATE_CHOOSE_MODEL -> {
                        val current = settingsViewModel.providers.value.firstOrNull()
                        if (current != null && current.models.isNotEmpty()) {
                            agentViewModel.setSessionProviderModel(current.id, current.effectiveModel.ifEmpty { current.models.first() })
                        }
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.SEND_MESSAGE -> {
                        onboardingCoordinator.complete()
                    }
                }
            }
        )
    }
    }
    }
}

/** Sidebar file page write operation failed prompt (create/rename/delete shared). */
private fun toastFileOpFailed(context: android.content.Context, messageRes: Int) {
    Toast.makeText(context, context.getString(messageRes), Toast.LENGTH_SHORT).show()
}

/**
 * Chat area Markdown link processing: block the "container file path" link and give it to [onOpenFile] to open the editor.
 * The rest (http/https/mailto and other URLs) are delegated to the system default [delegate] (browser).
 *
 * Convention: AI uses `[display text](path)` to output a clickable path, and the path can have a `:Line number` suffix (such as `~/workspace/a.kt:42`).
 */
private class FileAwareUriHandler(
    private val delegate: androidx.compose.ui.platform.UriHandler,
    private val onOpenFile: (path: String, line: Int) -> Unit
) : androidx.compose.ui.platform.UriHandler {
    override fun openUri(uri: String) {
        val filePath = asChatFilePath(uri)
        if (filePath == null) {
            delegate.openUri(uri)
            return
        }
        val (path, line) = splitPathAndLine(filePath)
        onOpenFile(path, line)
    }
}

/** Hierarchical scheme with `//`: `http://`, `https://`, `file://`, `content://`, etc. */
private val HIERARCHICAL_SCHEME = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*)://")

/**
 * The URL type scheme without `//` can only be whitelisted for enumeration: the scheme syntax allows `.`, so in the root directory of the workspace
 * File link `notes.md:12` and `mailto:x` are grammatically indistinguishable. According to "a colon means the URL" will make the judgment
 * Such links are thrown to the browser and cannot be clicked.
 */
private val OPAQUE_URL_SCHEME = Regex(
    "^(mailto|tel|sms|smsto|geo|data|market|intent|about|javascript):",
    RegexOption.IGNORE_CASE
)

private val TRAILING_LINE = Regex("^(.*):(\\d+)$")

/** Click in the file tree to preview the image format in the built-in viewer (consistent with the image judgment of sendFile). */
private val PREVIEWABLE_IMAGE_EXTS = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")

/** Click in the file tree to adjust the installation package format of the system installer. */
private val INSTALLABLE_APK_EXTS = setOf("apk", "apks", "xapk")

private const val APK_MIME_TYPE = "application/vnd.android.package-archive"

/** Chat area link target → normalized file path; returns null if it is determined to be a URL (not `file` scheme). */
internal fun asChatFilePath(uri: String): String? {
    val hierarchical = HIERARCHICAL_SCHEME.find(uri)?.groupValues?.get(1)?.lowercase()
    return when {
        hierarchical == "file" -> android.net.Uri.decode(uri.removePrefix("file://"))
        hierarchical != null -> null // http/https/content and so on are handed over to the system
        OPAQUE_URL_SCHEME.containsMatchIn(uri) -> null // 
        else -> uri // Container absolute path or relative workspace path, including plain file names such as `notes.md:12`
    }
}

/** Remove the optional `:Line number` suffix; without it, the line number is 0.*/
internal fun splitPathAndLine(path: String): Pair<String, Int> {
    val cleaned = path.substringBefore('#').trim()
    val m = TRAILING_LINE.find(cleaned) ?: return cleaned to 0
    return m.groupValues[1] to (m.groupValues[2].toIntOrNull() ?: 0)
}
