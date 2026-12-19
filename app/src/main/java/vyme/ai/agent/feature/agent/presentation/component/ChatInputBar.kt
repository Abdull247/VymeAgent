package vyme.ai.agent.feature.agent.presentation.component

import android.content.ClipData
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.tappableElement
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.BoxScope
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.togetherWith
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import vyme.ai.agent.R
import vyme.ai.agent.core.theme.AppFonts
import vyme.ai.agent.core.theme.Brand
import vyme.ai.agent.core.theme.Radius
import vyme.ai.agent.core.theme.Spacing
import vyme.ai.agent.core.theme.chatChromeColor
import vyme.ai.agent.core.theme.semanticColors
import vyme.ai.agent.core.ui.rememberImeBottomInset
import vyme.ai.agent.feature.onboarding.domain.OnboardingStep
import vyme.ai.agent.feature.onboarding.presentation.onboardingTarget
import vyme.ai.agent.feature.agent.domain.command.SlashCommand
import vyme.ai.agent.feature.agent.domain.command.SlashCommandKind
import vyme.ai.agent.feature.agent.domain.model.AgentMode
import vyme.ai.agent.feature.agent.domain.model.ReasoningEffort
import vyme.ai.agent.feature.agent.domain.model.TodoItem
import vyme.ai.agent.feature.agent.domain.permission.PermissionChoice
import vyme.ai.agent.feature.agent.domain.tool.PendingToolPermission
import vyme.ai.agent.feature.agent.domain.tool.mode.PlanApprovalRequest
import vyme.ai.agent.feature.agent.presentation.AgentUIState
import vyme.ai.agent.feature.agent.presentation.QueuedRequest
import vyme.ai.agent.feature.settings.domain.model.AIProviderConfig
import vyme.ai.agent.feature.settings.domain.model.ModelMetadata
import vyme.ai.agent.feature.settings.domain.model.modelMetadataKey
import vyme.ai.agent.feature.settings.domain.model.ProviderDashboardState
import vyme.ai.agent.feature.workspace.presentation.WorkspaceViewModel
import vyme.ai.agent.feature.workspace.presentation.component.WorkspaceMenuHost
import vyme.ai.agent.core.ui.ExpandableChevronIcon
import compose.icons.FeatherIcons
import compose.icons.feathericons.AlertCircle
import compose.icons.feathericons.AlertTriangle
import compose.icons.feathericons.ArrowUp
import compose.icons.feathericons.Check
import compose.icons.feathericons.ChevronDown
import compose.icons.feathericons.ChevronUp
import compose.icons.feathericons.Copy
import compose.icons.feathericons.Map
import compose.icons.feathericons.Maximize
import compose.icons.feathericons.MessageCircle
import compose.icons.feathericons.Play
import compose.icons.feathericons.Minimize
import compose.icons.feathericons.Plus
import compose.icons.feathericons.Square
import compose.icons.feathericons.Shield
import kotlinx.coroutines.launch

/** Gradient mask height covering the input bar; follows the IME. */
private val INPUT_BAR_MASK_HEIGHT = 110.dp

/** Input field height bounds; overflow scrolls inside the field and shows the expand button. */
private val INPUT_FIELD_MIN_HEIGHT = 44.dp
private val INPUT_FIELD_MAX_HEIGHT = 140.dp

/** Default M3 unlabeled TextField content padding; used to measure overflow. */
private val INPUT_FIELD_CONTENT_PADDING = 10.dp
private val INPUT_FIELD_VERTICAL_PADDING = 10.dp

/** Floating box geometry: inner inset, button slots and outer margins. */
private val INPUT_BAR_INSET = 6.dp
/** Idle (keyboard hidden) gap between the bar and the screen edge with gesture navigation. */
private val INPUT_BAR_IDLE_GAP = 38.dp
private val INPUT_BAR_SLOT = 44.dp
private val INPUT_BAR_TOGGLE_SLOT = 40.dp
private val INPUT_BAR_MARGIN_COLLAPSED = 10.dp
private val INPUT_BAR_MARGIN_EXPANDED = 6.dp

