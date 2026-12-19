package vyme.ai.agent.feature.agent.presentation.component

import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import compose.icons.feathericons.Edit
import compose.icons.feathericons.MoreVertical
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import vyme.ai.agent.R
import vyme.ai.agent.core.theme.AppFonts
import vyme.ai.agent.core.theme.Radius
import vyme.ai.agent.core.theme.Spacing
import vyme.ai.agent.core.theme.chatChromeColor
import vyme.ai.agent.feature.agent.domain.model.AgentMode
import vyme.ai.agent.feature.onboarding.domain.OnboardingStep
import vyme.ai.agent.feature.onboarding.presentation.onboardingTarget
import vyme.ai.agent.core.ui.ToolGridIcon
import vyme.ai.agent.core.ui.mascot.VymeMascot
import vyme.ai.agent.feature.settings.presentation.component.ModelLogoIcon
import compose.icons.FeatherIcons
import compose.icons.feathericons.Menu
import compose.icons.feathericons.Plus

/** Header content height excluding the status bar: one title line, one model line, 48dp icons. */
internal const val CHAT_HEADER_HEIGHT_DP = 56

internal val CHAT_TOP_BAR_DARK = Color(0xFF0B0B0B)
internal val CHAT_PAGE_DARK = Color(0xFF151515)

@Composable
internal fun isChatDark(): Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f

@Composable
internal fun chatPageColor(): Color =
    if (isChatDark()) CHAT_PAGE_DARK else MaterialTheme.colorScheme.background

/** Extra height in remote mode for the connection status + token stats row. */
internal const val CHAT_HEADER_CONNECTION_ROW_DP = 28

/** Collapsed todo bar reserve under the header: ~40dp summary + 8dp gap. */
internal const val CHAT_TODO_BAR_RESERVE_DP = 48

/**
 * Floating top bar over the chat list: no bar chrome, just icons on the page
 * colour with a soft fade underneath so messages dissolve beneath it. It does not
 * consume layout height: the caller overlays it with Box.align(TopCenter) and the
 * message list reserves first-screen space via contentPadding.
 *
 * Height is fixed at [CHAT_HEADER_HEIGHT_DP] (plus [CHAT_HEADER_CONNECTION_ROW_DP]
 * in remote mode). Status-bar inset is handled by statusBarsPadding.
 */
private val CHAT_HEADER_FADE = 28.dp

@Composable
internal fun ChatHeader(
    sessionTitle: String,
    /** Session the title belongs to: the title types again only after a session switch. */
    titleSessionKey: Any? = null,
    /** Changes only when the AI writes the final title; only then the title types. */
    titleRewriteToken: Any? = null,
    modelName: String?,
    inputTokens: Int,
    outputTokens: Int,
    onOpenDrawer: () -> Unit,
    onNewChat: () -> Unit,
    onOpenTools: () -> Unit = {},
    currentMode: AgentMode,
    onToggleMode: (AgentMode) -> Unit,
    connectionState: vyme.ai.agent.feature.agent.domain.container.ConnectionState? = null,
    showMenuButton: Boolean = true,
    toolsActive: Boolean = false,
    /** Popup content hosted next to the tools button so it anchors under it. */
    toolsMenu: @Composable () -> Unit = {},
    modifier: Modifier = Modifier,
    @Suppress("UNUSED_PARAMETER")
    glassBackdrop: com.styropyr0.prismal.sources.PrismalGlassLayer? = null,
    @Suppress("UNUSED_PARAMETER")
    glassLuminance: () -> Float = { 0.5f },
    @Suppress("UNUSED_PARAMETER")
    glassContentColor: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified
) {
    val titleColor = MaterialTheme.colorScheme.onBackground
    val headerHeight = (CHAT_HEADER_HEIGHT_DP + if (connectionState != null) CHAT_HEADER_CONNECTION_ROW_DP else 0).dp
    val pageColor = chatPageColor()

    val headerContent: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit = {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(CHAT_HEADER_HEIGHT_DP.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Hide the hamburger on large screens: the sidebar is already visible.
                if (showMenuButton) {
                    IconButton(
                        onClick = onOpenDrawer,
                        modifier = Modifier.onboardingTarget(OnboardingStep.OPEN_SIDEBAR)
                    ) {
                        Icon(
                            LightMenu,
                            contentDescription = stringResource(R.string.chat_open_sidebar),
                            tint = titleColor
                        )
                    }
                }
                TypingText(
                    text = sessionTitle,
                    sessionKey = titleSessionKey,
                    rewriteToken = titleRewriteToken,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontFamily = AppFonts.Serif,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = titleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = if (showMenuButton) Spacing.sm else Spacing.lg, end = Spacing.sm)
                )
                IconButton(onClick = onNewChat) {
                    Icon(
                        LightCompose,
                        contentDescription = stringResource(R.string.chat_new_session),
                        tint = titleColor
                    )
                }
                Box {
                    IconButton(onClick = onOpenTools) {
                        Icon(
                            LightMore,
                            contentDescription = stringResource(R.string.chat_open_tools),
                            tint = if (toolsActive) MaterialTheme.colorScheme.primary else titleColor
                        )
                    }
                    toolsMenu()
                }
            }
            // Remote mode only: connection status + token stats.
            if (connectionState != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(CHAT_HEADER_CONNECTION_ROW_DP.dp)
                        .padding(horizontal = Spacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    ConnectionIndicator(state = connectionState)
                    TokenStats(
                        inputTokens = inputTokens,
                        outputTokens = outputTokens
                    )
                }
            }
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(pageColor)
                .statusBarsPadding()
                .height(headerHeight),
            content = headerContent
        )
        // Soft fade: messages scrolling up dissolve under the header.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(CHAT_HEADER_FADE)
                .background(
                    androidx.compose.ui.graphics.Brush.verticalGradient(
                        0f to pageColor,
                        0.4f to pageColor.copy(alpha = 0.8f),
                        1f to pageColor.copy(alpha = 0f)
                    )
                )
        )
    }
}

