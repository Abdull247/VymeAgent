package vyme.ai.agent.feature.agent.presentation.component

import vyme.ai.agent.feature.agent.domain.model.AppMode
import vyme.ai.agent.feature.agent.domain.model.ChatModeLimits
import androidx.compose.ui.res.painterResource
import androidx.compose.animation.togetherWith
import android.content.ClipData
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.animation.Crossfade
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import vyme.ai.agent.R
import vyme.ai.agent.core.theme.Spacing
import vyme.ai.agent.core.ui.ImageViewerHost
import vyme.ai.agent.core.ui.LocalImageViewer
import vyme.ai.agent.core.ui.readableContentMaxWidth
import vyme.ai.agent.core.ui.rememberImageViewerState
import vyme.ai.agent.core.ui.rememberViewerDecodeSpec
import vyme.ai.agent.feature.agent.domain.tool.question.UserQuestionAnswer
import vyme.ai.agent.feature.agent.presentation.AgentUIMessage
import vyme.ai.agent.feature.agent.presentation.AgentUIState
import vyme.ai.agent.feature.agent.presentation.AIAgentViewModel
import vyme.ai.agent.feature.agent.presentation.MessageRole
import vyme.ai.agent.feature.agent.presentation.PersonalProfileViewModel
import vyme.ai.agent.feature.agent.presentation.QueuedRequest
import vyme.ai.agent.feature.agent.domain.memory.personal.OnboardingAnswerStyle
import vyme.ai.agent.feature.agent.domain.memory.personal.PersonalOnboardingState
import vyme.ai.agent.feature.agent.presentation.hasVisibleContent
import vyme.ai.agent.feature.onboarding.domain.OnboardingStep
import vyme.ai.agent.feature.onboarding.presentation.onboardingTarget
import vyme.ai.agent.feature.settings.data.repository.TodoDisplayPosition
import vyme.ai.agent.core.ui.glassBackdrop
import vyme.ai.agent.core.ui.rememberChatGlassLayer
import vyme.ai.agent.core.ui.rememberGlassLuminance
import vyme.ai.agent.feature.settings.presentation.SettingsViewModel
import vyme.ai.agent.feature.settings.domain.model.DashboardContext
import vyme.ai.agent.feature.settings.domain.model.ProviderDashboardState
import vyme.ai.agent.feature.settings.domain.model.modelMetadataKey
import vyme.ai.agent.feature.workspace.domain.WorkspacePathMapper
import vyme.ai.agent.feature.workspace.domain.project.ProjectKindDetector
import vyme.ai.agent.feature.workspace.presentation.WorkspaceViewModel
import compose.icons.FeatherIcons
import compose.icons.feathericons.ArrowDown
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext


/**
 * Three states of streaming tail, used for [when] branch distribution.
 *
 * Earlier used [androidx.compose.animation.Crossfade] to do fade in, but Crossfade by targetState
 * Cache content sub-combination - targetState remains unchanged during streaming, and content will not be re-called when the text grows.
 * As a result, [StreamingBubble] cannot receive subsequent text and stops at the first sentence. Therefore, use enumeration + direct [when] distribution.
 */
private enum class TailKind { THINKING, STREAMING, COMPACTING, RETRYING, KEY_SWITCHED, NONE }

/** The distance between the floating layer (banner/panel/input box) and the last message. */
private val FLOATING_LAYER_GAP_DP = 8.dp

/** Tolerance for driver calibration at the bottom of the content (px): When the bottom of the content exceeds the safe zone and exceeds this value, it will be calibrated downward to avoid sub-pixel jitter. */
private const val AUTO_SCROLL_TOLERANCE_PX = 2

/** Duration for AI to continue calibrating frame by frame after finishing work (ms): md asynchronous analysis may still change the height, and cannot stop as soon as it stops. */
private const val CALIBRATE_TAIL_MS = 1_200L

/** Scroll to bottom button Diameter (dp). */
private const val SCROLL_TO_BOTTOM_BTN_SIZE = 34
private const val FAST_SCROLL_LINGER_MS = 1800L

/** Staggering interval (ms) and total upper limit for the entry of consecutive new messages: When inserting many cards at one time, you cannot let the last one wait for several seconds. */
private const val MESSAGE_ENTRY_STAGGER_MS = 90L
private const val MESSAGE_ENTRY_MAX_STAGGER_MS = 360L

/** How long to delay before displaying the loading prompt when the message is not ready (ms): The local reading library is very fast, and the immediate display will flash instead. */
private const val MESSAGES_LOADING_HINT_DELAY_MS = 220L

/**
 * Long message split rendering:
 *
 * If the super long assistant text (long document retelling) is crammed into a single LazyColumn item, the gesture hits the area when it reaches several screens deep.
 * Outside the visible area of ​​the list, the horizontal swipe/long press to copy/click on the deep table will all fail (the root cause of the original deep interactive failure).
 * The single-window solution with height limit + internal scrolling will cause the window and the list world to be disconnected and become independent.
 *
 * The idea of splitting blocks is to split them into multiple "bounded height" list items, each of which is an ordinary bubble (think only in the first block,
 * The operation lines are only in the last block and adjacent blocks are seamlessly connected with zero spacing), the list has a single scroll axis - the world is completely connected from top to bottom, deep
 * Interactions (Table 8 + swipe/copy/click) are all restored due to the bounded height of each item.
 *
 * If the text length does not exceed the threshold, it will not be broken into blocks, which is exactly the same as an ordinary message.
 *
 * internal (rather than private) is to allow the [buildChatItems] use case to assert render items, see ToolGroupExpansionTest.
 */
internal data class ChatRenderItem(
    val message: AgentUIMessage,
    val key: String,
    val contentType: String,
    val slice: String? = null,
    val isChunkHeader: Boolean = true,
    val isChunkFooter: Boolean = true,
    /**
     * Non-empty indicates that this is a "continuous tool call" group header item. Each member is still an independent item (generated only when the group is expanded),
     * Therefore, regardless of whether it is expanded or not, the height of any item is bounded - this is the prerequisite for deep interaction (table horizontal sliding, long press to copy) not to fail.
     */
    val toolGroup: List<AgentUIMessage>? = null,
    /** Whether the group is currently expanded (including the results of manual overwriting by the user). */
    val groupExpanded: Boolean = true,
    /** Non-empty = Full round of folding header item ("Executing/Completed Xs"). */
    val turnHeader: TurnHeaderState? = null,
    /** Process items carried by the wheel head (thinking / tool grouping / middle text): When the whole wheel is unfolded, it unfolds smoothly with the folding head. */
    val turnProcess: List<ChatRenderItem> = emptyList(),
    /** Whether to render the thinking block that comes with the message; the result block extracts the thinking as a process item and then passes false. */
    val reasoningVisible: Boolean = true,
    /** Chat mode: a "step" row (a run of tool calls that stays out of the transcript); tap opens the steps sheet. */
    val stepMessages: List<AgentUIMessage>? = null,
)

/** The tool calls the contentType of the grouping header item. */
private const val TOOL_GROUP_CONTENT_TYPE = "tool-group"

/** The contentType of the full-round folding header item. */
private const val TURN_HEADER_CONTENT_TYPE = "turn-header"

/** When the whole round is unfolded, the contentType of "End of Round Assistant Thinking" is drawn as an independent process item. */
private const val REASONING_CONTENT_TYPE = "reasoning"

/** First-round user message id → Persistence key for the entire round of folding (same caliber as ViewModel.turnExpansionOverrides). */
internal fun turnKeyOf(firstMessageId: String): String = "turn:$firstMessageId"

/**
 * The rendering status of the folding header item of the entire round of tasks. If it is not empty, it means that this is an "Executing/Completed" header line.
 *
 * [endMessageId] is the assistant message id at the end of the round, based on which the time consumption of this round is checked (see [computeTaskDurations], the caliber is the same).
 */
internal data class TurnHeaderState(
    val key: String,
    val endMessageId: String?,
    /** Whether this round is still executing (last round and agent is busy). */
    val running: Boolean,
    /** Expanded state (including the results of manual overwriting by the user). */
    val expanded: Boolean,
)

/**
 * The left indentation of member rows when the group is expanded: the group header and the first element of the member row are originally completely aligned left and right (same grid 16dp icon + same spacing),
 * The subordination relationship cannot be seen; the entire member line is indented by one level, the group header is the parent, and the member line is the child, so the hierarchy is clearly identifiable at a glance.
 * Fixed 16dp (no need to use [Spacing.lg]: it is only 14dp at compact density, and the indentation will increase or decrease depending on the screen shape).
 */
/** Duration of the fade/placement animation of a chat list item (a new step, tool row or message). */
private const val CHAT_ITEM_ANIM_MS = 240

private val ToolGroupMemberPadding = PaddingValues(start = 16.dp)

/**
 * Whether this message participates in the "continuous tool call" group.
 *
 * Context compression failure/summary, background notification, these TOOL messages each have dedicated rendering branches (see early exit of [AgentMessageItem]),
 * Mixed into the group will be treated as an ordinary tool line, so it is excluded; ordinary messages (user/assistant) will naturally interrupt the group.
 *
 * **Tools with attachments (`sendFile` / `generateImage`) are also not grouped**: the file lines they produce are the results themselves,
 * Fold into "N tool calls" and then collapse the group by default, which is equivalent to hiding the sent files; leaving them as top-level items will always be displayed.
 */
private fun AgentUIMessage.isGroupableTool(): Boolean =
    role == MessageRole.TOOL && !isCompactionFailure && !isContextSummary &&
        !isCompactionMarker && !isBackgroundNotification && attachments.isEmpty()

/** Group identification: Get the id of the first message in the group to ensure that the item key is stable during the append process of a batch of tool calls (no reconstruction will cause the viewport to jump). */
private fun toolGroupKey(first: AgentUIMessage): String = "toolgroup:${first.id}"

/**
 * Whether the assistant message will render the "meta information row under the bubble" - that is, whether it can accept the row of "Copy/More" buttons.
 *
 * Compression mark, context summary, compression failure, and background notification bar each have dedicated rendering branches in [AgentMessageItem] and are processed in advance
 * return, this line is not generated; the same is true for pure thinking of assistant messages without text (no text can be copied). Put the "Latest One" button
 * Hang on to them, and there won’t be a single button left in the entire session.
 */
private fun AgentUIMessage.rendersActionRow(): Boolean =
    role == MessageRole.ASSISTANT &&
        !isCompactionMarker && !isContextSummary && !isCompactionFailure && !isBackgroundNotification &&
        (content.hasVisibleContent() || attachments.isNotEmpty())

/**
 * The items occupied by a single message (non-tool grouping) in one rendering:
 * The super long assistant text is split into multiple bounded chunks, and the remaining messages are 1:1.
 */
private fun messageRenderItems(message: AgentUIMessage): List<ChatRenderItem> {
    val canSplit = message.role == MessageRole.ASSISTANT &&
        !message.isCompactionMarker &&
        !message.isContextSummary &&
        !message.isCompactionFailure &&
        !message.isBackgroundNotification &&
        message.content.length > CHUNK_SPLIT_THRESHOLD_CHARS
    if (!canSplit) {
        return listOf(
            ChatRenderItem(message = message, key = message.id, contentType = message.role.name)
        )
    }
    val slices = splitLongContent(message.content)
    if (slices.size <= 1) {
        // Remove only one piece (such as a very long single paragraph without blank lines): It is the same as a normal message.
        return listOf(
            ChatRenderItem(message = message, key = message.id, contentType = message.role.name)
        )
    }
    return slices.mapIndexed { idx, slice ->
        ChatRenderItem(
            message = message,
            key = "${message.id}#chunk$idx",
            contentType = "assistant-chunk",
            slice = slice,
            isChunkHeader = idx == 0,
            isChunkFooter = idx == slices.lastIndex,
        )
    }
}

/**
 * Message list → LazyColumn item list.
 *
 * Three things: **Full round task folding**, long article splitting, **Continuous tool call grouping**.
 *
 * First press "User Message → Before Next User Message" to cut into rounds (see [splitChatTurns]): Each round will produce "User Message →
 * Wheel head (carrying process items, only when the wheel has a process or is running) → always displayed items and results. The process item is hung in the wheel head item, and when the whole wheel is expanded
 * Expands smoothly along with the folded header; frequently displayed items such as compressed summary/background notifications/tools with attachments do not participate in the folding.
 * Result = the last ordinary assistant message with visible text in the round (its thought draw is a process item).
 *
 * Turn head expansion status: When there is no manual recording, "last round and agent is busy" is expanded by default, and the rest are collapsed by default ([activeTurnKey]);
 * Once the user clicks in [turnOverrides], their selection will prevail, and it will not be overwritten when the task is completed and automatically closed.
 *
 * Tool call grouping is still **folded by default**, and only the manual selection of [groupOverrides] is recognized.
 */
internal fun buildChatItems(
    messages: List<AgentUIMessage>,
    groupOverrides: Map<String, Boolean>,
    turnOverrides: Map<String, Boolean> = emptyMap(),
    activeTurnKey: String? = null,
    chatMode: Boolean = false,
): List<ChatRenderItem> {
    val items = ArrayList<ChatRenderItem>(messages.size)
    val (leading, turns) = splitChatTurns(messages)
    // The bulk messages before the beginning of the round (the assistant/tool ​​output that appears at the beginning of the session, which is rare) are not folded and are always displayed as they are.
    leading.forEach { items += messageRenderItems(it) }
    for (turn in turns) {
        items += messageRenderItems(turn.userMessage)
        if (chatMode) {
            // Chat mode: no "Completed" header; text and Steps rows flow inline like the Claude app.
            items += buildChatModeTurnItems(turn.messages, activeTurn = turn.key == activeTurnKey)
            continue
        }
        val endAssistant = turn.messages.lastOrNull {
            it.role == MessageRole.ASSISTANT && !it.isPersistentInTurn()
        }
        val running = turn.key == activeTurnKey
        val resultId = if (running) null else turn.messages.lastOrNull { it.isResultCandidate() }?.id
        // The process items are hung in the wheel item and expanded together (to ensure that the expansion animation changes the overall height); the permanent display items and results are separate items.
        val process = buildTurnProcessItems(turn.messages, resultId, groupOverrides)
        val expanded = turnOverrides[turn.key] ?: running
        if (process.isNotEmpty() || running) {
            items += ChatRenderItem(
                message = turn.userMessage,
                key = "${turn.key}#header",
                contentType = TURN_HEADER_CONTENT_TYPE,
                turnHeader = TurnHeaderState(
                    key = turn.key,
                    endMessageId = endAssistant?.id,
                    running = running,
                    expanded = expanded,
                ),
                turnProcess = process,
            )
        }
        items += buildTurnPersistentItems(turn.messages, resultId)
    }
    return items
}