@Composable
internal fun ChatInputBar(
    value: String,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    /** Whether the Enter key can be sent directly: When turned on, the IME Enter key changes to "Send"; when turned off, the Enter key changes to "Send" (default). */
    enterToSend: Boolean = false,
    onStop: () -> Unit,
    isBusy: Boolean,
    workspaceViewModel: WorkspaceViewModel?,
    hasRunningSessions: () -> Boolean,
    onSwitchWorkspaceConfirmed: () -> Unit = {},
    onCreateProject: () -> Unit = {},
    activeProvider: AIProviderConfig?,
    providers: List<AIProviderConfig>,
    modelMetadata: Map<String, ModelMetadata>,
    onSelectModel: (String, String) -> Unit,
    currentMode: AgentMode,
    onToggleMode: (AgentMode) -> Unit,
    reasoningEffort: ReasoningEffort,
    onReasoningEffortChange: (ReasoningEffort) -> Unit,
    pendingAttachments: List<PendingUploadAttachment>,
    onRemoveAttachment: (Int) -> Unit,
    canUploadFiles: Boolean,
    canUploadImages: Boolean,
    onUploadFile: () -> Unit,
    onUploadImage: () -> Unit,
    onTakePhoto: () -> Unit,
    slashCommands: List<SlashCommand> = emptyList(),
    queuedRequests: List<QueuedRequest> = emptyList(),
    onRemoveQueued: (String) -> Unit = {},
    onMoveQueued: (Int, Int) -> Unit = { _, _ -> },
    onEditQueued: (QueuedRequest) -> Unit = {},
    onInterjectQueued: (String) -> Unit = {},
    tokenProgress: Float = 0f,
    tokenEstimated: Boolean = false,
    dashboardState: ProviderDashboardState = ProviderDashboardState.Idle,
    onRefreshDashboard: () -> Unit = {},
    onRefreshDashboardByButton: () -> Unit = {},
    onDashboardExpandedChange: (Boolean) -> Unit = {},
    todoItems: List<TodoItem> = emptyList(),
    @Suppress("UNUSED_PARAMETER")
    glassBackdrop: com.styropyr0.prismal.sources.PrismalGlassLayer? = null,
    @Suppress("UNUSED_PARAMETER")
    glassLuminance: () -> Float = { 0.5f },
    sessionId: String = "",
    onTodoExpandedChange: (Boolean) -> Unit = {},
    forceCollapseDashboard: Boolean = false,
    /** When the message list is scrolling, the content area fades out to 40% and stops scrolling to resume; used to reduce bottom interference when reading long lists (same as the git page tab bar). */
    isScrolling: Boolean = false,
    /** Reports the top edge of the visible input bar in window coordinates (px). */
    onBarTopInWindowPx: (Int) -> Unit = {},
    forceOpenModelSheet: Boolean = false,
    forceExpanded: Boolean = false,
    onSelectModelInOnboarding: (() -> Unit)? = null,
    onModelSheetDismiss: (() -> Unit)? = null,
    /** Replaces the idle placeholder, e.g. with the current onboarding question. */
    placeholder: String? = null,
    /** Swaps the text field and the composer tools for [selectionSlot] (onboarding chips). */
    selectionMode: Boolean = false,
    /** Content shown in place of the text field when [selectionMode] is true. */
    selectionSlot: (@Composable () -> Unit)? = null,
    /** Enables the send button without text: the user picked chips instead of typing. */
    selectionSendEnabled: Boolean = false,
    /**
     * Shows the composer tools (plus, model, reasoning). False during onboarding: the tools stay
     * composed but folded away, then unfold when the profile is complete.
     */
    toolsVisible: Boolean = true,
    modifier: Modifier = Modifier
) {
    val hasContent = value.isNotBlank() || pendingAttachments.isNotEmpty() || selectionSendEnabled
    val canSend = hasContent
    var showPlusMenu by remember { mutableStateOf(false) }
    var showWorkspacePicker by remember { mutableStateOf(false) }
    var showFullScreenInput by remember { mutableStateOf(false) }
    // The String overload of TextField will retain the old selection subscript when replacing the entire string (the cursor will stop in the middle when clicking the shortcut command to complete).
    // Here is a self-supported TextFieldValue: Move the cursor to the end when changing the value externally.
    var inputFieldValue by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    LaunchedEffect(value) {
        if (inputFieldValue.text != value) {
            inputFieldValue = TextFieldValue(value, TextRange(value.length))
        }
    }
    val showSlashMenu = !isBusy && slashCommands.isNotEmpty() &&
        value.startsWith("/") && !value.contains("\n")
    val filteredCommands = if (showSlashMenu) {
        if (value == "/") slashCommands
        else slashCommands.filter { "/${it.name}".startsWith(value) }
    } else emptyList()

    // Whether the text has exceeded the height of the input box (the expand button only makes sense after scrolling within the box).
    // The hard-coded threshold based on the number of line breaks will make a wrong judgment when a long line is automatically wrapped. Here, the text height is measured based on the actual width of the TextField.
    val textMeasurer = rememberTextMeasurer()
    val inputDensity = LocalDensity.current
    var inputFieldWidthPx by remember { mutableStateOf(0) }
    val inputTextStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = AppFonts.Sans)
    val inputOverflows = remember(value, inputFieldWidthPx, inputDensity, inputTextStyle) {
        val horizontalPaddingPx = with(inputDensity) { INPUT_FIELD_CONTENT_PADDING.toPx() }
        val contentWidthPx = inputFieldWidthPx - (horizontalPaddingPx * 2).toInt()
        val maxTextHeightPx = with(inputDensity) {
            (INPUT_FIELD_MAX_HEIGHT - INPUT_FIELD_VERTICAL_PADDING * 2).toPx()
        }
        contentWidthPx > 0 && value.isNotEmpty() && textMeasurer.measure(
            text = AnnotatedString(value),
            style = inputTextStyle,
            constraints = Constraints(maxWidth = contentWidthPx)
        ).size.height > maxTextHeightPx
    }

    Surface(
        color = Color.Transparent,
        modifier = modifier.fillMaxWidth()
    ) {
        val imeInset = rememberImeBottomInset()
        // Scroll weakening: The content area (slash menu/queue panel/data panel/input box body) fades out to 40% as a whole, and the mask gradient remains opaque.
        val contentAlpha by animateFloatAsState(
            targetValue = if (isScrolling) 0.4f else 1f,
            animationSpec = tween(200),
            label = "inputbar-content-alpha"
        )
        // The gradient end point is fixed within the visible height of the mask: if it follows the entire Box (including the part of imeInset that is stretched by the keyboard),
        // When the keyboard is popped up, the visible area only occupies the front part of the gradient, and the alpha is diluted to almost transparent - it looks like there is no mask.
        val maskGradientEndY = with(LocalDensity.current) { INPUT_BAR_MASK_HEIGHT.toPx() }
        val maskColor = if (isChatDark()) {
            CHAT_PAGE_DARK
        } else if (MaterialTheme.semanticColors.chatChrome != null) {
            MaterialTheme.colorScheme.background
        } else {
            MaterialTheme.colorScheme.surface
        }
        Box(
            modifier = Modifier.fillMaxWidth()
        ) {
            // Semi-transparent gradient mask: covers the input box area + navigation bar (gesture small white bar) area, and is masked when the scrolling content slides in
            // (can be seen but not clearly); the height contains IME inset as the keyboard moves up, and the gradient is completed within INPUT_BAR_MASK_HEIGHT. Below
            // is a solid color. Note that IME padding cannot be added to the outer Box - the child of align(BottomCenter)
            // Aligned inside the padding, the navigation bar area will be missed.
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(INPUT_BAR_MASK_HEIGHT + imeInset)
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                maskColor.copy(alpha = 0f),
                                maskColor.copy(alpha = 0.98f)
                            ),
                            startY = 0f,
                            endY = maskGradientEndY
                        )
                    )
            )
            // The content layer must be aligned to the bottom: the height of the outer Box is supported by a 110dp gradient mask (even when the input box is collapsed),
            // If the bottom is not attached, the input box will be pushed on the top of the mask, leaving about 48dp of blank space at the bottom, and adjusting the bottomGap will not take effect.
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .graphicsLayer { alpha = contentAlpha }
            ) {
            if (filteredCommands.isNotEmpty()) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.lg)
                        .padding(bottom = Spacing.sm),
                    shape = RoundedCornerShape(Radius.lg),
                    color = MaterialTheme.colorScheme.surface,
                    border = androidx.compose.foundation.BorderStroke(
                        1.dp, MaterialTheme.colorScheme.outlineVariant
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.sm, vertical = Spacing.xs)
                    ) {
                        filteredCommands.forEach { command ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(Radius.sm))
                                    .clickable {
                                        onValueChange(
                                            if (command.acceptsArgs) "/${command.name} " else "/${command.name}"
                                        )
                                    }
                                    .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "/${command.name}",
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontFamily = AppFonts.Mono,
                                        fontWeight = FontWeight.Bold
                                    ),
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Spacer(Modifier.width(Spacing.sm))
                                Text(
                                    command.description,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = AppFonts.Sans),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (command.kind == SlashCommandKind.SKILL) {
                                    Spacer(Modifier.width(Spacing.sm))
                                    Text(
                                        stringResource(R.string.settings_skills),
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = AppFonts.Interface),
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (queuedRequests.isNotEmpty()) {
                Box(modifier = Modifier.padding(horizontal = Spacing.lg)) {
                    QueuedRequestPanel(
                        queuedRequests = queuedRequests,
                        sessionId = sessionId,
                        forceCollapse = forceCollapseDashboard,
                        onRemoveQueued = onRemoveQueued,
                        onMoveQueued = onMoveQueued,
                        onEditQueued = onEditQueued,
                        onInterjectQueued = onInterjectQueued
                    )
                }
            }

            if (todoItems.isNotEmpty()) {
                TodoDashboardBar(
                    items = todoItems,
                    sessionId = sessionId,
                    forceCollapse = forceCollapseDashboard,
                    onExpandedChange = onTodoExpandedChange,
                    modifier = Modifier.padding(horizontal = Spacing.lg)
                )
            }

            if (activeProvider != null && activeProvider.dashboardScriptPath.isNotBlank()) {
                ProviderDashboardBar(
                    provider = activeProvider,
                    state = dashboardState,
                    onRefresh = onRefreshDashboard,
                    onRefreshByButton = onRefreshDashboardByButton,
                    onExpandedChange = onDashboardExpandedChange,
                    forceCollapse = forceCollapseDashboard,
                    modifier = Modifier.padding(horizontal = Spacing.lg)
                )
            }

            var inputFocused by remember { mutableStateOf(false) }
            var barWidthPx by remember { mutableStateOf(0) }
            val keyboardOpen = WindowInsets.ime.getBottom(inputDensity) >
                WindowInsets.navigationBars.getBottom(inputDensity) ||
                (Build.VERSION.SDK_INT < 30 && inputFocused)
            // Measured against the collapsed width only, so the state can't flip back and forth.
            val needsRoom = remember(value, barWidthPx, inputDensity, inputTextStyle) {
                val room = barWidthPx - with(inputDensity) {
                    ((INPUT_BAR_MARGIN_COLLAPSED + INPUT_BAR_INSET + INPUT_BAR_SLOT +
                        INPUT_FIELD_CONTENT_PADDING) * 2).roundToPx()
                }
                value.contains('\n') || (room > 0 && value.isNotEmpty() && textMeasurer.measure(
                    text = AnnotatedString(value),
                    style = inputTextStyle,
                    constraints = Constraints(maxWidth = room)
                ).lineCount > 1)
            }
            val expanded = forceExpanded || keyboardOpen || needsRoom || pendingAttachments.isNotEmpty()
            val expand by animateFloatAsState(
                targetValue = if (expanded) 1f else 0f,
                animationSpec = tween(250),
                label = "inputbar-expand"
            )

            val navInset = with(inputDensity) {
                WindowInsets.navigationBars.getBottom(inputDensity).toDp()
            }
            // 0 = keyboard closed, 1 = keyboard up; continuous so the bar never jumps.
            val keyboardLift = ((imeInset - navInset) / 48.dp).coerceIn(0f, 1f)
            // tappableElement is non-zero only with 3-button navigation: keep the bar above the buttons there.
            val threeButtonNav = WindowInsets.tappableElement.getBottom(inputDensity) > 0
            // During gesture navigation, navigationBars will also report the bottom gesture bar height (usually 20~24dp).
            // Previously, it was only 28dp calculated from the bottom of the screen. After deducting the gesture bar, the input box is actually only a few dp higher, and it still looks like it is close to the bottom.
            // Instead, add a fixed spacing above the height of the safe area (navigation bar); when navigationBars is 0, it degenerates to 28dp from the bottom edge of the screen.
            val idleBottomGap = if (threeButtonNav) {
                navInset + Spacing.sm
            } else {
                navInset + INPUT_BAR_IDLE_GAP
            }
            val openBottomGap = imeInset + INPUT_BAR_INSET
            val bottomGap = idleBottomGap + (openBottomGap - idleBottomGap) * keyboardLift

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .onSizeChanged { barWidthPx = it.width }
                    .padding(horizontal = lerp(INPUT_BAR_MARGIN_COLLAPSED, INPUT_BAR_MARGIN_EXPANDED, expand))
                    .padding(bottom = bottomGap)
                    .onGloballyPositioned { onBarTopInWindowPx(it.positionInWindow().y.toInt()) },
                shape = RoundedCornerShape(lerp(28.dp, Radius.xxl, expand)),
                color = if (isChatDark()) Color(0xFF20201F) else chatChromeColor(),
                border = BorderStroke(1.dp, if (isChatDark()) Color(0xFF313131) else chatFloatingBorderColor()),
                tonalElevation = 0.dp,
                shadowElevation = 0.dp
            ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(INPUT_BAR_INSET)
            ) {
                PendingAttachmentPreviewList(
                    attachments = pendingAttachments,
                    onRemoveAttachment = onRemoveAttachment
                )

                Box(modifier = Modifier.fillMaxWidth()) {
                    if (selectionMode) {
                        // Onboarding choice question: chips take the place of the field, the send
                        // button below stays exactly where it always is.
                        selectionSlot?.invoke()
                    } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                start = INPUT_BAR_SLOT * (1f - expand),
                                end = INPUT_BAR_SLOT * (1f - expand),
                                bottom = INPUT_BAR_SLOT * expand
                            ),
                        verticalAlignment = Alignment.Top
                    ) {
                        BasicTextField(
                            value = inputFieldValue,
                            onValueChange = { new ->
                                inputFieldValue = new
                                onValueChange(new.text)
                            },
                            modifier = Modifier
                                .weight(1f)
                                .animateContentSize(animationSpec = tween(180))
                                .heightIn(min = INPUT_FIELD_MIN_HEIGHT, max = INPUT_FIELD_MAX_HEIGHT)
                                .onSizeChanged { inputFieldWidthPx = it.width }
                                .onFocusChanged { inputFocused = it.isFocused },
                            textStyle = inputTextStyle.copy(color = MaterialTheme.colorScheme.onSurface),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = if (enterToSend) {
                                KeyboardOptions(imeAction = ImeAction.Send)
                            } else {
                                KeyboardOptions(imeAction = ImeAction.Default)
                            },
                            keyboardActions = if (enterToSend) {
                                KeyboardActions(onSend = { onSend() })
                            } else {
                                KeyboardActions.Default
                            },
                            decorationBox = { innerField ->
                                Box(
                                    modifier = Modifier.padding(
                                        horizontal = INPUT_FIELD_CONTENT_PADDING,
                                        vertical = INPUT_FIELD_VERTICAL_PADDING
                                    ),
                                    contentAlignment = Alignment.CenterStart
                                ) {
                                    if (inputFieldValue.text.isEmpty()) {
                                        Text(
                                            placeholder ?: stringResource(
                                                if (isBusy) R.string.chat_queue_hint else R.string.chat_input_placeholder
                                            ),
                                            style = inputTextStyle.copy(fontStyle = FontStyle.Italic),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    innerField()
                                }
                            }
                        )

                        if (inputOverflows) {
                            IconButton(
                                onClick = { showFullScreenInput = true },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    FeatherIcons.Maximize,
                                    contentDescription = stringResource(R.string.chat_input_expand),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                    }

                    // Tools unfold once onboarding is done: plus, model and reasoning slide in together.
                    val toolsReveal by animateFloatAsState(
                        targetValue = if (toolsVisible) 1f else 0f,
                        animationSpec = tween(220),
                        label = "composer-tools-reveal"
                    )
                    val toolsFraction = if (selectionMode) 0f else toolsReveal
                    // Model and reasoning stay folded away while the bar is collapsed: they only slide in
                    // with the expanded (focused/keyboard/multi-line) bar, as before.
                    val modelToolsFraction = toolsFraction * expand

                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(INPUT_BAR_SLOT),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .width(INPUT_BAR_SLOT * toolsFraction)
                                .height(INPUT_BAR_SLOT),
                            contentAlignment = Alignment.Center
                        ) {
                            // Stays composed while hidden so the plus menu keeps its anchor.
                            RevealSlot(toolsFraction) {
                                PlusButton(onClick = { showPlusMenu = true })
                            }
                            if (showPlusMenu) {
                                ChatPlusMenu(
                                    workspaceViewModel = workspaceViewModel,
                                    currentMode = currentMode,
                                    canUploadFiles = canUploadFiles && !isBusy,
                                    canUploadImages = canUploadImages && !isBusy,
                                    onTakePhoto = onTakePhoto,
                                    onUploadImage = onUploadImage,
                                    onUploadFile = onUploadFile,
                                    onOpenWorkspace = { showWorkspacePicker = true },
                                    onSelectMode = onToggleMode,
                                    onDismiss = { showPlusMenu = false }
                                )
                            }
                        }

                        // Stays composed while hidden, so an open model sheet isn't torn down.
                        RevealSlot(modelToolsFraction) {
                            ModelIconButton(
                                provider = activeProvider,
                                providers = providers,
                                modelMetadata = modelMetadata,
                                onSelectModel = onSelectModel,
                                forceOpenSheet = forceOpenModelSheet,
                                onSelectSuccessInOnboarding = onSelectModelInOnboarding,
                                onSheetDismiss = onModelSheetDismiss,
                                modifier = Modifier.onboardingTarget(OnboardingStep.OPEN_MODEL_PICKER)
                            )
                        }
                        Spacer(Modifier.weight(1f))

                        // When the metadata is not hit (such as the transfer station changes the model name), all gears will be returned to the user's choice:
                        // This type of model may force inference to be turned on, and hiding the button will make it impossible to adjust the gear.
                        val availableEfforts = remember(activeProvider, modelMetadata) {
                            activeProvider?.let { provider ->
                                modelMetadata[modelMetadataKey(provider.id, provider.effectiveModel)]?.reasoningEffortOptions
                                    ?.let { ReasoningEffort.fromValues(it) }
                            }.orEmpty().ifEmpty { ReasoningEffort.entries }
                        }
                        RevealSlot(modelToolsFraction) {
                            ReasoningEffortSelector(
                                effort = reasoningEffort,
                                availableEfforts = availableEfforts,
                                onChange = onReasoningEffortChange,
                                enabled = !isBusy,
                                modifier = Modifier.background(chatButtonFillColor(), CircleShape)
                            )
                        }
                        SendButton(canSend = canSend, hasContent = hasContent, isBusy = isBusy, tokenProgress = tokenProgress, tokenEstimated = tokenEstimated, onSend = onSend, onStop = onStop)
                    }
                }
            }
            }
        }
        }
    }

    if (workspaceViewModel != null) {
        WorkspaceMenuHost(
            viewModel = workspaceViewModel,
            showPicker = showWorkspacePicker,
            onDismissPicker = { showWorkspacePicker = false },
            hasRunningSessions = hasRunningSessions,
            onSwitchConfirmed = onSwitchWorkspaceConfirmed,
            onCreateProject = onCreateProject
        )
    }

    if (showFullScreenInput) {
        FullScreenInputDialog(
            value = value,
            onValueChange = onValueChange,
            placeholder = stringResource(if (isBusy) R.string.chat_queue_hint else R.string.chat_input_placeholder),
            onDismiss = { showFullScreenInput = false }
        )
    }
}

