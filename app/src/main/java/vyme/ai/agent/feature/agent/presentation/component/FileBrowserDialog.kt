package vyme.ai.agent.feature.agent.presentation.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import vyme.ai.agent.R
import vyme.ai.agent.core.theme.Spacing
import vyme.ai.agent.feature.agent.presentation.BrowseClipboard
import vyme.ai.agent.feature.agent.presentation.FileBrowseState
import vyme.ai.agent.feature.settings.presentation.component.settingsPageBackground
import compose.icons.FeatherIcons
import compose.icons.feathericons.ArrowLeft

/**
 * Full-screen file tree page. Slides in from the right and back out; lives in its own dialog
 * window so it stays light (no nav route) and sits above the chat, while the image viewer
 * dialog opened from a tree row still stacks above it.
 */
@Composable
fun FileBrowserDialog(
    visible: Boolean,
    onDismiss: () -> Unit,
    browseState: FileBrowseState,
    expandedPaths: Set<String>,
    expandingPath: String?,
    fileOpPaths: Set<String>,
    clipboard: BrowseClipboard?,
    pasteConflict: Pair<String, String>?,
    onToggleExpand: (String) -> Unit,
    onOpenFile: (String) -> Unit,
    onRefreshBrowse: () -> Unit,
    onCreateFile: (String, String) -> Unit,
    onCreateFolder: (String, String) -> Unit,
    onRenameEntry: (String, String) -> Unit,
    onDeleteEntry: (String) -> Unit,
    onCopyEntry: (String, String) -> Unit,
    onCutEntry: (String, String) -> Unit,
    onPasteEntry: (String, (Boolean) -> Unit) -> Unit,
    onPasteOverwrite: () -> Unit,
    onCancelPasteOverwrite: () -> Unit,
    onClearClipboard: () -> Unit,
    onImportFiles: (String) -> Unit,
    onImportFolder: (String) -> Unit,
    onCopyPath: (String) -> Unit
) {
    val transition = remember { MutableTransitionState(false) }
    transition.targetState = visible
    // Keep the window alive until the slide-out finishes.
    if (!transition.currentState && !transition.targetState) return

    LaunchedEffect(visible) { if (visible) onRefreshBrowse() }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        val lightBars = MaterialTheme.colorScheme.background.luminance() > 0.5f
        SideEffect {
            dialogWindow?.let { window ->
                window.setDimAmount(0f)
                window.setWindowAnimations(0)
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = lightBars
                    isAppearanceLightNavigationBars = lightBars
                }
            }
        }

        AnimatedVisibility(
            visibleState = transition,
            enter = slideInHorizontally(tween(300, easing = FastOutSlowInEasing)) { it },
            exit = slideOutHorizontally(tween(250, easing = FastOutSlowInEasing)) { it }
        ) {
            Surface(
                color = settingsPageBackground(),
                modifier = Modifier.fillMaxSize()
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .height(56.dp)
                            .padding(horizontal = Spacing.xs),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onDismiss) {
                            Icon(
                                imageVector = FeatherIcons.ArrowLeft,
                                contentDescription = stringResource(R.string.common_back),
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        Text(
                            text = stringResource(R.string.file_browser_page_title),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(start = Spacing.xs)
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(MaterialTheme.colorScheme.outlineVariant)
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .navigationBarsPadding()
                    ) {
                        FileBrowserTab(
                            state = browseState,
                            expandedPaths = expandedPaths,
                            expandingPath = expandingPath,
                            fileOpPaths = fileOpPaths,
                            clipboard = clipboard,
                            onToggleExpand = onToggleExpand,
                            onOpenFile = onOpenFile,
                            onRefresh = onRefreshBrowse,
                            onCreateFile = onCreateFile,
                            onCreateFolder = onCreateFolder,
                            onRenameEntry = onRenameEntry,
                            onDeleteEntry = onDeleteEntry,
                            onCopyEntry = onCopyEntry,
                            onCutEntry = onCutEntry,
                            onPasteEntry = onPasteEntry,
                            onClearClipboard = onClearClipboard,
                            onImportFiles = onImportFiles,
                            onImportFolder = onImportFolder,
                            onCopyPath = onCopyPath
                        )
                    }
                }
            }
        }

        pasteConflict?.let { (_, targetPath) ->
            AlertDialog(
                onDismissRequest = onCancelPasteOverwrite,
                title = { Text(stringResource(R.string.file_browser_paste_conflict_title)) },
                text = {
                    Text(
                        stringResource(
                            R.string.file_browser_paste_conflict_message,
                            targetPath.substringAfterLast('/')
                        )
                    )
                },
                confirmButton = {
                    TextButton(onClick = onPasteOverwrite) { Text(stringResource(R.string.common_overwrite)) }
                },
                dismissButton = {
                    TextButton(onClick = onCancelPasteOverwrite) { Text(stringResource(R.string.common_cancel)) }
                }
            )
        }
    }
}