/** One round of tasks: first user message + all subsequent messages (assistant/tool/compressed card, etc.). */
private class ChatTurn(
    val key: String,
    val userMessage: AgentUIMessage,
    val messages: List<AgentUIMessage>,
)

/**
 * Press "User Message" to cut into wheels. Return (scattered message before round start, round list).
 *
 * Although the background notification may be the USER role, it is a prompt bar injected by the system rather than user input, and is not used as the starting point of the round (subject to the current round content).
 */
private fun splitChatTurns(messages: List<AgentUIMessage>): Pair<List<AgentUIMessage>, List<ChatTurn>> {
    val leading = ArrayList<AgentUIMessage>()
    val turns = ArrayList<ChatTurn>()
    var user: AgentUIMessage? = null
    var body: MutableList<AgentUIMessage>? = null
    for (message in messages) {
        if (message.role == MessageRole.USER && !message.isBackgroundNotification) {
            user?.let { turns += ChatTurn(turnKeyOf(it.id), it, body?.toList().orEmpty()) }
            user = message
            body = ArrayList()
        } else {
            if (body == null) leading += message else body.add(message)
        }
    }
    user?.let { turns += ChatTurn(turnKeyOf(it.id), it, body?.toList().orEmpty()) }
    return leading to turns
}

/** Whether the message is "always displayed" during the entire folding cycle - it does not participate in the folding process and is displayed regardless of whether the wheel is expanded or not. */
private fun AgentUIMessage.isPersistentInTurn(): Boolean =
    isCompactionMarker || isContextSummary || isCompactionFailure || isBackgroundNotification ||
        (role == MessageRole.TOOL && attachments.isNotEmpty())

/** Can it be used as the "result" of a round: the last ordinary assistant message with visible text. */
private fun AgentUIMessage.isResultCandidate(): Boolean =
    role == MessageRole.ASSISTANT && !isPersistentInTurn() && content.hasVisibleContent()

/**
 * The "Process" item in the round (keep the original order): thinking, continuous tool call grouping, and intermediate assistant text. Hang it in the wheel head item and expand it together.
 *
 * The thinking process of the result message (extracted into one [REASONING_CONTENT_TYPE] item); compression summary/background notification/with attachment tool, etc.
 * Permanently displayed items do not enter the process and are generated separately by [buildTurnPersistentItems].
 */
private fun buildTurnProcessItems(
    messages: List<AgentUIMessage>,
    resultId: String?,
    groupOverrides: Map<String, Boolean>,
): List<ChatRenderItem> {
    val out = ArrayList<ChatRenderItem>(messages.size)
    var i = 0
    while (i < messages.size) {
        val message = messages[i]
        if (message.isGroupableTool()) {
            var j = i
            while (j < messages.size && messages[j].isGroupableTool()) j++
            val members = messages.subList(i, j).toList()
            // When there is only one tool, it will not be converted into "1 tool call" and will be displayed directly as a normal tool row.
            if (members.size == 1) {
                out += messageRenderItems(members.first())
            } else {
                val key = toolGroupKey(members.first())
                out += ChatRenderItem(
                    message = members.first(),
                    key = key,
                    contentType = TOOL_GROUP_CONTENT_TYPE,
                    toolGroup = members,
                    groupExpanded = groupOverrides[key] == true,
                )
            }
            i = j
            continue
        }
        when {
            message.isPersistentInTurn() -> Unit
            message.id == resultId -> {
                if (!message.reasoning.isNullOrEmpty()) {
                    out += ChatRenderItem(
                        message = message,
                        key = "${message.id}#reasoning",
                        contentType = REASONING_CONTENT_TYPE,
                    )
                }
            }
            else -> out += messageRenderItems(message)
        }
        i++
    }
    return out
}

/** The "always displayed" items in the wheel (keep the original order): the result text (split into blocks, no repeated rendering and thinking) and compressed cards/notifications/with attachment tools. */
private fun buildTurnPersistentItems(
    messages: List<AgentUIMessage>,
    resultId: String?,
): List<ChatRenderItem> {
    val out = ArrayList<ChatRenderItem>()
    for (message in messages) {
        if (message.id == resultId) {
            messageRenderItems(message).forEach { out += it.copy(reasoningVisible = false) }
        } else if (message.isPersistentInTurn()) {
            out += messageRenderItems(message)
        }
    }
    return out
}

/**
 * Tools that read as a plain action for the user (web search, web fetch, ...): in Chat mode they stay in the
 * transcript as an ordinary expandable tool row instead of disappearing into the steps sheet.
 */
private val BasicChatTools = setOf("websearch", "webfetch", "browser", "memory", "todo")

/** Whether the message is a basic tool: no file, terminal or agent plumbing involved. */
private fun AgentUIMessage.isBasicChatTool(): Boolean =
    toolName?.lowercase() in BasicChatTools

/**
 * Chat mode: walk one turn in order.
 *
 * Thinking never enters a step: it renders as its own reasoning row, the same row Code mode uses. A single
 * basic tool also stays a normal tool row. Everything else collapses into one step row: every non-basic tool
 * call, and any run of two or more basic calls in a row (thinking between them does not break the run).
 * Visible text and always-visible items end the run.
 */
private fun buildChatModeTurnItems(
    messages: List<AgentUIMessage>,
    activeTurn: Boolean,
): List<ChatRenderItem> {
    val out = ArrayList<ChatRenderItem>(messages.size)
    val runTools = ArrayList<AgentUIMessage>()
    val runThoughts = ArrayList<AgentUIMessage>()
    val streamingMessageId = if (activeTurn) messages.lastOrNull()?.id else null
    fun flush() {
        // Thinking sits above the calls it led to, in the order it happened.
        runThoughts.forEach { m ->
            // A live turn keeps streaming its last message: that thinking is already in the live tail.
            if (m.id != streamingMessageId) {
                out += ChatRenderItem(
                    message = m,
                    key = "${m.id}#reasoning",
                    contentType = REASONING_CONTENT_TYPE,
                    reasoningVisible = false,
                )
            }
        }
        val tools = runTools.toList()
        runThoughts.clear()
        runTools.clear()
        when {
            tools.isEmpty() -> Unit
            // One basic tool is plain enough to keep its own row.
            tools.size == 1 && tools.first().isBasicChatTool() ->
                out += messageRenderItems(tools.first())
            else -> out += ChatRenderItem(
                message = tools.first(),
                key = "step:${tools.first().id}",
                contentType = "tool-step",
                stepMessages = tools,
            )
        }
    }
    for (m in messages) {
        when {
            m.isGroupableTool() -> runTools += m
            m.isPersistentInTurn() -> {
                flush()
                out += messageRenderItems(m)
            }
            m.role == MessageRole.ASSISTANT -> {
                if (!m.reasoning.isNullOrBlank()) runThoughts += m
                if (m.content.hasVisibleContent() || m.attachments.isNotEmpty()) {
                    flush()
                    messageRenderItems(m).forEach { out += it.copy(reasoningVisible = false) }
                }
            }
            else -> {
                flush()
                out += messageRenderItems(m)
            }
        }
    }
    flush()
    return out
}

/** Assistant text that exceeds this length (characters) is split into multiple bounded chunks. */
private const val CHUNK_SPLIT_THRESHOLD_CHARS = 2_000

/** Target character budget for each chunk: The text is packaged in markdown blocks. When a single block exceeds the budget (such as a huge table)
 *  Cut the bottom of the pocket by row to ensure that the height of any chunk is bounded (≈0.5-0.7 screens).*/
private const val CHUNK_BUDGET_CHARS = 1_200

/**
 * Break long text into blocks: identify three types of markdown blocks in line units - code fence (whole paragraph), table (continuous | lines,
 * The entire table remains intact), ordinary paragraphs (separated by blank lines), and then greedily packed into chunks according to the character budget.
 * A single block that exceeds the budget is split into multiple blocks by row. It is better to interrupt the table than to let a certain item grow unbounded.
 */