/**
 * Full-screen input box: The bottom input box is cut off by the upper limit of height and when scrolling in the box, click "Expand" in the upper right corner to enter here.
 * Use the entire screen to edit the same draft (the content is written back in real time, and the latest text is in the input box after it is closed).
 */
@Composable
private fun FullScreenInputDialog(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            // If not set, the dialog window will be WRAP_CONTENT and the content will not fill the screen.
            usePlatformDefaultWidth = false,
            // If not set, the content will be squeezed into the safe area by the system bar inset, and the background color will be disconnected at the status bar, revealing the chat interface behind it.
            decorFitsSystemWindows = false
        )
    ) {
        // dialog has its own window: the system bar icon color must be set according to the current theme alone, otherwise the status bar icon in the light theme will not be visible when pressed against the light background.
        val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        val lightBackground = MaterialTheme.colorScheme.background.luminance() > 0.5f
        SideEffect {
            dialogWindow?.let { window ->
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = lightBackground
                    isAppearanceLightNavigationBars = lightBackground
                }
            }
        }

        val imeInset = rememberImeBottomInset()
        val focusRequester = remember { FocusRequester() }
        // When opened, it is focused and the keyboard does not stop, so you can continue writing.
        LaunchedEffect(Unit) { focusRequester.requestFocus() }

        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .padding(bottom = imeInset)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.md, vertical = Spacing.xs),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.chat_input_fullscreen_title),
                        style = MaterialTheme.typography.titleMedium.copy(fontFamily = AppFonts.Serif),
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(
                            FeatherIcons.Minimize,
                            contentDescription = stringResource(R.string.common_collapse_action),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                TextField(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .focusRequester(focusRequester),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = AppFonts.Sans),
                    placeholder = {
                        Text(
                            placeholder,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontStyle = FontStyle.Italic
                        )
                    },
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        disabledContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent
                    )
                )
            }
        }
    }
}