@Composable
private fun ConnectionIndicator(
    state: vyme.ai.agent.feature.agent.domain.container.ConnectionState
) {
    val (dotColor, text) = when (state) {
        vyme.ai.agent.feature.agent.domain.container.ConnectionState.CONNECTED ->
            MaterialTheme.colorScheme.primary to stringResource(R.string.chat_ssh_connected)
        vyme.ai.agent.feature.agent.domain.container.ConnectionState.CONNECTING ->
            MaterialTheme.colorScheme.tertiary to stringResource(R.string.chat_ssh_connecting)
        vyme.ai.agent.feature.agent.domain.container.ConnectionState.FAILED ->
            MaterialTheme.colorScheme.error to stringResource(R.string.chat_ssh_failed)
        vyme.ai.agent.feature.agent.domain.container.ConnectionState.DISCONNECTED ->
            MaterialTheme.colorScheme.outline to stringResource(R.string.chat_ssh_disconnected)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = AppFonts.Interface),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun TokenStats(inputTokens: Int, outputTokens: Int) {
    val inStr = formatTokenCount(inputTokens.toLong())
    val outStr = formatTokenCount(outputTokens.toLong())
    Text(
        text = "↑$inStr ↓$outStr",
        style = MaterialTheme.typography.bodySmall.copy(fontFamily = AppFonts.Mono),
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
internal fun RemoteConnectingPlaceholder(
    state: vyme.ai.agent.feature.agent.domain.container.ConnectionState
) {
    val text = when (state) {
        vyme.ai.agent.feature.agent.domain.container.ConnectionState.CONNECTING -> stringResource(R.string.chat_connecting_remote)
        vyme.ai.agent.feature.agent.domain.container.ConnectionState.FAILED -> stringResource(R.string.chat_remote_connect_failed)
        vyme.ai.agent.feature.agent.domain.container.ConnectionState.DISCONNECTED -> stringResource(R.string.chat_no_remote_connection)
        vyme.ai.agent.feature.agent.domain.container.ConnectionState.CONNECTED -> ""
    }
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            if (state == vyme.ai.agent.feature.agent.domain.container.ConnectionState.CONNECTING) {
                CircularProgressIndicator(
                    modifier = Modifier.size(28.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * Empty conversation state: the animated mascot centred on the stage, with a short bold
 * line under it. The group sits above the input bar so the composition feels centred.
 */
@Composable
internal fun WelcomeState(bottomReserve: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = Spacing.xl),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
            modifier = Modifier.offset(y = -(bottomReserve / 2))
        ) {
            VymeMascot(modifier = Modifier.size(148.dp))
            Text(
                text = stringResource(R.string.chat_welcome_tagline),
                style = MaterialTheme.typography.titleLarge.copy(
                    fontFamily = AppFonts.Display,
                    fontWeight = FontWeight.Bold,
                    fontSize = 21.sp,
                    letterSpacing = 0.4.sp
                ),
                color = MaterialTheme.colorScheme.onBackground
            )
        }
    }
}