internal fun splitLongContent(text: String): List<String> {
    val lines = text.lines()
    val rawBlocks = ArrayList<String>()
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trimStart()
        when {
            trimmed.startsWith("```") || trimmed.startsWith("~~~") -> {
                val fence = if (trimmed.startsWith("```")) "```" else "~~~"
                val sb = StringBuilder(line)
                var j = i + 1
                while (j < lines.size && !lines[j].trimStart().startsWith(fence)) {
                    sb.append('\n').append(lines[j]); j++
                }
                if (j < lines.size) {
                    sb.append('\n').append(lines[j]); j++
                }
                rawBlocks.add(sb.toString()); i = j
            }
            line.isBlank() -> i++
            trimmed.startsWith("|") -> {
                val sb = StringBuilder(line)
                var j = i + 1
                while (j < lines.size && lines[j].isNotBlank() && lines[j].trimStart().startsWith("|")) {
                    sb.append('\n').append(lines[j]); j++
                }
                rawBlocks.add(sb.toString()); i = j
            }
            else -> {
                val sb = StringBuilder(line)
                var j = i + 1
                while (j < lines.size && lines[j].isNotBlank() &&
                    !lines[j].trimStart().startsWith("```") &&
                    !lines[j].trimStart().startsWith("~~~") &&
                    !lines[j].trimStart().startsWith("|")
                ) {
                    sb.append('\n').append(lines[j]); j++
                }
                rawBlocks.add(sb.toString()); i = j
            }
        }
    }
    if (rawBlocks.isEmpty()) return listOf(text)

    // Over-budget single blocks (such as giant tables/giant paragraphs) are cut into small pieces within the budget by row, and the bottom is guaranteed to be bounded.
    // Code blocks (``` / ~~~) must remain intact as indivisible syntax units and must not be broken up line by line.
    // Otherwise, the fence closure will be destroyed, subsequent fragments will degrade into ordinary text, lose highlighting and copying, and the HTML will be accidentally cleaned by the preprocessor.
    val blocks = ArrayList<String>()
    for (block in rawBlocks) {
        val isCodeBlock = block.trimStart().let { it.startsWith("```") || it.startsWith("~~~") }
        if (block.length <= CHUNK_BUDGET_CHARS || isCodeBlock) {
            blocks.add(block)
        } else {
            val piece = StringBuilder()
            var weight = 0
            for (ln in block.lines()) {
                if (weight > 0 && weight + 1 + ln.length > CHUNK_BUDGET_CHARS) {
                    blocks.add(piece.toString()); piece.setLength(0); weight = 0
                }
                piece.append(ln).append('\n'); weight += ln.length + 1
            }
            if (piece.isNotBlank()) blocks.add(piece.toString())
        }
    }

    val chunks = ArrayList<String>()
    val cur = StringBuilder()
    var weight = 0
    for (block in blocks) {
        val w = block.length + 2
        if (weight > 0 && weight + w > CHUNK_BUDGET_CHARS) {
            chunks.add(cur.toString()); cur.setLength(0); weight = 0
        }
        // Blank lines must be left between blocks: leaving blank lines will make markdown semantically sticky (paragraph + followed by --- will be parsed into a setext title, and the paragraph will be exaggerated into a title font size).
        if (weight > 0) cur.append('\n')
        cur.append(block).append('\n'); weight += w
    }
    if (cur.isNotBlank()) chunks.add(cur.toString())
    return chunks
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AIChatPanel(
    viewModel: AIAgentViewModel,
    onNavigateToGit: () -> Unit = {},
    onNavigateToBrowser: () -> Unit = {},
    onNavigateToNetwork: () -> Unit = {},
    onOpenFiles: () -> Unit = {},
    onNavigateToCredentials: () -> Unit = {},
    onNavigateToSettings: () -> Unit = {},
    onAppConfigurations: () -> Unit = {},
    onBuildApk: () -> Unit = {},
    settingsViewModel: SettingsViewModel? = null,
    workspaceViewModel: WorkspaceViewModel? = null,
    onCreateProject: () -> Unit = {},
    onOpenDrawer: () -> Unit,
    showMenuButton: Boolean = true,
    /** When the terminal/Git is currently opened in the right column of the large screen, the corresponding icon in the top column is highlighted. */
    terminalActive: Boolean = false,
    gitActive: Boolean = false,
    browserActive: Boolean = false,
    currentFile: String? = null,
    selectedCode: String? = null,
    onboardingStep: OnboardingStep? = null,
    onSelectModelInOnboarding: (() -> Unit)? = null,
    onDismissModelSheetInOnboarding: (() -> Unit)? = null,
    profileViewModel: PersonalProfileViewModel = hiltViewModel(),
    modifier: Modifier = Modifier
) {
    val agentState by viewModel.agentState.collectAsStateWithLifecycle()
    val messagesState by viewModel.messagesState.collectAsStateWithLifecycle()
    val messages = messagesState.messages
    val pendingScroll by viewModel.pendingScrollMessage.collectAsStateWithLifecycle()

    val currentSessionId by viewModel.currentSessionId.collectAsStateWithLifecycle()
    val appMode by viewModel.appMode.collectAsStateWithLifecycle()
    // Tool card entry scheduling: Only the TOOL messages newly appended to the end during this browsing period are arranged, and they are staggered and faded in one by one.
    // When the session is changed, the scheduler is rebuilt, and the existing messages of the new session are not entered.
    val entryScheduler = remember(currentSessionId) { MessageEntryScheduler() }
    val messageEntryDelays = remember(messages, entryScheduler) { entryScheduler.schedule(messages) }
    // Items that already played their entrance in this session. A row re-created by scrolling back
    // must not fade in again: only the first appearance animates.
    val enteredItemKeys = remember(currentSessionId) { mutableSetOf<String>() }
    val currentSessionState by viewModel.currentSessionState.collectAsStateWithLifecycle()
    val currentSession = currentSessionState
    val sessionTitle = currentSession?.title?.takeIf { it.isNotBlank() }
        ?.let { vyme.ai.agent.feature.agent.domain.session.SessionUseCase.displayTitle(it) }
        ?: stringResource(R.string.chat_new_session_btn)
    val sessionInputTokens = currentSession?.totalInputTokens ?: 0
    val sessionOutputTokens = currentSession?.totalOutputTokens ?: 0
    val sessionLastInputTokens = currentSession?.lastInputTokens ?: 0
    val contextUsages by viewModel.contextUsages.collectAsStateWithLifecycle()
    val messagesReady = messagesState.loaded && messagesState.sessionId == currentSessionId
    val runningTool by viewModel.runningTool.collectAsStateWithLifecycle()
    val isCompacting by viewModel.isCompacting.collectAsStateWithLifecycle()
    val retryState by viewModel.retryState.collectAsStateWithLifecycle()
    val keySwitchState by viewModel.keySwitchState.collectAsStateWithLifecycle()
    val streamingText by viewModel.streamingText.collectAsStateWithLifecycle()
    val streamingReasoning by viewModel.streamingReasoning.collectAsStateWithLifecycle()
    val reasoningTiming by viewModel.reasoningTiming.collectAsStateWithLifecycle()
    val preparingTool by viewModel.preparingTool.collectAsStateWithLifecycle()
    // Status text when waiting for model or tool execution:
    // 1. If there is currently a tool being executed (runningTool) or a tool being prepared for the model (preparingTool, the tool name comes first and the parameters are still streaming),
    //    Directly state what you are doing ("Reading files", "Editing files", etc., see toolRunningLabelRes);
    // 2. Otherwise (such as waiting for the first word of the model to spit out, pure thinking gap), the bottom line displays "Thinking".
    // derivedStateOf isolation: runningTool is a streaming output List updated for each chunk. If it is read directly during the combination period,
    // Every time the tool spits out a line, the entire AIChatPanel (including the ChatHeader/LazyColumn parameter area) will be fully reorganized;
    // After one layer of packaging, only the "current tool name" actually changes (usually only changes once or twice per tool call) to trigger reorganization.
    val activeToolName by remember {
        derivedStateOf { runningTool.lastOrNull()?.toolName?.takeIf { it.isNotBlank() } ?: preparingTool }
    }
    val thinkingLabel = activeToolName?.let { stringResource(toolRunningLabelRes(it)) }
        ?: stringResource(R.string.chat_status_thinking)
    val pendingPermission by viewModel.pendingToolPermission.collectAsStateWithLifecycle()
    val pendingPermissionSessionTitle by viewModel.pendingToolPermissionSessionTitle.collectAsStateWithLifecycle()
    val pendingQuestion by viewModel.pendingUserQuestion.collectAsStateWithLifecycle()
    // Collect in advance: The to-do floating layer under the title bar needs to be closed when the plan approval pop-up window appears (originally collected in the floating layer, too far back)
    val planApproval by viewModel.pendingPlanApproval.collectAsStateWithLifecycle()
    val currentTodoItems by viewModel.currentSessionTodoItems.collectAsStateWithLifecycle()
    // Task to-do display position: below the title bar / above the message bar (default, existing behavior before transformation) / closed
    val todoDisplayPosition = settingsViewModel?.todoDisplayPosition?.collectAsStateWithLifecycle()?.value
        ?: TodoDisplayPosition.ABOVE_INPUT_BAR
    val todoBelowTitleBar = todoDisplayPosition == TodoDisplayPosition.BELOW_TITLE_BAR
    val todoAboveInputBar = todoDisplayPosition == TodoDisplayPosition.ABOVE_INPUT_BAR
    // Whether the to-do floating layer below the title bar is actually visible: determine how much height should be reserved for it on the first screen of the message list
    val todoOverlayVisible = todoBelowTitleBar && currentTodoItems.isNotEmpty()
    val queuedRequests by viewModel.queuedRequests.collectAsStateWithLifecycle()
    val targetRewindMessageId by viewModel.targetRewindMessageId.collectAsStateWithLifecycle()
    val providers = (settingsViewModel?.providers?.collectAsStateWithLifecycle()?.value ?: emptyList()).filter { it.isEnabled }
    val modelMetadata = settingsViewModel?.modelMetadata?.collectAsStateWithLifecycle()?.value.orEmpty()
    val sessionProviderModel by viewModel.currentSessionProviderModel.collectAsStateWithLifecycle()
    val defaultProviderId = settingsViewModel?.defaultModelProviderId?.collectAsStateWithLifecycle()?.value ?: ""
    val defaultModelName = settingsViewModel?.defaultModel?.collectAsStateWithLifecycle()?.value ?: ""
    // Unbound session fallback: the default model for new sessions (memorized after selection in an empty session on the home page), if not set, it is null (the UI displays the default icon/top bar model name is left blank).
    val defaultFallbackProvider = providers
        .find { it.id == defaultProviderId }
        ?.takeIf { it.hasUsableApiKey }
        ?.let { if (defaultModelName.isNotBlank() && defaultModelName in it.models) it.copy(selectedModel = defaultModelName) else it }
    val activeProvider = run {
        val (boundProviderId, boundModel) = sessionProviderModel
        if (!boundProviderId.isNullOrBlank()) {
            // Consistent with workflow.resolveProviderConfig: binding provider must be enabled and apiKey filled in, otherwise it will fall back to the default model
            providers.find { it.id == boundProviderId }
                ?.takeIf { it.hasUsableApiKey }
                // When the bound model has been removed from the list, the binding becomes invalid and falls back to the default model (consistent with workflow.resolveProviderConfig)
                ?.takeIf { boundModel.isNullOrBlank() || boundModel in it.models }
                ?.let {
                    if (!boundModel.isNullOrBlank()) it.copy(selectedModel = boundModel) else it
                } ?: defaultFallbackProvider
        } else {
            defaultFallbackProvider
        }
    }
    val currentWorkspace = workspaceViewModel?.current?.collectAsStateWithLifecycle()?.value
    val projectRoot = currentWorkspace?.path ?: ""
    val currentMode by viewModel.currentSessionMode.collectAsStateWithLifecycle()
    val slashCommands by viewModel.slashCommands.collectAsStateWithLifecycle()
    // First-launch profile onboarding: drives the empty state and the composer shape.
    val profileOnboarding by profileViewModel.onboarding.collectAsStateWithLifecycle()
    val profileChoices by profileViewModel.selectedChoices.collectAsStateWithLifecycle()
    val profileQuestion = (profileOnboarding as? PersonalOnboardingState.Active)?.question

    var inputText by remember { mutableStateOf("") }
    val inputDraft by viewModel.inputDraft.collectAsStateWithLifecycle()
    LaunchedEffect(inputDraft) {
        if (inputText != inputDraft) inputText = inputDraft
    }
    // Enter "/" to rescan skills when opening the command menu, reflecting the addition, deletion and modification of skills on the disk.
    LaunchedEffect(inputText) {
        if (inputText == "/") viewModel.refreshSlashCommands()
    }
    var pendingAttachments by remember { mutableStateOf<List<PendingUploadAttachment>>(emptyList()) }
    var uploadingCount by remember { mutableStateOf(0) }
    // A send without a usable provider is held back and answered in the message flow instead of
    // the floating error banner above the input bar. Cleared as soon as a provider is ready.
    var showNoProviderCard by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(activeProvider) {
        if (activeProvider != null) showNoProviderCard = false
    }
    var messageForMenu by remember { mutableStateOf<AgentUIMessage?>(null) }
    var editingMessage by remember { mutableStateOf<AgentUIMessage?>(null) }
    var queuedEditing by remember { mutableStateOf<QueuedRequest?>(null) }
    val listState = rememberLazyListState()
    // Loading prompt when the message is not ready: The local reading library usually takes tens of milliseconds. The display will flash immediately, and it will prompt after a short while when it is not ready.
    var showMessagesLoading by remember(currentSessionId) { mutableStateOf(false) }
    var showToolsSheet by rememberSaveable { mutableStateOf(false) }
    // Chat customization entries of the tools menu (rename / pin / export the current chat).
    var showRenameChatDialog by rememberSaveable { mutableStateOf(false) }
    var pendingExportChatId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(currentSessionId, messagesReady) {
        if (messagesReady) {
            showMessagesLoading = false
            return@LaunchedEffect
        }
        delay(MESSAGES_LOADING_HINT_DELAY_MS)
        showMessagesLoading = true
    }
    // Bottom scrolling blank: use the bottom value (approximately input box + spacing) before measuring the first frame, and change it to dynamic value after measuring the height of the suspended layer.
    // The last message in any form of banner/panel/input box will stop above the floating layer and will not be blocked.
    val inputBarBottomReserveDp = 156.dp
    var floatingLayerHeightPx by remember { mutableStateOf(0) }
    // Top of the visible input bar in window coordinates: the floating layer also contains
    // the gradient mask, so its total height is taller than the bar itself.
    var inputBarTopInWindowPx by remember { mutableStateOf(0) }
    val inputBarReservePx = with(LocalDensity.current) {
        (if (floatingLayerHeightPx > 0) floatingLayerHeightPx + FLOATING_LAYER_GAP_DP.toPx()
        else inputBarBottomReserveDp.toPx()).toInt()
    }
    val markdownCache = remember { MarkdownRenderCache() }
    // Chat mode: which step row has its bottom sheet open (item key); cleared when the session changes.
    var openStepKey by remember(currentSessionId) { mutableStateOf<String?>(null) }
    // Manual expansion state of tool call (group header/single tool row): placed in ViewModel, it will remain after page cutting, scrolling out of the viewport and recycling.
    // key = group key (`toolgroup:<The first message in the group id>`) or single message id.
    val toolExpansionOverrides = viewModel.toolExpansionOverrides
    // Snapshot: derivedStateOf lazy evaluation - AIChatPanel does not repeat toMap allocation when other states are reorganized.
    // Only when the map content actually changes will a new snapshot be generated (used as the remember key of chatItems below to participate in equality comparison).
    val toolGroupOverrideSnapshot by remember { derivedStateOf { toolExpansionOverrides.toMap() } }
    // The whole wheel is folded and manually unfolded, a snapshot of the same style.
    val turnExpansionOverrides = viewModel.turnExpansionOverrides
    val turnOverrideSnapshot by remember { derivedStateOf { turnExpansionOverrides.toMap() } }
    // Think of the card in its unfolded state, a snapshot of the same style.
    val reasoningExpansionOverrides = viewModel.reasoningExpansionOverrides
    val reasoningOverrideSnapshot by remember { derivedStateOf { reasoningExpansionOverrides.toMap() } }
    // Executing tool id collection: only let the collection content participate in the remember key to avoid verbatim refresh of real-time output that will cause the entire table to be rebuilt.
    val runningToolIds by remember { derivedStateOf { runningTool.mapTo(HashSet()) { it.messageId } } }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val keyboardController = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current

    val isBusy = agentState is AgentUIState.Loading || agentState is AgentUIState.Streaming
    // Breaking into blocks + tool grouping: Expand long assistant messages into multiple bounded items (single scroll axis, continuous appearance),
    // Continuous tool calls are folded into a group of "N tool calls"; the order of chatItems is the order of LazyColumn items.
    // Mentioned here (not in the LazyColumn branch) is because of the "whether the layout corresponds to the current message" determination of isFarFromBottom
    // It is needed: grouping will make the number of items ≠ the number of messages + 1, and the number of messages can no longer be used as the expected value.
    // The last round and the agent is busy = the round currently running: its folded header is expanded by default (displaying "Executing") and automatically collapsed after work is completed.
    val activeTurnKey = remember(messages, isBusy, messagesReady) {
        if (!isBusy || !messagesReady) {
            null
        } else {
            messages.lastOrNull { it.role == MessageRole.USER && !it.isBackgroundNotification }
                ?.let { turnKeyOf(it.id) }
        }
    }
    val chatItems = remember(messages, toolGroupOverrideSnapshot, turnOverrideSnapshot, activeTurnKey, appMode) {
        buildChatItems(
            messages = messages,
            groupOverrides = toolGroupOverrideSnapshot,
            turnOverrides = turnOverrideSnapshot,
            activeTurnKey = activeTurnKey,
            chatMode = appMode == AppMode.CHAT,
        )
    }
    // Chat mode cap: tool calls of the current turn (everything after the last real user message).
    // The count drives the "almost at the cap" banner; the workflow stops handing out tools at the hard cap.
    val chatTurnToolCalls = remember(messages, appMode) {
        if (appMode != AppMode.CHAT) {
            0
        } else {
            val lastUser = messages.indexOfLast { it.role == MessageRole.USER && !it.isBackgroundNotification }
            messages.drop(lastUser + 1).count { it.role == MessageRole.TOOL }
        }
    }
    // Dismissed by the X of the banner. Reset on a new session or when a new turn starts below the threshold.
    var chatCapBannerDismissed by remember(currentSessionId) { mutableStateOf(false) }
    LaunchedEffect(chatTurnToolCalls) {
        if (chatTurnToolCalls < ChatModeLimits.WARN_AT_TOOL_CALLS) chatCapBannerDismissed = false
    }
    val showChatCapBanner = appMode == AppMode.CHAT &&
        chatTurnToolCalls >= ChatModeLimits.WARN_AT_TOOL_CALLS &&
        !chatCapBannerDismissed
    // The total time spent on each round of tasks (sent by the user → the AI ​​​​finishes this round) and the total token are only hung under the assistant bubble at the end of the round.
    val taskDurations = remember(messages, isBusy) {
        computeTaskDurations(messages, lastTurnFinished = !isBusy)
    }
    val turnUsages = remember(messages, isBusy) {
        computeTurnUsage(messages, lastTurnFinished = !isBusy)
    }
    val reasoningDurations = viewModel.reasoningDurations
    // Plan A: The final reply at the normal end of each round (including replies from all historical rounds) will be linked to the operation line (Copy/More),
    // Completely solve the bug that relies on memory collection, causing historical messages to lose action buttons after restarting the app.
    // Do not hang out temporarily only when the latest round is being generated (isBusy == true) to avoid random jumping of buttons during generation.
    val actionableMessageIds = remember(messages, isBusy) {
        val (leading, turns) = splitChatTurns(messages)
        val ids = mutableSetOf<String>()
        leading.filter { it.rendersActionRow() }.forEach { ids += it.id }
        for (i in turns.indices) {
            val turn = turns[i]
            val isLastTurn = i == turns.lastIndex
            val turnFinished = !isLastTurn || !isBusy
            if (turnFinished) {
                val resultMsg = turn.messages.lastOrNull { it.isResultCandidate() && it.rendersActionRow() }
                    ?: turn.messages.lastOrNull { it.rendersActionRow() }
                if (resultMsg != null) {
                    ids += resultMsg.id
                }
            }
        }
        ids
    }
    val activeModel = activeProvider?.effectiveModel.orEmpty()
    val activeModelMetadata = activeProvider?.let { modelMetadata[modelMetadataKey(it.id, activeModel)] }
    val canUploadFiles = projectRoot.isNotBlank() && activeModelMetadata?.supportsTools == true
    val canUploadImages = projectRoot.isNotBlank()
    val reasoningEffort by viewModel.currentSessionReasoningEffort.collectAsStateWithLifecycle()

    val providerDashboards by (settingsViewModel?.providerDashboards?.collectAsStateWithLifecycle() ?: remember { mutableStateOf(emptyMap()) })
    val currentDashboardState = activeProvider?.let { providerDashboards[it.id] } ?: ProviderDashboardState.Idle

    // Retract the panel when the keyboard pops up to prevent the input box from being squeezed
    val imeBottomPx = WindowInsets.ime.getBottom(LocalDensity.current)
    val imeVisible = imeBottomPx > 0

    // Balance/to-do panel expanded state: When expanded, the overlay panel will be folded in conjunction to avoid the input box being double-opened.
    var dashboardExpanded by rememberSaveable { mutableStateOf(false) }
    var todoExpanded by rememberSaveable { mutableStateOf(false) }
    // ProviderDashboardBar is only rendered under providers with panel scripts (see ChatInputBar). When there is no such column
    // dashboardExpanded may remain true: the panel was once expanded and uninstalled with provider switching/script removal, LaunchedEffect
    // The reported link interruption cannot be reset. Using it directly to forceCollapse will permanently press the authorization/query/planning panel into the collapsed state.
    // Therefore, overlay visibility only collapses overlay panels when the panel is currently visible and expanded.
    val dashboardBarVisible = activeProvider?.dashboardScriptPath?.isNotBlank() == true
    val dashboardCollapseActive = (dashboardExpanded && dashboardBarVisible) || (todoExpanded && currentTodoItems.isNotEmpty())

    fun buildDashboardContext(
        lastInput: Int = 0,
        lastOutput: Int = 0,
        lastCached: Int = 0,
        refreshReason: String = ""
    ): DashboardContext {
        val curSessionId = currentSessionId.orEmpty()
        val agentStateStr = when (agentState) {
            is AgentUIState.Idle -> "idle"
            is AgentUIState.Loading -> "loading"
            is AgentUIState.Streaming -> "streaming"
            is AgentUIState.Result -> "result"
            is AgentUIState.Error -> "error"
        }
        // When the latest token is not explicitly transmitted (scenes such as session switching/task completion/manual refresh, etc.), the last assistant message containing the token will be used to find out:
        // Otherwise, the "Recent Input/Output/Cache" of the panel will display 0. The refresh triggered by the llm event still uses the real-time value of the event band (more timely).
        val lastTokenMsg = messages.asReversed().firstOrNull {
            it.role == MessageRole.ASSISTANT && (it.inputTokens > 0 || it.outputTokens > 0)
        }
        val effLastInput = if (lastInput > 0) lastInput else (lastTokenMsg?.inputTokens ?: 0)
        val effLastOutput = if (lastOutput > 0) lastOutput else (lastTokenMsg?.outputTokens ?: 0)
        val effLastCached = if (lastCached > 0) lastCached else (lastTokenMsg?.cachedInputTokens ?: 0)
        return DashboardContext(
            model = activeModel,
            // The panel script is executed in the container, and the workspace path must be from the container perspective (~/workspace); the real path of the host does not exist in the container
            workspacePath = WorkspacePathMapper.CONTAINER_ROOT,
            workspaceName = if (projectRoot.isNotBlank()) File(projectRoot).name else "",
            sessionId = curSessionId,
            lastInputTokens = effLastInput,
            lastOutputTokens = effLastOutput,
            lastCachedTokens = effLastCached,
            totalInputTokens = currentSession?.totalInputTokens ?: 0,
            totalOutputTokens = currentSession?.totalOutputTokens ?: 0,
            modelContextTokens = activeModelMetadata?.contextTokens ?: 0,
            modelMaxInputTokens = activeModelMetadata?.inputTokens ?: 0,
            modelMaxOutputTokens = activeModelMetadata?.outputTokens ?: 0,
            modelInputCostUsdPerM = activeModelMetadata?.inputCostUsdPerM ?: 0.0,
            modelOutputCostUsdPerM = activeModelMetadata?.outputCostUsdPerM ?: 0.0,
            modelCacheReadCostUsdPerM = activeModelMetadata?.cacheReadCostUsdPerM ?: 0.0,
            modelSupportsTools = activeModelMetadata?.supportsTools ?: false,
            modelSupportsVision = activeModelMetadata?.supportsVision ?: false,
            modelSupportsReasoning = activeModelMetadata?.supportsReasoning ?: false,
            messageCount = messages.size,
            agentState = agentStateStr,
            sessionMode = currentMode.name.lowercase(),
            reasoningEffort = reasoningEffort.apiValue,
            refreshReason = refreshReason
        )
    }

    // Pull the panel once when entering for the first time, switching providers, switching script paths, or switching sessions.
    // When switching sessions, wait until currentSession / messages fall to the new session (sessionReady) before refreshing:
    // Otherwise, buildDashboardContext reads the old session snapshot at the moment of switching, and the panel will display old data or empty tokens.
    val sessionReady = currentSession?.id == currentSessionId && messagesReady
    LaunchedEffect(activeProvider?.id, activeProvider?.dashboardScriptPath, currentSessionId, sessionReady) {
        val provider = activeProvider ?: return@LaunchedEffect
        if (provider.dashboardScriptPath.isBlank()) return@LaunchedEffect
        if (!sessionReady) return@LaunchedEffect
        val context = buildDashboardContext(refreshReason = "session")
        settingsViewModel?.refreshProviderDashboard(provider, context = context, force = true)
    }

    // Every time a single LLM request returns, the panel will be refreshed in real time with the latest Token and context.
    // Note: LaunchedEffect(Unit) is only started once, and the collect closure will capture the variable snapshot when it is first combined.
    // You must use rememberUpdatedState to get the latest value, otherwise the cumulative number of tokens/messages in the session will always stay at the old value.
    val latestBuildDashboardContext by rememberUpdatedState(
        { lastInput: Int, lastOutput: Int, lastCached: Int, refreshReason: String ->
            buildDashboardContext(lastInput, lastOutput, lastCached, refreshReason)
        }
    )
    val latestActiveProvider by rememberUpdatedState(activeProvider)
    LaunchedEffect(Unit) {
        viewModel.llmCallEvents.collect { callEvent ->
            val provider = latestActiveProvider ?: return@collect
            if (provider.dashboardScriptPath.isBlank()) return@collect
            val context = latestBuildDashboardContext(
                callEvent.inputTokens,
                callEvent.outputTokens,
                callEvent.cachedTokens,
                "llm"
            )
            settingsViewModel?.refreshProviderDashboard(provider, context = context, force = true)
        }
    }

    // Refresh the panel after the AI round of tasks is completed: let the script get the final agentState (result/idle/error),
    // Otherwise, the panel status will always stop at "Generating". busy → non-busy only occurs once per round (set the Idle attribute after Result
    // non-busy → non-busy, will not be triggered repeatedly), so the refresh triggered here happens to fall on the final state.
    var lastAgentStateForPanel by remember { mutableStateOf<AgentUIState?>(null) }
    LaunchedEffect(agentState) {
        val prev = lastAgentStateForPanel
        lastAgentStateForPanel = agentState
        val wasBusy = prev is AgentUIState.Loading || prev is AgentUIState.Streaming
        val nowDone = agentState !is AgentUIState.Loading && agentState !is AgentUIState.Streaming
        if (wasBusy && nowDone) {
            val provider = latestActiveProvider ?: return@LaunchedEffect
            if (provider.dashboardScriptPath.isBlank()) return@LaunchedEffect
            val context = latestBuildDashboardContext(0, 0, 0, "done")
            settingsViewModel?.refreshProviderDashboard(provider, context = context, force = true)
        }
    }

    LaunchedEffect(activeProvider?.type, activeModel) {
        val provider = activeProvider ?: return@LaunchedEffect
        if (activeModel.isNotBlank()) {
            settingsViewModel?.resolveModelMetadata(provider.id, provider.type, listOf(activeModel))
        }
    }

    // The homepage model selection panel reuses ModelSelectionSheet, and the ability Tag depends on the full model metadata;
    // Only resolving the currently activated model will cause unselected models to have no tags (the settings page has been fully loaded when entering, and the home page is completed).
    // providers are loaded asynchronously and are empty when combined for the first time. They need to wait until they are not empty before parsing (subsequent changes in providers will also be triggered, with low cost and caching).
    LaunchedEffect(providers) {
        if (providers.isNotEmpty()) {
            settingsViewModel?.loadAllModelMetadata()
        }
    }

    fun removePendingAttachment(index: Int) {
        pendingAttachments = pendingAttachments.filterIndexed { i, _ -> i != index }
    }

    fun handlePickedAttachments(uris: List<Uri>, images: Boolean) {
        if (uris.isEmpty()) return
        if (projectRoot.isBlank()) {
            Toast.makeText(context, emptyWorkspaceMessage(context), Toast.LENGTH_SHORT).show()
            return
        }
        if (!hasAttachmentSlots(pendingAttachments.size)) {
            Toast.makeText(context, maxAttachmentMessage(context, MAX_PENDING_ATTACHMENTS), Toast.LENGTH_SHORT).show()
            return
        }
        val selected = selectedAttachments(uris, pendingAttachments.size)
        scope.launch {
            var successCount = 0
            val failures = mutableListOf<String>()
            uploadingCount = selected.size
            try {
                selected.forEach { uri ->
                    runCatching {
                        copyUriToWorkspace(context, uri, viewModel.fileAccess, includeImageData = images)
                    }.onSuccess { uploaded ->
                        pendingAttachments = pendingAttachments + uploaded.toPendingAttachment()
                        successCount += 1
                    }.onFailure { error ->
                        failures += (error.message ?: uploadFallbackError(context))
                    }
                }
            } finally {
                uploadingCount = 0
            }
            // Result prompt: Display the first error for all failures; use partial copywriting when a file is truncated by the upper limit or fails to upload; use success copywriting for all successes.
            val skipped = uris.size - selected.size
            when {
                successCount == 0 && failures.isNotEmpty() ->
                    Toast.makeText(context, failures.first(), Toast.LENGTH_LONG).show()
                skipped > 0 || failures.isNotEmpty() ->
                    Toast.makeText(context, partialUploadMessage(context, successCount), Toast.LENGTH_LONG).show()
                else ->
                    Toast.makeText(context, uploadSuccessMessage(context, successCount), Toast.LENGTH_SHORT).show()
            }
        }
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        handlePickedAttachments(uris, images = false)
    }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        handlePickedAttachments(uris, images = true)
    }

    // Taking pictures: Output to cache temporary files (FileProvider authorization uri), and process them as image attachments after taking pictures.
    var cameraPhotoUri by remember { mutableStateOf<Uri?>(null) }
    val takePictureLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val uri = cameraPhotoUri
        cameraPhotoUri = null
        if (success && uri != null) {
            handlePickedAttachments(listOf(uri), images = true)
        }
    }
    // Export the current chat from the tools menu: same passwordless backup format as the sidebar entry.
    val chatExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val exportId = pendingExportChatId
        pendingExportChatId = null
        if (uri != null && exportId != null) {
            scope.launch {
                val output = withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri) }
                if (output == null) {
                    Toast.makeText(context, context.getString(R.string.chat_export_session_failed), Toast.LENGTH_LONG).show()
                } else {
                    viewModel.exportSession(exportId, output) { success ->
                        Toast.makeText(
                            context,
                            context.getString(
                                if (success) R.string.chat_export_session_done else R.string.chat_export_session_failed
                            ),
                            if (success) Toast.LENGTH_SHORT else Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
    }

    fun takePhoto() {
        val photoFile = File(context.cacheDir, "camera_${System.currentTimeMillis()}.jpg")
        val uri = runCatching {
            androidx.core.content.FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                photoFile
            )
        }.getOrNull()
        if (uri == null) {
            Toast.makeText(context, context.getString(R.string.chat_camera_file_failed), Toast.LENGTH_SHORT).show()
            return
        }
        cameraPhotoUri = uri
        takePictureLauncher.launch(uri)
    }

    // Buffer retention of streaming text/thinking, drop library placement determination (isAssistantSettled), typewriter advancement and tail rendering
    // Status calculation, the whole sinking into the tail item (key="__active__") of LazyColumn for execution:
    // streamingText / streamingReasoning Each output chunk is replaced with a new value. If it is read during the combination period of this function body,
    // Every time the model spits out, the entire AIChatPanel (including ChatHeader, LazyColumn parameter area, and all itemContent
    // Registration and Comparison) Full Reassembly - This is the main amp for dropped frames during streaming output. After sinking, the failure range converges to the tail
    // item is an itemContent; the progress of the typewriter is determined by its internal rememberSaveable. You can continue typing by scrolling out of the viewport and coming back.
    // (snapshotFlow { Triple(streamingText?.length, ...) } in automatic scrolling follower does not subscribe to the combined scope,
    // is safe to read and remains in place. )

    // Automatic scrolling follow
    // Both states must be saveable: the editor / terminal / Git / settings opened in a narrow window are all full-screen routes, and the chat page is completely combined.
    // is disposed. When returning with ordinary remember, positionedSession will be returned to null (it will be re-posted as if the session has been changed),
    // followBottom returns to true (the calibration loop brings the recovered position back to the bottom), and the position in the browsing history is lost.
    var positionedSession by rememberSaveable { mutableStateOf<String?>(null) }
    var followBottom by rememberSaveable { mutableStateOf(true) }
    var userScrollGesture by remember { mutableStateOf(false) }
    var pointerDown by remember { mutableStateOf(false) }
    var nestedFling by remember { mutableStateOf(false) }
    val userScrollConnection = remember(listState) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) {
                    userScrollGesture = true
                    followBottom = false
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                nestedFling = true
                return Velocity.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                nestedFling = false
                return Velocity.Zero
            }
        }
    }

    // key must bring inputBarReservePx: the closure captures the value when it is created. Using remember without key will make
    // The judgment always stops at the bottom margin (156dp) of the first frame. After the panel is expanded and the floating layer is raised, it is still calculated as the old safe area.
    val isAtBottom by remember(inputBarReservePx) {
        derivedStateOf {
            val layout = listState.layoutInfo
            // When the list has not been measured yet (LazyColumn is not mounted during the first frame or the message is not ready), layoutInfo is empty,
            // canScrollForward constant false. At this time, it cannot be judged as "at the bottom" - the first frame returned from other pages will be affected by this.
            // Resume following and bring the scroll position just restored by listState back to the bottom.
            val lastVisible = layout.visibleItemsInfo.lastOrNull()
                ?: return@derivedStateOf false
            if (!listState.canScrollForward) return@derivedStateOf true
            val lastIndex = layout.totalItemsCount - 1
            // Bottom = The bottom of the final content stops near the safe area (the upper edge of the floating layer) instead of the bottom of the viewport:
            // The judgment is stricter to prevent the user from being judged as "at the bottom" after dragging for a short distance and resuming following, and being pulled back immediately.
            val safeBottom = layout.viewportEndOffset - inputBarReservePx
            lastVisible.index >= lastIndex &&
                (lastVisible.offset + lastVisible.size) <= safeBottom + AUTO_SCROLL_TOLERANCE_PX
        }
    }

    LaunchedEffect(pointerDown, userScrollGesture, nestedFling, listState.isScrollInProgress) {
        if (!pointerDown && userScrollGesture && !nestedFling && !listState.isScrollInProgress) {
            delay(150)
            userScrollGesture = false
            followBottom = isAtBottom
        }
    }

    // The display threshold of the back button: only the one or two frames where "not at the bottom" will cause the flow to increase (the calibration loop has not yet pulled the viewport back)
    // is also considered to be off the bottom, and the button flashes accordingly. It is required to be more than half the viewport from the bottom, and it will only appear when the user actually scrolls up to see the history.
    // messagesReady / messages.isEmpty() and totalItemsCount are two sides of the same coin: layoutInfo is
    // The product of "last layout pass", LazyColumn will not automatically be uninstalled (empty session WelcomeState, loading placeholder)
    // Clear - After scrolling through the history of an old session, switch to an empty session, and the remaining layout will make the button hang over the new session. totalItemsCount and then intercept
    // "The new list has not been retested according to the current message" (the layoutInfo is still from the old session before the layout starts).
    val isFarFromBottom by remember(inputBarReservePx, messagesReady, messages.size, chatItems.size) {
        derivedStateOf {
            if (!messagesReady || messages.isEmpty()) return@derivedStateOf false
            if (!listState.canScrollForward) return@derivedStateOf false
            val layout = listState.layoutInfo
            val lastVisible = layout.visibleItemsInfo.lastOrNull()
                ?: return@derivedStateOf false
            if (layout.totalItemsCount != chatItems.size + 1) return@derivedStateOf false
            if (lastVisible.index < layout.totalItemsCount - 1) return@derivedStateOf true
            val safeBottom = layout.viewportEndOffset - inputBarReservePx
            (lastVisible.offset + lastVisible.size) - safeBottom > layout.viewportEndOffset / 2
        }
    }

    // User starts dragging: Stop following. If it reaches the bottom when you let go, it will resume following.
    // Extra: The content continues to grow during streaming output, and the user may be "topped" off the bottom after letting go——
    // Use snapshotFlow { isAtBottom } to continuously monitor. As long as it slides to the bottom, it will resume following.
    // meets the requirement of "automatically continuing to follow when scrolling to the bottom during streaming".
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start -> followBottom = false
                is DragInteraction.Stop, is DragInteraction.Cancel -> {
                    // Delay to determine whether to resume following after letting go: wait until the inertial rolling is stable,
                    // Avoid being pulled back immediately if you let go at the bottom but slide up with inertia.
                    scope.launch {
                        delay(150)
                        if (!userScrollGesture) followBottom = isAtBottom
                    }
                }
            }
        }
    }
    LaunchedEffect(listState) {
        snapshotFlow { isAtBottom && !userScrollGesture }.collect { atBottom ->
            if (atBottom) followBottom = true
        }
    }

    // Bottom positioning (sending messages, switching sessions): scroll directly to the anchor point - the target offset of scrollToItem is used
    // The bottom of the last item stops just above the floating layer (contentPadding is reserved. Scroll to this position and the list will appear.
    // Scrollable bottom, no need to rely on animation and gradual alignment).
    val snapToBottom: suspend () -> Unit = {
        val lastIndex = listState.layoutInfo.totalItemsCount - 1
        if (lastIndex >= 0) {
            // Scroll to the bottom of the list: the offset of scrollToItem will be clamped to maxScroll.
            // The bottom of the last item stops exactly at the bottom of contentPadding (= the upper edge of the floating layer is reserved), so there is no need to manually calculate the item height.
            listState.scrollToItem(lastIndex, Int.MAX_VALUE)
        }
    }

    // Anchor point resident calibration loop: anchor point = the bottom of the last content stops exactly on the upper edge of the floating layer (input box).
    // scrollToItem(last item, Int.MAX_VALUE) will be clamped to the scrollable bottom by LazyColumn
    // (reserve guarantee at the bottom of contentPadding), that is, the bottom of the last item stops at the upper edge of the floating layer,
    // This is mathematically true at any time - when there are enough messages, the last message will never fall under the input box.
    // and does not rely on the height assumption of "last visible item == last item" (the target will not be miscalculated when the height jumps).
    // Check the last visible item in each frame: the last content is pushed down by growth (super safe area at the bottom) or content is pushed out below the viewport
    // (The last visible item is not the last item, that is, it is lost), roll back to the anchor point; the height jump of md asynchronous parsing will also be in
    // The next frame is detected, and there is no signal and rendering misalignment.
    // Only calibrate downward: maintain the current position when the content becomes shorter (end of streaming, folding), avoiding "rolling back" and sawing.
    // reserve is passed through State: the following lambda is only created once, and if the local Int is captured directly, the bottom value of the first frame will always be used.
    val reservePxState = rememberUpdatedState(inputBarReservePx)
    val busyState = rememberUpdatedState(isBusy)
    val calibrateToAnchor: suspend () -> Unit = remember(listState) {
        {
            // No scrolling down space (the content does not fill the screen or has scrolled to the anchor point): the final content must be above the safe area and no calibration is required.
            if (followBottom && !userScrollGesture && listState.canScrollForward) {
                val layout = listState.layoutInfo
                val lastIndex = layout.totalItemsCount - 1
                if (lastIndex >= 0) {
                    val lastVisible = layout.visibleItemsInfo.lastOrNull()
                    val safeBottom = layout.viewportEndOffset - reservePxState.value
                    // The last item is pushed out from below the viewport (lost) or the bottom of the last content crosses the safe zone: roll back to the anchor point.
                    // When the user is browsing elsewhere, followBottom is already false and will not go here.
                    val lost = lastVisible == null || lastVisible.index < lastIndex
                    val pushedDown = lastVisible != null &&
                        lastVisible.offset + lastVisible.size > safeBottom + AUTO_SCROLL_TOLERANCE_PX
                    if (lost || pushedDown) listState.scrollToItem(lastIndex, Int.MAX_VALUE)
                }
            }
        }
    }

    // Calibrate frame by frame only when "following and content may still be moving". It turns out to be unconditional while(true), followBottom If
    // is false, it will only continue and the frame callback will still be registered, which means that the main thread will wake up once every frame (idle time also consumes power).
    LaunchedEffect(listState, messagesReady) {
        if (!messagesReady) return@LaunchedEffect
        snapshotFlow { followBottom && (busyState.value || listState.isScrollInProgress) }
            .collectLatest { active ->
                if (active) {
                    while (true) {
                        withFrameNanos { }
                        calibrateToAnchor()
                    }
                } else {
                    // The content may not be stable at the moment you finish work (md asynchronous parsing often lags behind), so you need to go for a while before calling it a day.
                    val deadline = System.nanoTime() + CALIBRATE_TAIL_MS * 1_000_000L
                    while (System.nanoTime() < deadline) {
                        withFrameNanos { }
                        calibrateToAnchor()
                    }
                }
            }
    }

    // Content change signal bypass: Calibrate immediately when the number of texts/thoughts/messages changes, without waiting for the next frame——
    // complements the resident calibration loop, covering the gap of "no animation frames" to eliminate missing windows.
    LaunchedEffect(listState, messagesReady) {
        if (!messagesReady) return@LaunchedEffect
        snapshotFlow {
            Triple(streamingText?.length, streamingReasoning?.length, messages.size)
        }.collect { calibrateToAnchor() }
    }

    val sendMessage: () -> Unit = {
        val onboardingQuestion = profileQuestion
        val text = inputText.trim()
        if (onboardingQuestion != null) {
            // The empty-chat composer is answering the onboarding, not starting a chat.
            scope.launch {
                val advanced = if (onboardingQuestion.answerStyle == OnboardingAnswerStyle.CHOICE) {
                    profileViewModel.submitChoices()
                } else {
                    profileViewModel.submitText(text)
                }
                if (advanced) {
                    inputText = ""
                    viewModel.clearInputDraft()
                }
            }
        } else if ((text.isNotEmpty() || pendingAttachments.isNotEmpty()) && activeProvider == null) {
            // No provider/model yet: keep the text, explain the block inside the chat list.
            showNoProviderCard = true
            followBottom = true
            scope.launch {
                kotlinx.coroutines.delay(0)
                snapToBottom()
            }
        } else if (text.isNotEmpty() || pendingAttachments.isNotEmpty()) {
            val attachments = pendingAttachments
            val modelSupportsVision = activeModelMetadata?.supportsVision == true
            val promptAttachments = if (modelSupportsVision) attachments.filterNot { it.isImage } else attachments
            val modelRequest = appendAttachmentsToRequest(context, text, promptAttachments)
            val images = if (modelSupportsVision) attachments.toAgentImages() else emptyList()
            // Unified queuing: AI joins the queue when it is busy (it will automatically send the next one after the current round ends), and sends it directly when it is idle.
            // The slash command is executed separately in the ViewModel (before the agent workflow), so there is no need to distinguish it here.
            viewModel.enqueueAgentRequest(
                request = text,
                modelRequest = modelRequest,
                currentFile = currentFile,
                selectedCode = selectedCode,
                projectRoot = projectRoot,
                inputImages = images,
                inputAttachments = attachments.toAgentAttachments()
            )
            inputText = ""
            viewModel.clearInputDraft()
            pendingAttachments = emptyList()
            followBottom = true
            scope.launch {
                kotlinx.coroutines.delay(0)
                snapToBottom()
            }
        }
    }

    // Switch session/open search hit: Prioritize the target message, otherwise stick to the bottom and resume following.
    LaunchedEffect(currentSessionId, messagesReady, pendingScroll, chatItems) {
        if (!messagesReady) return@LaunchedEffect
        val pending = pendingScroll
        if (pending != null && pending.first == currentSessionId) {
            val index = chatItems.indexOfFirst { it.message.id == pending.second }
            if (index >= 0) {
                // Wait for one frame for LazyColumn to complete reorganization according to the new session, and then teleport to the target message.
                withFrameNanos { }
                followBottom = false
                listState.scrollToItem(index)
                positionedSession = currentSessionId
                viewModel.consumePendingScroll()
            } else if (!messagesState.hasMore) {
                // All messages have been loaded and still cannot be found (the messages may have been deleted): give up to avoid getting stuck in the waiting state.
                viewModel.consumePendingScroll()
            }
            return@LaunchedEffect
        }
        if (positionedSession != currentSessionId) {
            // Wait for one frame for LazyColumn to complete reorganization according to the new session, and then scroll to the anchor point (maxScroll).
            withFrameNanos { }
            snapToBottom()
            positionedSession = currentSessionId
            followBottom = true
        }
    }

    // After expanding/collapsing an item (tool card, tool group header) **does not do any active scrolling**: expand in place, collapse in place,
    // The viewport remains motionless; only bottom following is paused (automatically resumed by isAtBottom monitoring when the user scrolls back to the bottom).
    //
    // In the past, the viewport would be repositioned by "Let the bottom of the item show the safe area", and there would also be a "ScrollToItem if the item is completely invisible" The secret of
    // ; when the card is higher than one screen, the target calculated by the former is clamped to 0, and the latter simply pushes the item to the top of the viewport - both paths will make
    // The clicked line jumps to the top (it occurs with probability, depending on which frame the layout is stable at the moment of clicking). This beat ratio
    // "The bottom part is slightly blocked by the input box after expansion" is much more difficult to accept, so the entire repositioning logic is removed.
    val onToolItemToggled: () -> Unit = { followBottom = false }

    // Load more history near the top. Never use firstVisibleItemIndex as the effect key read during the combination:
    // In fling, the index changes every time it spans an item, which will reorganize the entire AIChatPanel function and make it all visible.
    // item reorganization is the main amplifier for fast scrolling frame drops (and thus fling compensation for jumps and twitches). Use it inside the coroutine instead
    // snapshotFlow observes index, the assembly does not read it at all.
    val latestMessagesState = rememberUpdatedState(messagesState)
    LaunchedEffect(listState, messagesReady) {
        if (!messagesReady) return@LaunchedEffect
        snapshotFlow { listState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .collect { index ->
                val ms = latestMessagesState.value
                if (index <= 3 && ms.hasMore && !ms.isLoadingMore) {
                    viewModel.loadMoreMessages()
                }
            }
    }

    val executionMode = settingsViewModel?.executionMode?.collectAsStateWithLifecycle()?.value
    val connectionState = settingsViewModel?.connectionState?.collectAsStateWithLifecycle()?.value
    val isRemote = executionMode == vyme.ai.agent.feature.settings.data.repository.ExecutionMode.REMOTE_SSH

    val markdownImageTransformer = remember(viewModel.fileAccess) {
        MarkdownImageTransformer(viewModel.fileAccess)
    }
    val imageViewerState = rememberImageViewerState()
    val viewerDecodeSpec = rememberViewerDecodeSpec()
    val chatImageLoad = remember(viewModel.fileAccess, viewerDecodeSpec) {
        chatImageLoader(viewModel.fileAccess, viewerDecodeSpec.maxEdge, viewerDecodeSpec.maxPixels)
    }

    // Click on the file card to open it with the system app: retrieval/copying needs to run on the IO thread (remote mode requires downloading), so the coroutine is injected here.
    val attachmentOpener = remember(viewModel.fileAccess, context) {
        AttachmentOpener { attachment ->
            scope.launch { openSentAttachment(context, attachment, viewModel.fileAccess) }
        }
    }

    // Render an item. The expanded content of the wheel head/tool group and the collapsed head use AnimatedVisibility in the same Composable
    // Overall expansion (instead of individual placement animations for each list item): Highly smooth expansion, content follows along, and the feel is a whole.
    @Composable
    fun RenderChatItem(item: ChatRenderItem) {
        val header = item.turnHeader
        val group = item.toolGroup
        val steps = item.stepMessages
        when {
            header != null -> Column(modifier = Modifier.fillMaxWidth()) {
                TurnCollapseHeader(
                    running = header.running,
                    durationMs = header.endMessageId?.let { taskDurations[it] },
                    expanded = header.expanded,
                    onToggle = {
                        viewModel.setTurnExpanded(header.key, !header.expanded)
                        onToolItemToggled()
                    }
                )
                // The first frame of a row shows the state that is remembered for the turn: a row
                // composed on entry opens or closes at once, and only a later change of the state
                // (the user tapping the header, or the run finishing) animates.
                val headerVisible = remember(header.key) { MutableTransitionState(header.expanded) }
                LaunchedEffect(header.key, header.expanded) {
                    if (headerVisible.targetState != header.expanded) headerVisible.targetState = header.expanded
                }
                AnimatedVisibility(
                    visibleState = headerVisible,
                    enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
                    exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        item.turnProcess.forEach { child -> RenderChatItem(child) }
                    }
                }
            }
            steps != null -> {
                val stepRunning = steps.any { it.id in runningToolIds || it.isToolRunning(null) }
                // Only the last call counts: the row shows the thinking glyph while that tool runs, and the earlier
                // tools keep their own status icon so a finished step does not light up again.
                val lastToolRunning = steps.lastOrNull()
                    ?.let { it.id in runningToolIds || it.isToolRunning(null) } == true
                ToolStepRow(
                    messages = steps,
                    running = stepRunning,
                    lastToolRunning = lastToolRunning,
                    onClick = { openStepKey = item.key }
                )
            }
            item.contentType == REASONING_CONTENT_TYPE -> {
                // The assistant’s thinking is extracted as a process item: the expanded state is handed over to the host for persistence, and the viewport drawn out/page cut and returned are still maintained.
                Box(Modifier.padding(horizontal = Spacing.lg)) {
                    ReasoningBubble(
                        text = item.message.reasoning.orEmpty(),
                        cache = markdownCache,
                        durationMs = reasoningDurations[item.message.id],
                        expandedOverride = reasoningOverrideSnapshot[item.message.id],
                        onExpandedChange = { viewModel.setReasoningExpanded(item.message.id, it) }
                    )
                }
            }
            group != null -> {
                ToolCallGroupHeader(
                    count = group.size,
                    running = group.any { it.id in runningToolIds || it.isToolRunning(null) },
                    expanded = item.groupExpanded,
                    onToggle = {
                        viewModel.setToolExpanded(item.key, !item.groupExpanded)
                        onToolItemToggled()
                    }
                )
                AnimatedVisibility(
                    visible = item.groupExpanded,
                    enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
                    exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
                ) {
                    Column {
                        group.forEach { member ->
                            // derivedStateOf isolate by id: the tool outputs a new list for each chunk in real time.
                            // Direct reading will cause all visible item combinations to fail and rerun; recalculation after covering one level will only affect
                            // The item whose text has really changed (the tool line being streamed).
                            val live by remember(member.id) {
                                derivedStateOf { runningTool.firstOrNull { it.messageId == member.id }?.text }
                            }
                            AgentMessageItem(
                                message = member,
                                showActions = member.id in actionableMessageIds,
                                liveOutput = live,
                                markdownCache = markdownCache,
                                onRewindClick = { viewModel.openRewindMenu(it) },
                                onMoreClick = { messageForMenu = it },
                                toolExpandedOverride = toolGroupOverrideSnapshot[member.id],
                                onToolExpandedChange = { isExpanded -> viewModel.setToolExpanded(member.id, isExpanded) },
                                onToolToggle = onToolItemToggled,
                                // When the group is expanded, the member rows are shrunk by one level to differentiate the level from the group header.
                                contentPadding = ToolGroupMemberPadding,
                                entryDelayMs = messageEntryDelays[member.id]
                            )
                        }
                    }
                }
            }
            else -> {
                val message = item.message
                // Same as above: Isolate real-time output subscriptions by id to avoid runningTool updating each chunk
                // Trigger the reorganization of all visible message items (the source of reorganization storm during streaming).
                val live by remember(message.id) {
                    derivedStateOf { runningTool.firstOrNull { it.messageId == message.id }?.text }
                }
                AgentMessageItem(
                    message = message,
                    showActions = message.id in actionableMessageIds,
                    liveOutput = live,
                    markdownCache = markdownCache,
                    contentSlice = item.slice,
                    isChunkHeader = item.isChunkHeader,
                    isChunkFooter = item.isChunkFooter,
                    reasoningVisible = item.reasoningVisible,
                    onRewindClick = { viewModel.openRewindMenu(it) },
                    onMoreClick = { messageForMenu = it },
                    toolExpandedOverride = toolGroupOverrideSnapshot[message.id],
                    onToolExpandedChange = { isExpanded -> viewModel.setToolExpanded(message.id, isExpanded) },
                    onToolToggle = onToolItemToggled,
                    reasoningDurationMs = reasoningDurations[message.id],
                    taskDurationMs = taskDurations[message.id],
                    turnUsage = turnUsages[message.id],
                    entryDelayMs = messageEntryDelays[message.id]
                )
            }
        }
    }

    // Liquid Glass: There is only one layer of backdrop for the entire page, and the title bar/input area/to-do floating layer are shared.
    // Avoid multiple full-screen captures from overwhelming the GPU and memory.
    val glassLayer = rememberChatGlassLayer()
    val glassLuminance = rememberGlassLuminance(glassLayer)
    // The floating title bar no longer occupies the layout height and is instead reserved by the contentPadding of the message list:
    // Status bar height + title bar content height (remote session has one more line of connection status).
    val density = LocalDensity.current
    val topReserveDp = with(density) {
        WindowInsets.statusBars.getTop(density).toDp()
    } + CHAT_HEADER_HEIGHT_DP.dp + 12.dp + (if (isRemote && connectionState != null) CHAT_HEADER_CONNECTION_ROW_DP.dp else 0.dp)

    // Lets user bubbles slide their action row away when the list scrolls.
    val listScrolling = remember(listState) { derivedStateOf { listState.isScrollInProgress } }

    CompositionLocalProvider(
        LocalMarkdownImageTransformer provides markdownImageTransformer,
        LocalImageViewer provides imageViewerState,
        LocalAttachmentOpener provides attachmentOpener,
        LocalChatListScrolling provides listScrolling
    ) {
        val stepSheetMessages = openStepKey?.let { key -> chatItems.firstOrNull { it.key == key }?.stepMessages }
        if (stepSheetMessages != null) {
            ChatStepsSheet(
                messages = stepSheetMessages,
                liveOutputOf = { id -> runningTool.firstOrNull { it.messageId == id }?.text },
                markdownCache = markdownCache,
                expandedOverrideOf = { id -> toolGroupOverrideSnapshot[id] },
                onToolExpandedChange = { id, expanded -> viewModel.setToolExpanded(id, expanded) },
                onDismiss = { openStepKey = null }
            )
        }
        Scaffold(
        containerColor = chatPageColor(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        Box(
            modifier = modifier
                .fillMaxSize()
                .padding(padding)
        ) {
        // Limit the width and centering of text columns on large screens: covering the entire width of the tablet will make a line of text too long and have bubbles spanning the entire screen, making it tiring to read.
        // Under a narrow window, readableContentMaxWidth() returns Dp.Unspecified, and widthIn does not generate any constraints.
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .widthIn(max = readableContentMaxWidth())
                .fillMaxSize()
        ) {
            // Content layer: The message list extends to the bottom of the screen, and the input box floats above it. The card can slide behind the input box when scrolling.
            // The only backdrop sampling: the glass in the title bar/input area/to-do floating layer all reads this layer.
            // Avoid multiple full-screen backdrop captures at the same time.
            Column(modifier = Modifier.fillMaxSize().glassBackdrop(glassLayer)) {
            Box(modifier = Modifier.weight(1f)) {
                if (!messagesReady) {
                    // Display the connection status placeholder when the remote mode connection is not ready to avoid flickering of blank or old workspace records
                    if (isRemote && connectionState != null && connectionState != vyme.ai.agent.feature.agent.domain.container.ConnectionState.CONNECTED) {
                        RemoteConnectingPlaceholder(state = connectionState)
                    } else if (showMessagesLoading) {
                        // Placeholder when the local mode library reading is slow: nothing was drawn here before, and the blank would flash first when switching sessions.
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            androidx.compose.material3.CircularProgressIndicator(
                                modifier = Modifier.size(24.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else if (messages.isEmpty()) {
                    // 0 = profile not read yet, 1 = onboarding, 2 = normal welcome.
                    val onboardingPhase = when (profileOnboarding) {
                        is PersonalOnboardingState.Active -> 1
                        PersonalOnboardingState.Unknown -> 0
                        PersonalOnboardingState.Completed -> 2
                    }
                    // Hold the last question while it fades out into the normal welcome, so the
                    // ending does not blink through an empty screen.
                    val activeOnboarding = profileOnboarding as? PersonalOnboardingState.Active
                    var lastOnboarding by remember { mutableStateOf(activeOnboarding) }
                    if (activeOnboarding != null) lastOnboarding = activeOnboarding

                    Crossfade(
                        targetState = onboardingPhase,
                        animationSpec = tween(320),
                        modifier = Modifier.fillMaxSize(),
                        label = "personal-onboarding"
                    ) { phase ->
                        when (phase) {
                            1 -> lastOnboarding?.let { onboarding ->
                                PersonalOnboardingWelcome(
                                    state = onboarding,
                                    bottomReserve = with(LocalDensity.current) { inputBarReservePx.toDp() },
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            2 -> WelcomeState(
                                bottomReserve = with(LocalDensity.current) { inputBarReservePx.toDp() },
                                modifier = Modifier.fillMaxSize()
                            )
                            // A stored profile is read in milliseconds: keep the screen empty
                            // instead of flashing "Say hello" right before the first question.
                            else -> Unit
                        }
                    }

                    // Empty chat: the card sits at the bottom of the content area, above the composer.
                    if (showNoProviderCard) {
                        NoProviderCard(
                            onOpenProviders = onNavigateToSettings,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(horizontal = Spacing.lg)
                                .padding(
                                    bottom = with(LocalDensity.current) { inputBarReservePx.toDp() } + Spacing.sm
                                )
                        )
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .nestedScroll(userScrollConnection)
                            .pointerInput(listState) {
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                    pointerDown = true
                                    try {
                                        do {
                                            val event = awaitPointerEvent(PointerEventPass.Final)
                                        } while (event.changes.any { it.pressed })
                                    } finally {
                                        pointerDown = false
                                    }
                                }
                            },
                        // No side padding on the list: tool rows must bleed edge to edge (full-width ripple),
                        // every other item adds its own Spacing.lg margin.
                        contentPadding = PaddingValues(
                            start = 0.dp,
                            end = 0.dp,
                            // Put the first message under the floating title bar (and the to-do floating layer below the title bar) on the first screen;
                            // Content passes behind the glass after scrolling
                            top = topReserveDp + Spacing.md +
                                (if (todoOverlayVisible) CHAT_TODO_BAR_RESERVE_DP.dp else 0.dp),
                            bottom = with(LocalDensity.current) { inputBarReservePx.toDp() }
                        )
                    ) {
                        itemsIndexed(chatItems, key = { _, item -> item.key }, contentType = { _, item -> item.contentType }) { index, item ->
                            // Fade + slide entries in and animate the placement of the rest, so a new tool/step lands
                            // smoothly instead of snapping the list to its new height. An item that was already
                            // shown keeps its final state: scrolling back and forth never replays the fade.
                            val animateEntry = remember(item.key) {
                                if (item.key in enteredItemKeys) false else {
                                    enteredItemKeys += item.key
                                    true
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .animateItem(
                                        // No automatic fade-in: a row that comes back after scrolling past
                                        // must show at once. The first appearance animates below instead.
                                        fadeInSpec = null,
                                        fadeOutSpec = tween(160, easing = FastOutSlowInEasing),
                                        placementSpec = tween(CHAT_ITEM_ANIM_MS, easing = FastOutSlowInEasing)
                                    )
                                    // Rise in with the fade while the transcript fills.
                                    .then(
                                        itemEnterModifier(
                                            index = index,
                                            enabled = animateEntry,
                                            staggerMs = 18,
                                            durationMs = 200
                                        )
                                    )
                            ) {
                                RenderChatItem(item)
                            }
                        }
                        // Tail item: Thought bubbles and status tails are merged into the same permanently mounted item, and neither is added or deleted according to status.
                        // If totalItemsCount suddenly increases or decreases when thinking about the start/end or streaming start/end, LazyColumn will
                        // firstVisibleItemIndex clamps downward → the viewport jumps up (original cause of old symptom 2). The number of items is always 1,
                        // anchor will not be clamped: the thought bubble will be rendered during showReasoning (with internal folding), otherwise it will be empty;
                        // When tailKind is NONE, the tail is an empty Box (0 height). After the flow ends and is dropped into the library, the new message will be posted to the bottom following the effect.
                        //
                        // Streaming status (streamingText/streamingReasoning/retained buffer/drop in place determination/
                        // typewriter advance/tailKind) are all calculated and subscribed within this itemContent: these values are output for each
                        // chunks are changing. If read in the AIChatPanel function body or LazyListScope content, the model changes every time.
                        // Vomiting once will completely reorganize the entire panel (the main amplifier that drops frames during streaming); after converging here, it will fail
                        // The scope is only this item, and all other items are skipped.
                        if (showNoProviderCard) {
                            item(key = "__no_provider__", contentType = "no_provider") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .animateItem(
                                            fadeInSpec = tween(CHAT_ITEM_ANIM_MS, easing = FastOutSlowInEasing),
                                            fadeOutSpec = tween(160, easing = FastOutSlowInEasing),
                                            placementSpec = tween(CHAT_ITEM_ANIM_MS, easing = FastOutSlowInEasing)
                                        )
                                ) {
                                    NoProviderCard(
                                        onOpenProviders = onNavigateToSettings,
                                        modifier = Modifier
                                            .padding(horizontal = Spacing.lg)
                                            .padding(bottom = Spacing.sm)
                                    )
                                }
                            }
                        }
                        item(key = "__active__", contentType = "tail") {
                            // Buffer retention: During the period when streaming has just ended and the database has not completed dispatching (the end of messages is still
                            // USER/TOOL message), continue to retain the complete text and thoughts of this round to support the bottom bubble and completely eliminate it
                            // "I was about to finish typing and suddenly the entire paragraph evaporated and disappeared (blank flashback)" or "the thinking block suddenly disappeared and appeared again"; The end of
                            // messages is cleared immediately after officially accepting this round of assistant messages.
                            // rememberSaveable: This item will be retained after it rolls out of the viewport and is disposed, and will remain when it is slid back.
                            var retainedStreamingText by rememberSaveable { mutableStateOf<String?>(null) }
                            var retainedStreamingReasoning by rememberSaveable { mutableStateOf<String?>(null) }
                            LaunchedEffect(currentSessionId) {
                                retainedStreamingText = null
                                retainedStreamingReasoning = null
                            }
                            val lastMsg = messages.lastOrNull()
                            // Whether this round of assistant messages have been officially rendered in the message list:
                            // Only if the last message is ASSISTANT and the text matches the thinking prefix, it means that the output of this round has been added to the messages list.
                            val isAssistantSettled = lastMsg?.role == MessageRole.ASSISTANT && run {
                                val currentText = streamingText ?: retainedStreamingText
                                val currentReasoning = streamingReasoning ?: retainedStreamingReasoning
                                val textSettled = if (currentText.isNullOrBlank()) {
                                    true
                                } else {
                                    val prefix = currentText.trimStart().take(20)
                                    prefix.isEmpty() || lastMsg.content.trimStart().startsWith(prefix)
                                }
                                val reasoningSettled = if (currentReasoning.isNullOrBlank()) {
                                    true
                                } else {
                                    val prefix = currentReasoning.trimStart().take(20)
                                    prefix.isEmpty() || (lastMsg.reasoning?.trimStart()?.startsWith(prefix) == true)
                                }
                                textSettled && reasoningSettled
                            }
                            LaunchedEffect(streamingText, isAssistantSettled) {
                                val st = streamingText
                                if (st != null && st.hasVisibleContent()) {
                                    retainedStreamingText = st
                                } else if (isAssistantSettled) {
                                    retainedStreamingText = null
                                }
                            }
                            LaunchedEffect(streamingReasoning, isAssistantSettled) {
                                val sr = streamingReasoning
                                if (sr != null && sr.hasVisibleContent()) {
                                    retainedStreamingReasoning = sr
                                } else if (isAssistantSettled) {
                                    retainedStreamingReasoning = null
                                }
                            }
                            val displayStreamingText = if (isAssistantSettled) null else (streamingText ?: retainedStreamingText)
                            val showStreaming = displayStreamingText?.hasVisibleContent() == true

                            val displayStreamingReasoning = if (isAssistantSettled) null else (streamingReasoning ?: retainedStreamingReasoning)
                            val reasoning = displayStreamingReasoning
                            val showReasoning = reasoning?.hasVisibleContent() == true

                            // Typewriter rendering progress: progress internally by rememberTypewriterStreamingText
                            // rememberSaveable, roll out of the viewport and come back to continue playing. Hold the entire object: The
                            // settled flag is used to tell MarkdownContent "still typing" → parse throttling + not writing to the cache.
                            val typewriter = rememberTypewriterStreamingText(
                                text = displayStreamingText ?: "",
                                active = streamingText != null,
                                sessionKey = currentSessionId
                            )
                            val typewriterRenderText = typewriter.text
                            // The thinking process is the same as that of a typewriter: it shares the same rate adaptive logic as the reply text.
                            // When the text starts to be output (streamingText is not empty), it is deemed as the end of thinking: the thinking typewriter ends immediately,
                            // Avoid typing the text slowly while thinking about it before you finish typing it.
                            val typewriterReasoningText = rememberTypewriterStreamingText(
                                text = displayStreamingReasoning ?: "",
                                active = streamingReasoning != null && streamingText == null,
                                sessionKey = currentSessionId
                            ).text

                            // Busy status indicator: Displayed when there is no text/thought streaming output, not compressing, pop-up window without permission, or query pending.
                            // When the tool is executing or the model is preparing the tool, the copy will be dynamically presented by thinkingLabel into the corresponding scene (such as "Reading file");
                            // When there is neither flow nor specific tools, the bottom screen displays "Thinking".
                            // In Chat mode a running tool is drawn inside its step row (with the thinking glyph and the
                            // running copy), so the generic thinking tail below would be a second, duplicate row.
                            val runningToolInLastStep = appMode == AppMode.CHAT && chatItems.lastOrNull()?.let { last ->
                                val stepTool = last.stepMessages?.lastOrNull()
                                val toolRow = last.message.takeIf { it.role == MessageRole.TOOL }
                                val tool = stepTool ?: toolRow
                                tool != null && (tool.id in runningToolIds || tool.isToolRunning(null))
                            } == true
                            val showThinking = !showReasoning && !showStreaming && !isCompacting && isBusy &&
                                pendingPermission == null && pendingQuestion == null && !runningToolInLastStep
                            val showRetrying = retryState != null && isBusy && !isCompacting && !showStreaming && !showReasoning
                            val showKeySwitched = keySwitchState != null && isBusy && !isCompacting && !showStreaming && !showReasoning
                            val tailKind = when {
                                showStreaming -> TailKind.STREAMING
                                isCompacting -> TailKind.COMPACTING
                                showKeySwitched -> TailKind.KEY_SWITCHED
                                showRetrying -> TailKind.RETRYING
                                showThinking -> TailKind.THINKING
                                else -> TailKind.NONE
                            }
                            Column(modifier = Modifier.padding(horizontal = Spacing.lg)) {
                                if (showReasoning) {
                                    // Streaming real-time: closed by default, the folded line scrolls with the line being written; click to read the full text
                                    val reasoningLive = reasoningTiming != null && reasoningTiming?.second == null &&
                                        !showStreaming && preparingTool == null
                                    ReasoningBubble(
                                        text = typewriterReasoningText,
                                        cache = markdownCache,
                                        showTimer = reasoningLive,
                                        durationMs = reasoningTiming?.let { (start, end) -> end?.minus(start) },
                                        timerStartMs = reasoningTiming?.first,
                                        preRendered = true,
                                        sessionKey = currentSessionId,
                                        live = reasoningLive,
                                    )
                                }
                                when (tailKind) {
                                    TailKind.THINKING -> ThinkingBubble(label = thinkingLabel)
                                    TailKind.STREAMING -> StreamingBubble(
                                        text = typewriterRenderText,
                                        cache = markdownCache,
                                        // Typewriter is not tied up = During streaming: Markdown parsing is incrementally throttled, and intermediate snapshots are not entered into LRU
                                        streaming = !typewriter.settled
                                    )
                                    TailKind.COMPACTING -> CompactionProgressBubble()
                                    TailKind.RETRYING -> {
                                        val rs = retryState
                                        if (rs != null) RetryingBubble(rs.attempt, rs.maxRetries, rs.error) else Box(Modifier)
                                    }
                                    TailKind.KEY_SWITCHED -> {
                                        val ks = keySwitchState
                                        if (ks != null) KeySwitchedBubble(ks.newIndex, ks.total) else Box(Modifier)
                                    }
                                    TailKind.NONE -> Box(Modifier)
                                }
                            }
                        }
                    }
                }
            }
            } // End of content layer

            // Task to-do (display position = below the title bar): It is the same "floating glass layer" as the title bar, with the same width and horizontal margins.
            // Just below the title bar. The default single-line summary (x/y completed + ongoing tasks), click to expand and cover the message as a floating layer.
            // No longer occupies the layout height of the message flow (the old version is embedded in the content layer and cannot hold up the glass, and the width and title bar are not aligned).
            if (todoBelowTitleBar && currentTodoItems.isNotEmpty()) {
                TodoDashboardBar(
                    items = currentTodoItems,
                    sessionId = currentSessionId.orEmpty(),
                    // Mutually exclusive collapse only "other": Collapse to-do when the authorization/inquiry/planning panel appears or the keyboard pops up.
                    // must not count itself todoExpanded into forceCollapse - that would cause
                    // The endless loop of "expand → report → forced collapse → reset → expand again" (symptoms: unable to expand, flashing like crazy when returning to the page).
                    forceCollapse = pendingPermission != null || pendingQuestion != null ||
                        planApproval != null || imeVisible,
                    onExpandedChange = { todoExpanded = it },
                    glassBackdrop = glassLayer,
                    glassLuminance = { glassLuminance.luminance },
                    glassContentColor = glassLuminance.contentColor,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .widthIn(max = readableContentMaxWidth())
                        .padding(start = Spacing.xs, end = Spacing.xs, top = topReserveDp + 8.dp)
                )
            }

            // Floating glass title bar: It is no longer Scaffold’s topBar (that will permanently deduct a piece of height),
            // Instead, it is stacked on top of the message list; the list only uses contentPadding to reserve the first screen space, and the content passes through the glass when scrolling.
            ChatHeader(
                sessionTitle = sessionTitle,
                titleSessionKey = currentSessionId,
                titleRewriteToken = viewModel.aiTitleRewriteToken,
                modelName = activeProvider?.effectiveModel,
                inputTokens = sessionInputTokens,
                outputTokens = sessionOutputTokens,
                onOpenDrawer = {
                    keyboardController?.hide()
                    onOpenDrawer()
                },
                onNewChat = { viewModel.newSession() },
                onOpenTools = { showToolsSheet = true },
                currentMode = currentMode,
                onToggleMode = { viewModel.setSessionMode(it) },
                connectionState = connectionState?.takeIf { isRemote },
                showMenuButton = showMenuButton,
                toolsActive = showToolsSheet || terminalActive || gitActive || browserActive,
                toolsMenu = {
                    if (showToolsSheet) {
                        ChatToolsMenu(
                            isAndroidProject = currentWorkspace?.path?.let { ProjectKindDetector.isAndroidProject(it) } == true,
                            isPinned = currentSession?.isPinned == true,
                            onRenameChat = {
                                showToolsSheet = false
                                if (currentSession != null) showRenameChatDialog = true
                            },
                            onTogglePinChat = {
                                showToolsSheet = false
                                currentSessionId?.let { viewModel.togglePinSession(it) }
                            },
                            onExportChat = {
                                showToolsSheet = false
                                pendingExportChatId = currentSessionId
                                val safeTitle = (currentSession?.title ?: "chat")
                                    .replace(Regex("[^\\w\\u4e00-\\u9fa5\\-]"), "_")
                                chatExportLauncher.launch("vyme-session-$safeTitle-${System.currentTimeMillis()}.tar.gz")
                            },
                            onAppConfigurations = {
                                showToolsSheet = false
                                onAppConfigurations()
                            },
                            onBuildApk = {
                                showToolsSheet = false
                                onBuildApk()
                            },
                            onBrowser = {
                                showToolsSheet = false
                                onNavigateToBrowser()
                            },
                            onGit = {
                                showToolsSheet = false
                                onNavigateToGit()
                            },
                            onNetwork = {
                                showToolsSheet = false
                                onNavigateToNetwork()
                            },
                            onCredentials = {
                                showToolsSheet = false
                                onNavigateToCredentials()
                            },
                            onDismiss = { showToolsSheet = false }
                        )
                    }
                },
                glassBackdrop = glassLayer,
                glassLuminance = { glassLuminance.luminance },
                glassContentColor = glassLuminance.contentColor,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .widthIn(max = readableContentMaxWidth())
            )

            // Suspended layer: error bubble/panel/input box (the mask is inside the ChatInputBar and moves up with the keyboard)
            val floatingPanelAlpha by animateFloatAsState(
                targetValue = if (listState.isScrollInProgress) 0.4f else 1f,
                animationSpec = tween(200),
                label = "floating-panel-alpha"
            )
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    // The actual height of the measured floating layer is used as a scrolling blank, and the banner/panel/input box does not block the last line in any form.
                    .onGloballyPositioned { if (it.size.height > 0) floatingLayerHeightPx = it.size.height }
            ) {
            Box(modifier = Modifier.fillMaxWidth().graphicsLayer { alpha = floatingPanelAlpha }) {
                StatusBanner(state = agentState)
            }

            // During the exit animation, uploadingCount has been reset to zero. Direct reading will fade out "Uploading 0 files".
            // Like StatusBanner, it uses non-empty memory value to exit.
            val lastUploadingCount = rememberLastNonNull(uploadingCount.takeIf { it > 0 })
            AnimatedVisibility(
                visible = uploadingCount > 0,
                modifier = Modifier.graphicsLayer { alpha = floatingPanelAlpha },
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                lastUploadingCount?.let { UploadingBanner(count = it) }
            }

            val questionForPanel = rememberLastNonNull(pendingQuestion)
            AnimatedVisibility(
                visible = pendingQuestion != null,
                modifier = Modifier.graphicsLayer { alpha = floatingPanelAlpha },
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                questionForPanel?.let { question ->
                    AskUserQuestionPanel(
                        question = question,
                        onConfirm = { answer -> viewModel.resolveUserQuestion(question.id, answer) },
                        onSkip = { viewModel.resolveUserQuestion(question.id, UserQuestionAnswer(emptyList())) },
                        forceCollapse = dashboardCollapseActive
                    )
                }
            }

            val planForPanel = rememberLastNonNull(planApproval)
            AnimatedVisibility(
                visible = planApproval != null,
                modifier = Modifier.graphicsLayer { alpha = floatingPanelAlpha },
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                planForPanel?.let { state ->
                    PlanApprovalPanel(
                        state = state,
                        onApprove = { viewModel.approvePlanAndBuild() },
                        onRefine = { viewModel.refinePlan() },
                        forceCollapse = dashboardCollapseActive
                    )
                }
            }

            ChatInputBar(
                value = inputText,
                onValueChange = { inputText = it; viewModel.updateInputDraft(it) },
                onSend = sendMessage,
                enterToSend = settingsViewModel?.enterToSend?.collectAsStateWithLifecycle()?.value ?: false,
                onStop = { viewModel.stopAgent() },
                isBusy = isBusy,
                workspaceViewModel = workspaceViewModel,
                hasRunningSessions = { viewModel.hasRunningSessionsInCurrentWorkspace() },
                onSwitchWorkspaceConfirmed = { viewModel.stopAllAndCloseTerminal() },
                onCreateProject = onCreateProject,
                activeProvider = activeProvider,
                providers = providers,
                modelMetadata = modelMetadata,
                onSelectModel = { p, m ->
                    viewModel.setSessionProviderModel(p, m)
                },
                currentMode = currentMode,
                onToggleMode = { viewModel.setSessionMode(it) },
                reasoningEffort = reasoningEffort,
                onReasoningEffortChange = { viewModel.setSessionReasoningEffort(it) },
                pendingAttachments = pendingAttachments,
                onRemoveAttachment = ::removePendingAttachment,
                canUploadFiles = canUploadFiles,
                canUploadImages = canUploadImages,
                onUploadFile = { filePicker.launch(arrayOf("*/*")) },
                onUploadImage = {
                    imagePicker.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                },
                onTakePhoto = ::takePhoto,
                slashCommands = slashCommands,
                queuedRequests = queuedRequests,
                onRemoveQueued = { viewModel.removeQueuedRequest(it) },
                onMoveQueued = { from, to -> viewModel.moveQueuedRequest(from, to) },
                onEditQueued = { queuedEditing = it },
                onInterjectQueued = { viewModel.interjectQueuedRequest(it) },
                dashboardState = currentDashboardState,
                // When it is only "above the message bar", the to-do is rendered by the input bar; when it is below the title bar, it is rendered separately above it, and it is not rendered when it is closed.
                todoItems = if (todoAboveInputBar) currentTodoItems else emptyList(),
                glassBackdrop = glassLayer,
                glassLuminance = { glassLuminance.luminance },
                sessionId = currentSessionId.orEmpty(),
                onTodoExpandedChange = { todoExpanded = it },
                forceCollapseDashboard = pendingPermission != null || pendingQuestion != null || planApproval != null || imeVisible,
                onDashboardExpandedChange = { dashboardExpanded = it },
                onRefreshDashboard = {
                    activeProvider?.let {
                        val context = buildDashboardContext(refreshReason = "manual")
                        settingsViewModel?.refreshProviderDashboard(it, context = context, force = true)
                    }
                },
                onRefreshDashboardByButton = {
                    activeProvider?.let {
                        val context = buildDashboardContext(refreshReason = "button")
                        settingsViewModel?.refreshProviderDashboard(it, context = context, force = true)
                    }
                },
                tokenEstimated = contextUsages[currentSessionId]?.estimated == true,
                tokenProgress = run {
                    val contextLimit = activeModelMetadata?.let {
                        vyme.ai.agent.feature.settings.domain.model.ModelContextPolicy.effectiveInputBudget(it)
                    } ?: 0
                    val usage = contextUsages[currentSessionId]?.takeIf { sessionLastInputTokens > 0 || isBusy }
                    if (contextLimit > 0) {
                        (usage?.inputTokens ?: sessionLastInputTokens).toFloat() / contextLimit
                    } else 0f
                },
                isScrolling = listState.isScrollInProgress,
                onBarTopInWindowPx = { inputBarTopInWindowPx = it },
                forceOpenModelSheet = onboardingStep == OnboardingStep.SIMULATE_CHOOSE_MODEL,
                forceExpanded = onboardingStep != null || profileQuestion != null,
                onSelectModelInOnboarding = onSelectModelInOnboarding,
                onModelSheetDismiss = onDismissModelSheetInOnboarding,
                placeholder = profileQuestion
                    ?.takeIf { it.answerStyle == OnboardingAnswerStyle.TEXT && it.placeholderRes != 0 }
                    ?.let { stringResource(it.placeholderRes) },
                selectionMode = profileQuestion?.answerStyle == OnboardingAnswerStyle.CHOICE,
                selectionSlot = {
                    val question = profileQuestion
                    if (question != null) {
                        PersonalOnboardingChoices(
                            question = question,
                            selected = profileChoices,
                            onToggle = profileViewModel::toggleChoice
                        )
                    }
                },
                selectionSendEnabled = profileQuestion?.answerStyle == OnboardingAnswerStyle.CHOICE &&
                    profileChoices.isNotEmpty(),
                // Onboarding hides the tools; they unfold once the profile is complete.
                toolsVisible = profileOnboarding is PersonalOnboardingState.Completed,
                modifier = Modifier
                    .fillMaxWidth()
                    .onboardingTarget(OnboardingStep.SEND_MESSAGE)
            )
            } // End of suspension layer

            // The distance between the actual top edge of the input box and the bottom of the screen: the floating layer also contains a 110dp fade mask,
            // Directly taking the total height of the floating layer will cause the authorization pop-up window/shortcut button to hang at the height of the expanded state. The window coordinates at the top of the input box are used here.
            val windowHeightPx = LocalView.current.height
            val barTopOffsetPx = if (inputBarTopInWindowPx > 0 && windowHeightPx > 0) {
                (windowHeightPx - inputBarTopInWindowPx).coerceAtLeast(0)
            } else {
                floatingLayerHeightPx
            }

            // Floating authorization pop-up window: independent of the bottom column layout flow, close to the top edge of the current input box (collapse/expansion follows),
            // Avoid increasing the height of the bottom bar and causing the message list to be pushed up.
            // When the user slides up and down the message list, the transparency will be weakened without blocking the reading line of sight.
            val permissionForPanel = rememberLastNonNull(pendingPermission)
            // One bottom column owns both floating panels: the Chat cap warning sits directly above the permission
            // panel when both are visible, and neither of them pushes the message list up.
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(bottom = with(LocalDensity.current) { barTopOffsetPx.toDp() } + Spacing.xs)
            ) {
                AnimatedVisibility(
                    visible = showChatCapBanner,
                    enter = fadeIn(tween(200)) + slideInVertically(tween(200)) { it / 4 },
                    exit = fadeOut(tween(150)) + slideOutVertically(tween(150)) { it / 4 }
                ) {
                    Column {
                        ChatModeToolCapBanner(
                            usedCalls = chatTurnToolCalls,
                            maxCalls = ChatModeLimits.MAX_TOOL_CALLS_PER_TURN,
                            onSwitchToCode = { viewModel.setAppMode(AppMode.CODE) },
                            onDismiss = { chatCapBannerDismissed = true }
                        )
                        // Gap only while the permission panel is below it, otherwise the strip floats on its own.
                        if (pendingPermission != null) Spacer(Modifier.height(Spacing.xs))
                    }
                }
                AnimatedVisibility(
                    visible = pendingPermission != null,
                    enter = fadeIn(tween(220)) +
                            slideInVertically(tween(220)) { it / 3 } +
                            scaleIn(initialScale = 0.96f, animationSpec = tween(220)),
                    exit = fadeOut(tween(160)) +
                           slideOutVertically(tween(160)) { it / 3 } +
                           scaleOut(targetScale = 0.96f, animationSpec = tween(160))
                ) {
                    permissionForPanel?.let { request ->
                        ToolPermissionPanel(
                            request = request,
                            onChoice = { choice -> viewModel.resolveToolPermission(request.id, choice) },
                            sessionTitle = pendingPermissionSessionTitle,
                            forceCollapse = dashboardCollapseActive,
                            isScrolling = listState.isScrollInProgress
                        )
                    }
                }
            }

            // The fast scroll button is permanent: the file icon is displayed when idle; when the user scrolls (and is far from the bottom), it smoothly switches to the "back to bottom" arrow.
            // Stop scrolling and stay for a while before changing back to the file icon. Hide the authorization pop-up window immediately when it appears to avoid blocking the authorization panel.
            var fastScrollLingering by remember { mutableStateOf(false) }
            LaunchedEffect(listState.isScrollInProgress) {
                if (listState.isScrollInProgress) {
                    fastScrollLingering = true
                } else if (fastScrollLingering) {
                    delay(FAST_SCROLL_LINGER_MS)
                    fastScrollLingering = false
                }
            }
            // The shortcut button also hides while the cap warning is up: the warning is wide and both would collide.
            if (pendingPermission == null && !showChatCapBanner) {
                ScrollToBottomButton(
                    showScrollIcon = fastScrollLingering && isFarFromBottom,
                    onFilesClick = onOpenFiles,
                    onScrollClick = {
                        followBottom = true
                        scope.launch { snapToBottom() }
                    },
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = Spacing.lg)
                        .padding(bottom = with(LocalDensity.current) { (barTopOffsetPx + FLOATING_LAYER_GAP_DP.toPx()).toDp() })
                )
            }

            targetRewindMessageId?.let { targetId ->
                val targetMsg = messages.find { it.id == targetId }
                RewindOptionsBottomSheet(
                    promptSnippet = targetMsg?.content ?: "",
                    onOptionSelected = { option ->
                        viewModel.executeRewindOption(targetId, option) { text, attachments ->
                            inputText = text
                            pendingAttachments = attachments.map { it.toPendingAttachment() }
                        }
                    },
                    onDismissRequest = { viewModel.dismissRewindMenu() }
                )
            }

            messageForMenu?.let { message ->
                val clipboard = LocalClipboard.current
                val copyScope = rememberCoroutineScope()
                MessageActionsBottomSheet(
                    message = message,
                    onDismiss = { messageForMenu = null },
                    onEditClick = { editingMessage = message },
                    onCopyClick = {
                        copyScope.launch {
                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("message", message.content)))
                        }
                    },
                    onDeleteClick = { viewModel.deleteMessage(message.id) }
                )
            }

            editingMessage?.let { message ->
                EditMessageDialog(
                    initialText = message.content,
                    onDismiss = { editingMessage = null },
                    onConfirm = { newContent ->
                        viewModel.updateMessageContent(message.id, newContent)
                        editingMessage = null
                    }
                )
            }

            queuedEditing?.let { req ->
                EditMessageDialog(
                    initialText = req.request,
                    onDismiss = { queuedEditing = null },
                    onConfirm = { newContent ->
                        viewModel.updateQueuedRequest(req.id, newContent)
                        queuedEditing = null
                    }
                )
            }

            if (showRenameChatDialog) {
                val chat = currentSession
                if (chat == null) {
                    showRenameChatDialog = false
                } else {
                    ChatRenameDialog(
                        title = vyme.ai.agent.feature.agent.domain.session.SessionUseCase.displayTitle(chat.title),
                        onConfirm = { newTitle ->
                            viewModel.renameSession(chat.id, newTitle)
                            showRenameChatDialog = false
                        },
                        onDismiss = { showRenameChatDialog = false }
                    )
                }
            }
        }
        }
    }

        // Dialogs are separate windows and do not take up parent layout size; mounting them after the Scaffold lets them cover the whole screen — under the tablet two-pane layout they cover the whole screen rather than just the chat column, and they are not pushed under the global background watermark that MainActivity draws on top.
        ImageViewerHost(state = imageViewerState, load = chatImageLoad)
    }
}