/** Shrinks and fades its button away without removing it from composition. */
@Composable
private fun RevealSlot(fraction: Float, content: @Composable BoxScope.() -> Unit) {
    Box(
        modifier = Modifier
            .width(INPUT_BAR_TOGGLE_SLOT * fraction)
            .height(INPUT_BAR_SLOT)
            .graphicsLayer {
                alpha = fraction
                clip = true
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier.requiredWidth(INPUT_BAR_TOGGLE_SLOT),
            contentAlignment = Alignment.Center,
            content = content
        )
    }
}

@Composable
internal fun UploadIconButton(
    enabled: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    onClick: () -> Unit
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(36.dp)
    ) {
        Icon(
            icon,
            contentDescription = contentDescription,
            tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f),
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
internal fun SendButton(
    canSend: Boolean,
    hasContent: Boolean,
    isBusy: Boolean,
    tokenProgress: Float,
    tokenEstimated: Boolean,
    onSend: () -> Unit,
    onStop: () -> Unit
) {
    // AI is working: when the input box is empty, the stop button is displayed; if there is content, the orange send button is displayed (messages are queued for sending); when idle, press the regular send button
    val showStop = isBusy && !hasContent
    val clickable = showStop || canSend
    val targetColor = when {
        showStop -> MaterialTheme.colorScheme.error
        isBusy -> Brand.Orange
        canSend -> MaterialTheme.semanticColors.sendButton ?: MaterialTheme.semanticColors.success
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    // The foreground color is relative to the button background color rather than the theme: the bright green background under the dark theme will not be visible clearly when using the theme onSurface (near white).
    val iconTint = when {
        !clickable -> MaterialTheme.colorScheme.onSurfaceVariant
        targetColor.luminance() > 0.5f -> Color(0xFF1C1C1E)
        else -> Color.White
    }
    val buttonColor by animateColorAsState(targetColor, tween(220), label = "send-color")
    val tint by animateColorAsState(iconTint, tween(220), label = "send-tint")
    val buttonScale by animateFloatAsState(
        targetValue = if (clickable) 1f else 0.86f,
        animationSpec = spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMediumLow),
        label = "send-scale"
    )
    val arcColor = buttonColor.copy(alpha = 0.85f)
    val clampedProgress = tokenProgress.coerceIn(0f, 1f)
    Box(
        modifier = Modifier
            .size(44.dp),
        contentAlignment = Alignment.Center
    ) {
        if (clampedProgress > 0f) {
            val usageLabel = stringResource(
                if (tokenEstimated) R.string.chat_context_usage_estimated else R.string.chat_context_usage,
                (clampedProgress * 100).toInt()
            )
            Canvas(
                modifier = Modifier
                    .size(44.dp)
                    // The amount of context is expressed only by this arc, which adds a percentage to the screen reading.
                    .semantics { contentDescription = usageLabel }
            ) {
                val stroke = 3.dp.toPx()
                val arcSize = size.minDimension - stroke
                val topLeft = androidx.compose.ui.geometry.Offset(stroke / 2f, stroke / 2f)
                drawArc(
                    color = arcColor,
                    startAngle = -90f,
                    sweepAngle = 360f * clampedProgress,
                    useCenter = false,
                    topLeft = topLeft,
                    size = androidx.compose.ui.geometry.Size(arcSize, arcSize),
                    style = Stroke(width = stroke, cap = StrokeCap.Round)
                )
            }
        }
        Box(
            modifier = Modifier
                .size(36.dp)
                .graphicsLayer {
                    scaleX = buttonScale
                    scaleY = buttonScale
                }
                .clip(CircleShape)
                .background(buttonColor)
                .clickable(enabled = clickable, onClick = if (showStop) onStop else onSend),
            contentAlignment = Alignment.Center
        ) {
            AnimatedContent(
                targetState = showStop,
                transitionSpec = {
                    (scaleIn(tween(180)) + fadeIn(tween(180))) togetherWith
                        (scaleOut(tween(120)) + fadeOut(tween(120)))
                },
                label = "send-icon"
            ) { stop ->
                Icon(
                    if (stop) FeatherIcons.Square else FeatherIcons.ArrowUp,
                    contentDescription = stringResource(if (stop) R.string.chat_stop else R.string.chat_send),
                    tint = tint,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
internal fun ToolPermissionPanel(
    request: PendingToolPermission,
    onChoice: (PermissionChoice) -> Unit,
    modifier: Modifier = Modifier,
    sessionTitle: String = "",
    forceCollapse: Boolean = false,
    isScrolling: Boolean = false
) {
    var expanded by remember { mutableStateOf(true) }
    // When the balance panel is expanded, this panel is collapsed in the same frame to avoid overlapping.
    val effectiveExpanded = expanded && !forceCollapse

    // Scroll weakening: When the user slides the list up and down, the floating authorization pop-up window will be faded to 40% to avoid blocking the user from viewing the messages behind it; it will be restored smoothly after stopping sliding.
    val panelAlpha by animateFloatAsState(
        targetValue = if (isScrolling) 0.4f else 1f,
        animationSpec = tween(durationMillis = 200),
        label = "permission-panel-alpha"
    )

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.lg, vertical = Spacing.xs)
            .graphicsLayer { alpha = panelAlpha },
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(Radius.md),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Column(modifier = Modifier.padding(Spacing.md)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(Radius.sm))
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = FeatherIcons.Shield,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(15.dp)
                    )
                }
                Spacer(Modifier.width(Spacing.sm))
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
                    ) {
                        Text(
                            text = request.title,
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontFamily = AppFonts.Serif,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f)
                        ) {
                            Text(
                                text = request.toolName,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = AppFonts.Mono),
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    if (sessionTitle.isNotBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = stringResource(R.string.chat_perm_session_label, sessionTitle),
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = AppFonts.Interface),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                IconButton(
                    onClick = { expanded = !expanded },
                    modifier = Modifier.size(28.dp)
                ) {
                    ExpandableChevronIcon(
                        expanded = effectiveExpanded,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        size = 18.dp
                    )
                }
            }

            AnimatedVisibility(
                visible = effectiveExpanded,
                enter = fadeIn(tween(180)) + expandVertically(tween(220)),
                exit = fadeOut(tween(140)) + shrinkVertically(tween(180))
            ) {
                Column {
                    Spacer(Modifier.height(Spacing.sm))
                    // High-risk reminder of the AI command reviewer ("autonomous execution" gear review rejected/uncertain transfer to manual time): eye-catching top display
                    if (!request.reviewNote.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(Radius.sm),
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xs),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = FeatherIcons.AlertTriangle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(Modifier.width(Spacing.xs))
                                Text(
                                    text = stringResource(R.string.chat_perm_review_note, request.reviewNote.orEmpty()),
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = AppFonts.Sans),
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                        Spacer(Modifier.height(Spacing.xs))
                    }
                    Surface(
                        shape = RoundedCornerShape(Radius.sm),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        border = androidx.compose.foundation.BorderStroke(
                            0.5.dp,
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        SelectionContainer {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = Spacing.sm, vertical = Spacing.xs)
                                    .heightIn(max = 160.dp)
                                    .verticalScroll(rememberScrollState())
                            ) {
                                Text(
                                    text = request.summary,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = AppFonts.Sans),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                if (request.details.isNotBlank()) {
                                    Spacer(Modifier.height(Spacing.xs))
                                    Text(
                                        text = request.details,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = AppFonts.MonoCode
                                        ),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }

                    val canRemember = request.rememberablePatterns.isNotEmpty()
                    val rememberLabel = when {
                        !canRemember -> request.rememberDisabledReason ?: stringResource(R.string.chat_perm_single_use_desc)
                        request.rememberablePatterns == listOf("*") -> stringResource(R.string.chat_perm_always_tool_desc)
                        else -> stringResource(R.string.chat_perm_always_prefix) + request.rememberablePatterns.joinToString(", ")
                    }
                    Spacer(Modifier.height(Spacing.xs))
                    Text(
                        text = rememberLabel,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = AppFonts.Interface),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Spacer(Modifier.height(Spacing.sm))
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        AgentActionButton(
                            text = stringResource(R.string.chat_perm_deny),
                            onClick = { onChoice(PermissionChoice.REJECT) },
                            modifier = Modifier.weight(1f),
                            tone = AgentActionTone.Danger
                        )
                        AgentActionButton(
                            text = stringResource(R.string.chat_perm_always_allow),
                            onClick = { onChoice(PermissionChoice.ALWAYS) },
                            modifier = Modifier.weight(1f),
                            enabled = canRemember,
                            tone = AgentActionTone.Neutral
                        )
                        AgentActionButton(
                            text = stringResource(R.string.common_allow),
                            onClick = { onChoice(PermissionChoice.ONCE) },
                            modifier = Modifier.weight(1f),
                            tone = AgentActionTone.Success
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun StatusBanner(state: AgentUIState) {
    // During the exit animation, the state is no longer Error, when will go and else will render empty content, and the banner will fade out and disappear instantly;
    // Use the last error text to wrap up the entire exit.
    val lastError = rememberLastNonNull((state as? AgentUIState.Error)?.message)
    AnimatedVisibility(
        visible = state is AgentUIState.Error,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically()
    ) {
        lastError?.let { ErrorBubble(message = it) }
    }
}

/**
 * Failure error bubble: style alignment ToolPermissionPanel / AskUserQuestionPanel (inline panel, same width as the input box and leaving space on both sides).
 * By default, it is collapsed into a one-line title (request failed). Click to expand the complete error details; the upper right corner can be copied with one click.
 */
@Composable
private fun ErrorBubble(message: String) {
    var expanded by remember(message) { mutableStateOf(false) }
    var copied by remember(message) { mutableStateOf(false) }
    val clipboard = LocalClipboard.current
    val copyScope = rememberCoroutineScope()
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.lg, vertical = Spacing.xs),
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(Radius.md),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.padding(Spacing.md)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(Radius.sm))
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    FeatherIcons.AlertCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(Spacing.sm))
                Text(
                    text = stringResource(R.string.chat_error_title),
                    style = MaterialTheme.typography.labelLarge.copy(fontFamily = AppFonts.Interface),
                    color = MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = {
                    copyScope.launch {
                        clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("error", message)))
                        copied = true
                    }
                }) {
                    Icon(
                        if (copied) FeatherIcons.Check else FeatherIcons.Copy,
                        contentDescription = if (copied) stringResource(R.string.chat_copied) else stringResource(R.string.chat_copy),
                        tint = if (copied) MaterialTheme.colorScheme.primary else Brand.IconGray,
                        modifier = Modifier.size(16.dp)
                    )
                }
                ExpandableChevronIcon(
                    expanded = expanded,
                    contentDescription = if (expanded) stringResource(R.string.common_collapse) else stringResource(R.string.common_expand),
                    tint = Brand.IconGray,
                    size = 18.dp
                )
            }
            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn(tween(180)) + expandVertically(tween(220)),
                exit = fadeOut(tween(140)) + shrinkVertically(tween(180))
            ) {
                Column {
                    Spacer(Modifier.height(Spacing.sm))
                    SelectionContainer {
                        Column(
                            modifier = Modifier
                                .heightIn(max = 160.dp)
                                .verticalScroll(rememberScrollState())
                        ) {
                            Text(
                                text = message,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = AppFonts.Sans),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Plan review panel: Pops up when AI switches back to BUILD from PLAN mode, displaying a summary of the plan for user approval or continued feedback.
 * Style is consistent with ToolPermissionPanel / AskUserQuestionPanel.
 */
@Composable
internal fun PlanApprovalPanel(
    state: PlanApprovalRequest,
    onApprove: () -> Unit,
    onRefine: () -> Unit,
    forceCollapse: Boolean = false
) {
    var expanded by remember { mutableStateOf(true) }
    // When the balance panel is expanded, this panel is collapsed in the same frame to avoid overlapping the input box.
    val effectiveExpanded = expanded && !forceCollapse

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.lg, vertical = Spacing.xs),
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(Radius.md),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.padding(Spacing.md)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(Radius.sm))
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.tertiary)
                )
                Spacer(Modifier.width(Spacing.sm))
                Text(
                    text = stringResource(R.string.chat_plan_completed),
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFamily = AppFonts.Serif,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                ExpandableChevronIcon(
                    expanded = effectiveExpanded,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    size = 18.dp
                )
            }

            AnimatedVisibility(
                visible = effectiveExpanded,
                enter = fadeIn(tween(180)) + expandVertically(tween(220)),
                exit = fadeOut(tween(140)) + shrinkVertically(tween(180))
            ) {
                Column {
                    if (state.reason.isNotBlank()) {
                        Spacer(Modifier.height(Spacing.xs))
                        SelectionContainer {
                            Column(
                                modifier = Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState())
                            ) {
                                Text(
                                    text = state.reason,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = AppFonts.Sans),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(Spacing.md))
                    Text(
                        text = stringResource(R.string.chat_plan_approval_hint),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = AppFonts.Sans),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(Spacing.sm))
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        AgentActionButton(
                            text = stringResource(R.string.chat_continue_feedback),
                            onClick = onRefine,
                            modifier = Modifier.weight(1f),
                            tone = AgentActionTone.Neutral
                        )
                        AgentActionButton(
                            text = stringResource(R.string.chat_approve_and_implement),
                            onClick = onApprove,
                            modifier = Modifier.weight(1f),
                            tone = AgentActionTone.Success
                        )
                    }
                }
            }
        }
    }
}