/**
 * Remember the last non-null value for [AnimatedVisibility]’s exit animation to continue rendering old content.
 *
 * Use a normal object instead of [androidx.compose.runtime.MutableState] to hold: here only the last value needs to be retained across reorganizations,
 * does not need to trigger reorganization on its own (the source value change itself will reorganize the read point), but entering the snapshot system will cause one more invalid reorganization.
 */
@Composable
internal fun <T : Any> rememberLastNonNull(value: T?): T? {
    val holder = remember { LastNonNullHolder<T>() }
    if (value != null) holder.value = value
    return holder.value
}

private class LastNonNullHolder<T : Any>(var value: T? = null)

/**
 * Scheduler for tool card entry animation: decide which messages should be broadcast and how long they should be staggered.
 *
 * The criterion is "newly added to the end of the scheduler's duration", not "timestamp within N seconds from now"——
 * When the latter switches pages and returns, the batch of messages still within the time window will be judged as new messages, and the animation will be replayed.
 * When called for the first time, all messages already in the list will be recorded as stock; the history loaded by page up is older than the maximum timestamp seen.
 * is also not admitted. When the session is switched, the entire scheduler is rebuilt, and the existing messages of the new session are not entered.
 */
private class MessageEntryScheduler {
    private val seen = mutableSetOf<String>()
    private val delays = mutableMapOf<String, Long>()
    private var initialized = false
    private var maxSeenTimestamp = Long.MIN_VALUE

    /** Returns "Message id → Entry delay (ms)"; messages not in the table are displayed directly. */
    fun schedule(messages: List<AgentUIMessage>): Map<String, Long> {
        if (!initialized) {
            initialized = true
            messages.forEach { seen += it.id }
            maxSeenTimestamp = messages.maxOfOrNull { it.timestamp } ?: Long.MIN_VALUE
            return emptyMap()
        }
        var consecutive = 0
        for (message in messages) {
            if (message.id in seen) {
                consecutive = 0
                continue
            }
            seen += message.id
            val appendedAtTail = message.timestamp >= maxSeenTimestamp
            maxSeenTimestamp = maxOf(maxSeenTimestamp, message.timestamp)
            if (appendedAtTail && message.role == MessageRole.TOOL) {
                delays[message.id] = (consecutive * MESSAGE_ENTRY_STAGGER_MS)
                    .coerceAtMost(MESSAGE_ENTRY_MAX_STAGGER_MS)
                consecutive++
            } else {
                consecutive = 0
            }
        }
        return delays.toMap()
    }
}

/** Quick scroll button: Default file icon (please wait for click prompts), switches to the bottom arrow when scrolling. */
@Composable
private fun ScrollToBottomButton(
    showScrollIcon: Boolean,
    onScrollClick: () -> Unit,
    onFilesClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 6.dp,
        modifier = modifier
            .size(SCROLL_TO_BOTTOM_BTN_SIZE.dp)
            .clickable {
                if (showScrollIcon) onScrollClick() else onFilesClick()
            }
    ) {
        Box(contentAlignment = Alignment.Center) {
            androidx.compose.animation.AnimatedContent(
                targetState = showScrollIcon,
                contentAlignment = Alignment.Center,
                transitionSpec = {
                    (fadeIn(tween(220)) + scaleIn(tween(220), initialScale = 0.5f)) togetherWith
                        (fadeOut(tween(160)) + scaleOut(tween(160), targetScale = 0.5f))
                },
                label = "fast-scroll-icon"
            ) { arrow ->
                if (arrow) {
                    Icon(
                        imageVector = FeatherIcons.ArrowDown,
                        contentDescription = stringResource(R.string.common_scroll_to_bottom),
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(20.dp)
                    )
                } else {
                    Icon(
                        painter = painterResource(R.drawable.ic_fast_scroll_file),
                        contentDescription = stringResource(R.string.chat_files_shortcut),
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

