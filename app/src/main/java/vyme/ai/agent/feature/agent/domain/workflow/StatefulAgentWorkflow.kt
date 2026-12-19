package vyme.ai.agent.feature.agent.domain.workflow

import android.os.SystemClock
import android.util.Base64
import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.data.local.dao.LlmCallRecordDao
import vyme.ai.agent.feature.agent.data.local.entity.LlmCallRecordEntity
import vyme.ai.agent.feature.agent.data.remote.anthropic.AnthropicApi
import vyme.ai.agent.feature.agent.data.remote.gemini.GeminiApi
import vyme.ai.agent.feature.agent.data.remote.openai.OpenAIApi
import vyme.ai.agent.feature.agent.domain.memory.personal.PersonalMemoryRepository
import vyme.ai.agent.feature.agent.domain.model.AgentContext
import vyme.ai.agent.feature.agent.domain.model.AgentImage
import vyme.ai.agent.feature.agent.domain.model.AgentMessage
import vyme.ai.agent.feature.agent.domain.model.AgentMode
import vyme.ai.agent.feature.agent.domain.model.AppMode
import vyme.ai.agent.feature.agent.domain.model.ChatModeLimits
import vyme.ai.agent.feature.agent.domain.notification.AgentEventInjector
import vyme.ai.agent.feature.agent.domain.notification.AgentNotificationCenter
import vyme.ai.agent.feature.agent.domain.notification.AgentNotificationKind
import vyme.ai.agent.feature.agent.domain.notification.PendingNotification
import vyme.ai.agent.feature.agent.domain.session.SessionUseCase
import vyme.ai.agent.feature.agent.domain.session.MessagePersistenceUseCase
import vyme.ai.agent.feature.agent.domain.checkpoint.CheckpointManager
import vyme.ai.agent.feature.agent.domain.permission.PermissionChoice
import vyme.ai.agent.feature.agent.domain.permission.PermissionScope
import vyme.ai.agent.feature.agent.domain.permission.ToolPermissionPolicyEngine
import vyme.ai.agent.feature.agent.domain.prompt.SystemPromptProvider
import vyme.ai.agent.feature.agent.domain.provider.AIProvider
import vyme.ai.agent.feature.agent.domain.provider.AIResponse
import vyme.ai.agent.feature.agent.domain.provider.AIStreamChunk
import vyme.ai.agent.feature.agent.domain.tool.AgentTool
import vyme.ai.agent.feature.agent.domain.tool.StreamingAgentTool
import vyme.ai.agent.feature.agent.domain.tool.ToolCall
import vyme.ai.agent.feature.agent.domain.tool.mode.PlanApprovalChoice
import vyme.ai.agent.feature.agent.domain.tool.mode.PlanApprovalManager
import vyme.ai.agent.feature.agent.domain.tool.ToolPermissionManager
import vyme.ai.agent.feature.agent.domain.tool.ToolPermissionPolicy
import vyme.ai.agent.feature.agent.domain.tool.ToolRegistry
import vyme.ai.agent.feature.agent.domain.tool.ToolResult
import vyme.ai.agent.feature.agent.domain.tool.ToolInvoker
import vyme.ai.agent.feature.agent.domain.tool.ToolRunResult

import vyme.ai.agent.feature.agent.domain.tool.modelToolResultText
import vyme.ai.agent.feature.agent.domain.tool.toTransportString
import vyme.ai.agent.feature.agent.presentation.AgentAttachment
import vyme.ai.agent.feature.settings.data.remote.ModelMetadataService
import vyme.ai.agent.feature.settings.data.repository.CompactionModelSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.DefaultModelSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.GeneralSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.LanguageSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.ProviderKeyRotator
import vyme.ai.agent.feature.settings.data.repository.ReviewerModelSettingsRepository
import vyme.ai.agent.feature.settings.data.repository.TitleModelSettingsRepository
import vyme.ai.agent.feature.settings.domain.model.AIProviderConfig
import vyme.ai.agent.feature.agent.domain.provider.AnthropicAdapter
import vyme.ai.agent.feature.agent.domain.provider.fixedTemperature
import vyme.ai.agent.feature.agent.domain.provider.GeminiAdapter
import vyme.ai.agent.feature.agent.domain.provider.AllKeysFailedException
import vyme.ai.agent.feature.agent.domain.provider.KeySwitchOutcome
import vyme.ai.agent.feature.agent.domain.provider.isKeySwitchFailure
import vyme.ai.agent.feature.agent.domain.provider.OpenAIAdapter
import vyme.ai.agent.feature.settings.domain.model.ProviderType
import vyme.ai.agent.feature.settings.domain.model.ModelContextPolicy
import vyme.ai.agent.feature.agent.domain.provider.StreamApiException
import vyme.ai.agent.feature.settings.domain.repository.AIProviderRepository
import vyme.ai.agent.feature.workspace.domain.FileAccessProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.util.Locale
import java.util.UUID
import javax.inject.Inject

/**
 * Phase 3 reconstruction (complete version): Agent workflow engine based on Immutable State and MVI architecture.
 * Through well-defined AgentSessionState, AgentAction and AgentSideEffect,
 * uses Reducer to perform state reversal, completely decoupling pure function business logic from external environment operations with side effects.
 */
class StatefulAgentWorkflow @Inject constructor(
    private val toolRegistry: ToolRegistry,
    private val toolInvoker: ToolInvoker,
    private val aiProviderRepository: AIProviderRepository,
    private val openAIApi: OpenAIApi,
    private val anthropicApi: AnthropicApi,
    private val geminiApi: GeminiApi,
    private val promptProvider: SystemPromptProvider,
    private val permissionManager: ToolPermissionManager,
    private val policyEngine: ToolPermissionPolicyEngine,
    private val contextCompactor: ContextCompactor,
    private val planApprovalManager: PlanApprovalManager,
    private val modelMetadataService: ModelMetadataService,
    private val compactionModelSettingsRepository: CompactionModelSettingsRepository,
    private val titleModelSettingsRepository: TitleModelSettingsRepository,
    private val reviewerModelSettingsRepository: ReviewerModelSettingsRepository,
    private val languageSettingsRepository: LanguageSettingsRepository,
    private val defaultModelSettingsRepository: DefaultModelSettingsRepository,
    private val generalSettingsRepository: GeneralSettingsRepository,
    private val sessionUseCase: SessionUseCase,
    private val messagePersistenceUseCase: MessagePersistenceUseCase,
    private val checkpointManager: CheckpointManager,
    private val llmCallRecordDao: LlmCallRecordDao,
    private val keyRotator: ProviderKeyRotator,
    private val agentNotificationCenter: AgentNotificationCenter,
    private val eventInjector: AgentEventInjector,
    private val fileAccess: FileAccessProvider,
    private val personalMemoryRepository: PersonalMemoryRepository
) : AgentWorkflow {

    /**
     * Dedicated scope for library dropout: independent of the caller’s coroutine tree and cannot be cancelled.
     *
     * Purpose: Remove "LLM call record writing to disk" from the coroutine cancellation and expansion path.
     * See the comments in each finally section for details - any suspend (including withContext) is called during cancellation of expansion
     * will cause the coroutine state machine to become confused during suspend/resume, triggering the ART native abort "No pending exception"
     * expected”/“Unexpected instruction” crashes directly.
     * Use [CoroutineScope.launch] to dispatch: launch is not a suspend function and will not suspend the current coroutine.
     */
    private val recordScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private companion object {
        const val TAG = "StatefulAgentWorkflow"
        const val USER_REJECTED_CODE = "USER_REJECTED"
        /**
         * Appended to the system prompt for the rest of a Chat-mode turn once the tool cap is used up:
         * the tool list is empty from then on, so the model must wrap up instead of retrying.
         */
        val CHAT_TOOL_CAP_NOTICE = """

## Chat mode tool limit reached
This Chat-mode turn has used all ${ChatModeLimits.MAX_TOOL_CALLS_PER_TURN} tool calls the mode allows, so no tools are available in this request. Do not try to call tools again. Summarize what you already found, state what is left, and tell the user to switch to Code mode (side bar, the switch above and beside the "Vyme" logo text) to continue the work.
        """.trim()
        const val TITLE_GENERATOR_FILE = "agent/title-generator.md"
        const val TITLE_MAX_CHARS = 50
        const val COMMIT_GENERATOR_FILE = "agent/commit-generator.md"
        /** AI command reviewer prompts: Review shell commands one by one in the "autonomous execution" mode. */
        const val COMMAND_REVIEWER_FILE = "agent/command-reviewer.md"
        /** Mode reminder prompt words: reuse the prompts directory file (the user can customize the override), and inject it with the message instead of entering the system when switching. */
        const val MODE_REMINDER_PLAN_FILE = "agent/plan-mode.md"
        const val MODE_REMINDER_ASK_FILE = "agent/ask-mode.md"
        val LEADING_COMMENT = Regex("(?s)^\\s*<!--.*?-->\\s*")
        /** The model is directly exported from the image directory (consistent with GenerateImageTool). */
        const val GENERATED_IMAGE_DIR = "~/.vyme/generated-images"
        const val MAX_GENERATED_IMAGE_BYTES = 20L * 1024 * 1024
    }

    /**
     * Per session "Last time the pattern was injected with pattern reminder". Mode reminders are only injected when there are changes to avoid inserting the same text every round
     * Repeat the spelling to the latest user information - then the content of this location (Anthropic cache breakpoint) will be inconsistent in the next round of history reconstruction.
     * will lose a section of the prefix cache in vain. In-process cache, injected again in the first round after restart (harmless).
     */
    private val lastInjectedMode = java.util.concurrent.ConcurrentHashMap<String, AgentMode>()

    /** Immutable state tree */
    data class AgentSessionState(
        val messages: List<AgentMessage> = emptyList(),
        val iterations: Int = 0,
        val isFinished: Boolean = false,
        val error: String? = null,
        /** Error type code (such as server stop_reason), for the UI to be replaced with localized copy; null means [error] is displayed directly. */
        val errorCode: String? = null,
        /** toolCalls returned by this batch of models (original order, used to assemble tool responses in order at the end) */
        val batchToolCalls: List<ToolCall> = emptyList(),
        /** toolCall to request permission (collected pop-up windows one by one) */
        val pendingPermissionCalls: List<ToolCall> = emptyList(),
        /** Approved toolCall to be executed in parallel */
        val approvedToolCalls: List<ToolCall> = emptyList(),
        /** Tool results rejected by policy/system (not user-rejected), key = toolCall.id */
        val rejectedToolResults: Map<String, ToolBatchResult> = emptyMap()
    )

    /** Action to change status (Action) */
    sealed interface AgentAction {
        data class InitRequest(val initialMessages: List<AgentMessage>) : AgentAction
        data class LlmResponse(val response: AIResponse, val messageId: String) : AgentAction
        data class LlmError(val error: String, val reasonCode: String? = null) : AgentAction
        data class PermissionEvaluated(
            val toolCall: ToolCall,
            val approved: Boolean,
            val argsPreview: String,
            val denyReason: String = "The user declined this tool",
            val errorCode: String = "USER_REJECTED"
        ) : AgentAction
        data class ToolBatchFinished(
            val results: List<ToolBatchResult>
        ) : AgentAction
    }

    private data class PermissionCheckResult(
        val approved: Boolean,
        val denyReason: String = "The user declined this tool",
        val errorCode: String = "USER_REJECTED"
    )

    /** Batch tool execution results: carry toolCall meta-information for final assembly of ToolResultMessage in the original order. */
    data class ToolBatchResult(
        val id: String,
        val toolName: String,
        val result: String,
        val isError: Boolean,
        /** Only display tools such as sendFile: the file card metadata attached with the result is used for UI rendering and is not played back into the model context. */
        val attachments: List<AgentAttachment> = emptyList(),
        val images: List<AgentImage> = emptyList()
    )

    /** Side effects that need to be executed in the external environment (SideEffect) */
    sealed interface AgentSideEffect {
        object CallLlm : AgentSideEffect
        data class PersistUser(val message: AgentMessage.UserMessage) : AgentSideEffect
        data class RequestPermission(val toolCall: ToolCall) : AgentSideEffect
        /** Execute approved tools in batches in parallel; passing in an empty list means that there are no tools to execute in this batch, and it will go to the end directly. */
        data class ExecuteToolBatch(val toolCalls: List<ToolCall>) : AgentSideEffect
        /** Cancellation of the entire batch (the user rejects a certain call in the batch): Reissue the completion event of the started tool and clear the UI "Executing" status. */
        data class CancelToolBatch(val toolCalls: List<ToolCall>) : AgentSideEffect
    }

    private suspend fun getEffectiveProvider(sessionId: String?): AIProvider {
        val config = resolveProviderConfig(sessionId)
            ?: throw IllegalStateException("No AI vendor configured. Add and select one in Settings.")
        if (!config.hasUsableApiKey) throw IllegalStateException("\"${config.name}\" is missing an API Key")
        if (config.effectiveModel.isBlank()) throw IllegalStateException("\"${config.name}\" has no model selected")
        return createStandaloneProvider(config, sessionId)
    }

    /**
     * Parse the currently effective provider configuration: give priority to the providerId/model bound to the session, and fall back to the global active provider.
     * When the provider bound to the session does not exist or is disabled, the global rollback is performed to ensure that old sessions and abnormal data are not interrupted.
     */
    private suspend fun resolveProviderConfig(sessionId: String?): AIProviderConfig? {
        if (sessionId != null) {
            val session = sessionUseCase.getSessionById(sessionId)
            val boundProviderId = session?.providerId
            val boundModel = session?.model
            if (!boundProviderId.isNullOrBlank()) {
                val config = aiProviderRepository.getProviderById(boundProviderId)
                if (config != null && config.isEnabled && config.hasUsableApiKey) {
                    // The bound model may have been removed from the provider's model list. At this time, the binding is invalid and the default model will continue to fall back.
                    if (boundModel.isNullOrBlank()) return config
                    if (boundModel in config.models) return config.copy(selectedModel = boundModel)
                }
            }
        }
        // Fallback: New session default model (memorized after selection in an empty session on the home page); if not set, returns null, guided by the caller's error report.
        val defaultProviderId = defaultModelSettingsRepository.getDefaultProviderId()
        val defaultModel = defaultModelSettingsRepository.getDefaultModel()
        if (defaultProviderId.isNotBlank() && defaultModel.isNotBlank()) {
            val config = aiProviderRepository.getProviderById(defaultProviderId)
            if (config != null && config.isEnabled && config.hasUsableApiKey && defaultModel in config.models) {
                return config.copy(selectedModel = defaultModel)
            }
        }
        return null
    }

    override suspend fun compactSession(sessionId: String, onEvent: suspend (AgentEvent) -> Unit): Boolean {
        val config = resolveProviderConfig(sessionId)
            ?: throw IllegalStateException("No AI vendor configured. Add and select one in Settings.")
        if (!config.hasUsableApiKey) throw IllegalStateException("\"${config.name}\" is missing an API Key")
        if (config.effectiveModel.isBlank()) throw IllegalStateException("\"${config.name}\" has no model selected")
        val provider = createStandaloneProvider(config, sessionId)
        val history = messagePersistenceUseCase.buildHistory(sessionId, "__manual_compress__")
        if (history.size <= 2) return false
        val compactionProvider = resolveCompactionFallbackProvider(sessionId) ?: provider
        // The summary still uses a dedicated compression model (respecting user choice), but the window budget for retaining recent messages is calculated according to the main chat model.
        // Consistent with automatic compression - otherwise the small window compression model would make manual compression preserve less recent context.
        val result = contextCompactor.compactIfNeeded(history, compactionProvider, sessionId, force = true, windowProvider = provider, onEvent = onEvent)
        return result.compacted
    }

    /**
     * Create a new, independent instance of [AIProvider] based on [config].
     * is used for independent request scenarios such as context compression, and does not occupy or modify the Provider singleton used in the main conversation at all.
     * Also applies the provider-level LLM cache switch (Anthropic breakpoint/OpenAI cache key) to the instance.
     */
    private suspend fun createStandaloneProvider(config: AIProviderConfig, sessionId: String?): AIProvider {
        val provider: AIProvider = when (config.type) {
            ProviderType.ANTHROPIC -> AnthropicAdapter(anthropicApi).also {
                it.cacheBreakpointsEnabled = config.anthropicCacheBreakpoints
            }
            ProviderType.GEMINI -> GeminiAdapter(geminiApi)
            else -> OpenAIAdapter(openAIApi).also {
                it.chatCacheKeyEnabled = config.openaiChatCacheKey
            }
        }
        // In multi-Key mode, the rotator determines which Key to use this time (it is stuck in the session, and when the Key is unavailable, it cuts off the next one and resends it).
        val activeKeys = config.effectiveApiKeys
        provider.apiKey = keyRotator.activeKey(config, sessionId)
            ?: throw IllegalStateException("All keys for \"${config.name}\" are cooling down. Try again later.")
        // Only true multi-keys require automatic switching: there is no switchable target after a single key cools down, and it will only lock the user for a period of time.
        val keySwitcher: (suspend (Throwable, String, Set<String>) -> KeySwitchOutcome?)? =
            if (activeKeys.size > 1) {
                { error, failedKey, triedKeys ->
                    if (!error.isKeySwitchFailure(config.effectiveKeySwitchStatusCodes)) {
                        null
                    } else {
                        val switched = keyRotator.reportFailure(config.id, sessionId, failedKey, triedKeys)
                        if (switched == null) {
                            throw AllKeysFailedException(
                                "All ${activeKeys.size} keys for \"${config.name}\" failed: ${error.message ?: error.javaClass.simpleName}",
                                error
                            )
                        }
                        KeySwitchOutcome(switched.newKey, switched.newIndex, switched.total)
                    }
                }
            } else {
                null
            }
        provider.keySwitcher = keySwitcher
        provider.baseUrl = config.baseUrl
        provider.model = config.effectiveModel
        provider.useFullUrl = config.useFullUrl
        provider.useResponseApi = config.useResponseApi
        provider.providerId = config.id
        provider.logSessionId = sessionId
        provider.customHeaders = config.customHeaders
        val metadata = modelMetadataService.resolve(config.id, config.type, config.effectiveModel)
        // The output upper limit of model metadata (models.dev limit.output): If not passed, Anthropic will output stuck at the adapter’s minimum value.
        provider.maxOutputTokens = metadata.outputTokens
        // If the metadata says that the custom temperature is not accepted, the field will not be sent (kimi-k3 and gpt-5 are tied directly to 400); only the official fixed value is allowed.
        provider.temperature = if (metadata.supportsCustomTemperature) fixedTemperature(config.effectiveModel) else null
        provider.firstByteTimeoutMs = generalSettingsRepository.firstByteTimeoutMs()
        provider.streamIdleTimeoutMs = generalSettingsRepository.streamIdleTimeoutMs()
        provider.maxNetworkRetries = generalSettingsRepository.maxNetworkRetries()
        return provider
    }

    /** Core Reducer, receives the old state and Action, returns the new state and the list of triggered side effects (pure function) */
    private fun reduce(
        state: AgentSessionState,
        action: AgentAction
    ): Pair<AgentSessionState, List<AgentSideEffect>> {
        var newState = state
        val effects = mutableListOf<AgentSideEffect>()

        when (action) {
            is AgentAction.InitRequest -> {
                newState = state.copy(messages = action.initialMessages)
                effects.add(AgentSideEffect.CallLlm)
            }
            is AgentAction.LlmResponse -> {
                val assistantMsg = AgentMessage.AssistantMessage(
                    id = action.messageId,
                    content = action.response.content,
                    toolCalls = action.response.toolCalls,
                    reasoning = action.response.reasoning ?: "",
                    signature = action.response.signature ?: "",
                    thinkingBlocksJson = action.response.thinkingBlocksJson ?: "",
                    images = action.response.images,
                    inputTokens = action.response.inputTokens
                )
                newState = state.copy(
                    messages = state.messages + assistantMsg,
                    iterations = state.iterations + 1
                )
                
                if (action.response.toolCalls.isEmpty()) {
                    if (action.response.isAborted) {
                        // Refusal to answer/Context exceeded: The text may be empty, and the silent end will cause users to see blank bubbles and think they are stuck.
                        newState = newState.copy(
                            isFinished = true,
                            error = action.response.stopDetail ?: "",
                            errorCode = action.response.stopReason
                        )
                    } else if (action.response.isTruncated) {
                        val continuation = AgentMessage.UserMessage(content = "Your response was truncated. Continue from where it stopped.")
                        newState = newState.copy(messages = newState.messages + continuation)
                        effects.add(AgentSideEffect.PersistUser(continuation))
                        effects.add(AgentSideEffect.CallLlm)
                    } else {
                        newState = newState.copy(isFinished = true)
                    }
                } else {
                    // Multiple tool_calls in this batch: all enter the queue waiting for permission, and collect approvals from pop-up windows one by one;
                    // Only enters the parallel execution phase after all approvals (see PermissionEvaluated / ToolBatchFinished).
                    val toolCalls = action.response.toolCalls.toList()
                    newState = newState.copy(
                        batchToolCalls = toolCalls,
                        pendingPermissionCalls = toolCalls,
                        approvedToolCalls = emptyList(),
                        rejectedToolResults = emptyMap()
                    )
                    effects.add(AgentSideEffect.RequestPermission(toolCalls.first()))
                }
            }
            is AgentAction.LlmError -> {
                newState = state.copy(isFinished = true, error = action.error, errorCode = action.reasonCode)
            }
            is AgentAction.PermissionEvaluated -> {
                if (action.approved) {
                    // Approval: The current toolCall is moved into the approved collection; if there are still requests for permission, the pop-up window will continue, otherwise parallel execution will begin.
                    val remaining = newState.pendingPermissionCalls.filterNot { it.id == action.toolCall.id }
                    val approved = newState.approvedToolCalls + action.toolCall
                    newState = newState.copy(
                        pendingPermissionCalls = remaining,
                        approvedToolCalls = approved
                    )
                    if (remaining.isNotEmpty()) {
                        effects.add(AgentSideEffect.RequestPermission(remaining.first()))
                    } else {
                        effects.add(AgentSideEffect.ExecuteToolBatch(approved))
                    }
                } else {
                    val rawResult = ToolResult.Error(action.denyReason, action.errorCode).toTransportString()
                    if (action.errorCode == USER_REJECTED_CODE) {
                        // The model may return multiple tool_calls at one time. The user rejects any one of the batches → cancels the entire batch:
                        // Add tool responses to all calls in the original order of batchToolCalls (no duplication or omission),
                        // Otherwise, there are only some tool messages after assistant(toolCalls=N), and OpenAI will report 400
                        // "insufficient tool messages following tool_calls"。
                        val cancelled = newState.batchToolCalls.map { call ->
                            AgentMessage.ToolResultMessage(
                                id = call.id,
                                toolName = call.name,
                                result = ToolResult.Error(
                                    "The user declined this round of tool calls; this call was not executed.",
                                    USER_REJECTED_CODE
                                ).toTransportString()
                            )
                        }
                        newState = state.copy(
                            messages = state.messages + cancelled,
                            batchToolCalls = emptyList(),
                            pendingPermissionCalls = emptyList(),
                            approvedToolCalls = emptyList(),
                            isFinished = true
                        )
                        // Tools that have been approved but not executed (ToolCallStarted has been received) need to be reissued with completion events.
                        // Otherwise, the UI and dropout messages will remain in "Execution".
                        if (state.approvedToolCalls.isNotEmpty()) {
                            effects.add(AgentSideEffect.CancelToolBatch(state.approvedToolCalls))
                        }
                        return newState to effects
                    }
                    // Policy/system denial (such as PLAN mode prohibiting execution): record the denial result and continue to collect subsequent permissions.
                    val remaining = newState.pendingPermissionCalls.filterNot { it.id == action.toolCall.id }
                    newState = newState.copy(
                        pendingPermissionCalls = remaining,
                        rejectedToolResults = newState.rejectedToolResults + (
                            action.toolCall.id to ToolBatchResult(
                                id = action.toolCall.id,
                                toolName = action.toolCall.name,
                                result = rawResult,
                                isError = true
                            )
                        )
                    )
                    if (remaining.isNotEmpty()) {
                        effects.add(AgentSideEffect.RequestPermission(remaining.first()))
                    } else {
                        effects.add(AgentSideEffect.ExecuteToolBatch(newState.approvedToolCalls))
                    }
                }
            }
            is AgentAction.ToolBatchFinished -> {
                // After all the tools in this batch are executed, the tool response is assembled according to the original order of batchToolCalls:
                // The policy rejection result is taken first, and the parallel execution result is taken second, ensuring that the order is consistent with assistant(toolCalls).
                val resultsById = action.results.associateBy { it.id }
                val appendedMessages = mutableListOf<AgentMessage>()
                newState.batchToolCalls.forEach { call ->
                    val batchResult = newState.rejectedToolResults[call.id] ?: resultsById[call.id] ?: return@forEach
                    appendedMessages.add(
                        AgentMessage.ToolResultMessage(
                            id = batchResult.id,
                            toolName = batchResult.toolName,
                            result = batchResult.result,
                            images = batchResult.images,
                            modelResult = modelToolResultText(batchResult.toolName, batchResult.result)
                        )
                    )
                }
                newState = state.copy(
                    messages = state.messages + appendedMessages,
                    batchToolCalls = emptyList(),
                    pendingPermissionCalls = emptyList(),
                    approvedToolCalls = emptyList(),
                    rejectedToolResults = emptyMap()
                )
                effects.add(AgentSideEffect.CallLlm)
            }
        }
        
        return Pair(newState, effects)
    }

    override fun executeEvents(
        userRequest: String,
        context: AgentContext,
        tools: List<AgentTool>
    ): Flow<AgentEvent> = channelFlow {
        var currentContext = context
        var state = AgentSessionState()
        var currentTools = tools
        // Chat mode is capped per user turn: count the tool calls executed in this turn (the history of earlier turns is not counted).
        var chatToolCallsThisTurn = 0
        val actionQueue = ArrayDeque<AgentAction>()
        // The mode reminder is only injected once with the latest user message when the mode changes (without entering the system to avoid system prefix changes interrupting the cache when switching).
        val modeReminder = takeModeReminderIfChanged(currentContext.sessionId, currentContext.mode)
        actionQueue.addLast(
            AgentAction.InitRequest(
                currentContext.history + AgentMessage.UserMessage(
                    id = currentContext.inputMessageId,
                    content = if (modeReminder == null) userRequest else "$userRequest\n\n$modeReminder",
                    images = currentContext.inputImages
                )
            )
        )

        // The prompt words for building the system will scan the Skill/Rules/Memory directory. In the real machine ROOT channel, these files are read and written through
        // `su -c` Subprocess + Process.waitFor() is completed, which belongs to blocking IO and must be switched to the IO thread;
        // Otherwise, the main thread will be stuck by waitFor() until ANR and the process is killed by the system (shown as a crash).
        // Personal memory is read here, on IO, and travels inside the context: the prompt stays a
        // pure function and no memory operation shows up in the conversation.
        currentContext = withContext(Dispatchers.IO) {
            currentContext.copy(personalMemory = personalMemoryRepository.contextBlock(userRequest))
        }
        // Learn from this turn in the background; the answer never waits for it and nothing is
        // added to the chat. Only user text is read, never assistant output.
        personalMemoryRepository.observeUserMessage(userRequest, currentContext.sessionId)
        val systemPrompt = withContext(Dispatchers.IO) { promptProvider.build(currentContext) }
        val aiProvider = getEffectiveProvider(currentContext.sessionId)
        // After compression fails, compression will not be attempted again in this round (within this user request) to avoid wasting every LLM call.
        var compactionAttemptFailed = false
        val metadata = modelMetadataService.resolve(aiProvider.providerId, when (aiProvider) {
            is AnthropicAdapter -> ProviderType.ANTHROPIC
            is GeminiAdapter -> ProviderType.GEMINI
            else -> ProviderType.OPENAI
        }, aiProvider.model)
        val inputBudget = ModelContextPolicy.effectiveInputBudget(metadata)
        if (aiProvider is AnthropicAdapter) {
            aiProvider.maxOutputTokens = ModelContextPolicy.outputReserveTokens(metadata)
        }
        val lastAssistantIndex = currentContext.history.indexOfLast { it is AgentMessage.AssistantMessage && it.inputTokens > 0 }
        var baselineEstimate = ContextTokenEstimator.estimate(systemPrompt,
            currentContext.history.take(lastAssistantIndex.coerceAtLeast(0)), currentTools)
        var baselineUsage = if (currentContext.lastInputTokens > 0 && lastAssistantIndex >= 0) {
            (currentContext.history[lastAssistantIndex] as AgentMessage.AssistantMessage).inputTokens
        } else 0
        var overflowRecoveryAttempted = false

        while (!state.isFinished && actionQueue.isNotEmpty()) {
            val action = actionQueue.removeFirst()
            val (newState, effects) = reduce(state, action)
            state = newState

            for (effect in effects) {
                when (effect) {
                    is AgentSideEffect.PersistUser -> {
                        currentContext.sessionId?.let { sessionId ->
                            messagePersistenceUseCase.persist(sessionId, vyme.ai.agent.feature.agent.presentation.MessageRole.USER,
                                effect.message.content, id = effect.message.id)
                            messagePersistenceUseCase.invalidateHistory(sessionId)
                        }
                    }
                    is AgentSideEffect.CallLlm -> {
                        val providerInUse = aiProvider
                        // Compression wheel: If a compression-specific model is configured, use an independent compression model for compression
                        val compactionProvider = resolveCompactionFallbackProvider(currentContext.sessionId) ?: providerInUse
                        var compactedMessages = state.messages
                        if (!compactionAttemptFailed) {
                            val estimate = ContextTokenEstimator.estimate(systemPrompt, state.messages, currentTools)
                            val predictedInput = ContextTokenEstimator.calibrated(estimate, baselineEstimate, baselineUsage)
                            val compaction = contextCompactor.compactIfNeeded(state.messages, compactionProvider, context.sessionId,
                                windowProvider = aiProvider, systemPrompt = systemPrompt, tools = currentTools,
                                currentInputTokens = predictedInput) { event ->
                                if (event is AgentEvent.CompactionFailed) compactionAttemptFailed = true
                                send(event)
                            }
                            compactedMessages = compaction.messages
                            if (compaction.compacted) {
                                state = state.copy(messages = compaction.messages)
                                baselineUsage = 0
                                baselineEstimate = 0
                            }
                        }
                        val requestEstimate = ContextTokenEstimator.estimate(systemPrompt, compactedMessages, currentTools)
                        val predictedInput = ContextTokenEstimator.calibrated(requestEstimate, baselineEstimate, baselineUsage)
                        send(AgentEvent.ContextUsage(predictedInput, inputBudget, true))
                        if (predictedInput >= inputBudget) {
                            actionQueue.addLast(AgentAction.LlmError("", "input_budget_exceeded"))
                            continue
                        }

                        val acc = StringBuilder()
                        val reasoningAcc = StringBuilder()
                        var finalResponse: AIResponse? = null

                        // Call statistics: record the request issuance/first word/end time and usage, failure and cancellation will also leave traces.
                        val callStartElapsed = SystemClock.elapsedRealtime()
                        val callStartWall = System.currentTimeMillis()
                        val callKind = "chat"
                        var ttfbElapsed: Long? = null
                        var callError: String? = null
                        var callCompleted = false

                        // Streaming delta throttling: Each upstream chunk carries complete accumulated text, and sending one by one will make
                        // The ViewModel side rebuilds the state dozens of times per second, and the UI side repeatedly restarts the typewriter coroutine. Merge by time window:
                        // Only the latest accumulated text is retained in the window and is not sent until the window boundary, reducing the downstream event frequency to ~16/s.
                        // The typewriter rendering itself has a 100ms throttling, and there is no perception of intermediate states; collect ends the reissue and the final pending.
                        val DELTA_THROTTLE_MS = 60L
                        var lastTextDeltaSentAt = 0L
                        var lastReasoningDeltaSentAt = 0L
                        var pendingTextDelta: String? = null
                        var pendingReasoningDelta: String? = null
                        var retryAttempts = 0
                        suspend fun flushPendingTextDelta() {
                            val text = pendingTextDelta ?: return
                            pendingTextDelta = null
                            send(AgentEvent.AssistantDelta(text))
                        }
                        suspend fun flushPendingReasoningDelta() {
                            val text = pendingReasoningDelta ?: return
                            pendingReasoningDelta = null
                            send(AgentEvent.ReasoningDelta(text))
                        }

                        try {
                            // Process the image according to the visual capabilities of the actual model before sending (same as execute path).
                            val supportsVision = activeModelSupportsVision(currentContext.sessionId)
                            // Chat mode tool cap: once the turn used all its calls, the rest of the turn runs without tools
                            // so the model must close the turn with text instead of starting new work.
                            val chatCapReached = currentContext.appMode == AppMode.CHAT &&
                                chatToolCallsThisTurn >= ChatModeLimits.MAX_TOOL_CALLS_PER_TURN
                            val callTools = if (chatCapReached) emptyList() else currentTools
                            val callSystemPrompt = if (chatCapReached) systemPrompt + CHAT_TOOL_CAP_NOTICE else systemPrompt
                            val messagesToSend = withSkillHint(
                                sanitizeImagesForModel(compactedMessages, supportsVision),
                                currentContext,
                                callTools
                            )
                            providerInUse.completeStream(callSystemPrompt, messagesToSend, callTools, currentContext.reasoningEffort).collect { chunk ->
                                when (chunk) {
                                    is AIStreamChunk.TextDelta -> {
                                        if (ttfbElapsed == null) ttfbElapsed = SystemClock.elapsedRealtime() - callStartElapsed
                                        acc.append(chunk.text)
                                        pendingTextDelta = acc.toString()
                                        val now = SystemClock.elapsedRealtime()
                                        if (now - lastTextDeltaSentAt >= DELTA_THROTTLE_MS) {
                                            flushPendingTextDelta()
                                            lastTextDeltaSentAt = now
                                        }
                                    }
                                    is AIStreamChunk.ReasoningDelta -> {
                                        // The content of thinking is also counted as the first word (the reasoning model spits out the thinking first and then the text)
                                        if (ttfbElapsed == null) ttfbElapsed = SystemClock.elapsedRealtime() - callStartElapsed
                                        reasoningAcc.append(chunk.text)
                                        pendingReasoningDelta = reasoningAcc.toString()
                                        val now = SystemClock.elapsedRealtime()
                                        if (now - lastReasoningDeltaSentAt >= DELTA_THROTTLE_MS) {
                                            flushPendingReasoningDelta()
                                            lastReasoningDeltaSentAt = now
                                        }
                                    }
                                    is AIStreamChunk.Retrying -> {
                                        retryAttempts = maxOf(retryAttempts, chunk.attempt)
                                        acc.setLength(0)
                                        reasoningAcc.setLength(0)
                                        pendingTextDelta = null
                                        pendingReasoningDelta = null
                                        lastTextDeltaSentAt = 0L
                                        lastReasoningDeltaSentAt = 0L
                                        send(AgentEvent.Retrying(chunk.attempt, chunk.maxRetries, chunk.error))
                                    }
                                    is AIStreamChunk.KeySwitched -> {
                                        acc.setLength(0)
                                        reasoningAcc.setLength(0)
                                        pendingTextDelta = null
                                        pendingReasoningDelta = null
                                        lastTextDeltaSentAt = 0L
                                        lastReasoningDeltaSentAt = 0L
                                        send(AgentEvent.KeySwitched(chunk.newIndex, chunk.total))
                                    }
                                    is AIStreamChunk.Final -> {
                                        // Pure tool call wheel without text/thinking increment, Final is the first content event, and is recorded as TTFB
                                        if (ttfbElapsed == null) ttfbElapsed = SystemClock.elapsedRealtime() - callStartElapsed
                                        finalResponse = chunk.response
                                    }
                                    is AIStreamChunk.ToolCallDeclared -> {
                                        // The tool name arrives before the parameters: immediately tell the UI "what the model is going to adjust",
                                        // Avoid being stuck in "thinking" during long parameter streaming.
                                        if (ttfbElapsed == null) ttfbElapsed = SystemClock.elapsedRealtime() - callStartElapsed
                                        send(AgentEvent.ToolCallPreparing(chunk.name))
                                    }
                                }
                            }
                            // There may still be the latest accumulated text in the throttling window: reissue, ensure that the UI tail gets the complete text before handing over and dropping it into the library.
                            flushPendingTextDelta()
                            flushPendingReasoningDelta()
                            val aiResponse = finalResponse ?: AIResponse(content = acc.toString())
                            // The model’s direct output image (Gemini image model) does not arrive with the streaming increment, and the entire block is in Final:
                            // First put base64 to ~/.vyme/generated-images/ and construct the UI attachment (only the path is saved but not base64),
                            // Then pass the images with path to reduce along with LlmResponse and hook them up to AssistantMessage for next playback.
                            val (persistedImages, attachments) =
                                if (aiResponse.images.isNotEmpty()) persistModelImages(aiResponse.images) else emptyList<AgentImage>() to emptyList()
                            callCompleted = true
                            // Attach this round of reasoning to AIResponse so that it can be stored in AssistantMessage during reduce and returned in the next round
                            if (aiResponse.stopReason == "model_context_window_exceeded" && !overflowRecoveryAttempted) {
                                overflowRecoveryAttempted = true
                                val recovery = contextCompactor.compactIfNeeded(state.messages, compactionProvider,
                                    currentContext.sessionId, force = true, windowProvider = aiProvider,
                                    systemPrompt = systemPrompt, tools = currentTools, currentInputTokens = predictedInput) { send(it) }
                                if (recovery.compacted) {
                                    state = state.copy(messages = recovery.messages)
                                    baselineUsage = 0
                                    baselineEstimate = 0
                                    actionQueue.addLast(AgentAction.InitRequest(recovery.messages))
                                    continue
                                }
                            }
                            baselineEstimate = requestEstimate
                            baselineUsage = aiResponse.inputTokens
                            send(AgentEvent.ContextUsage(
                                if (baselineUsage > 0) baselineUsage else requestEstimate, inputBudget, baselineUsage <= 0
                            ))
                            val responseMessageId = UUID.randomUUID().toString()
                            val responseWithReasoning = if (reasoningAcc.isNotEmpty()) {
                                aiResponse.copy(reasoning = reasoningAcc.toString())
                            } else aiResponse

                            if (aiResponse.content.isNotBlank() || aiResponse.toolCalls.isNotEmpty() || attachments.isNotEmpty()) {
                                val persisted = kotlinx.coroutines.CompletableDeferred<Unit>()
                                send(
                                    AgentEvent.AssistantText(
                                        aiResponse.content,
                                        aiResponse.toolCalls,
                                        reasoningAcc.toString(),
                                        aiResponse.signature ?: "",
                                        aiResponse.inputTokens,
                                        aiResponse.outputTokens,
                                        aiResponse.cachedInputTokens,
                                        aiResponse.thinkingBlocksJson ?: "",
                                        attachments = attachments,
                                        messageId = responseMessageId,
                                        persisted = persisted
                                    )
                                )
                                persisted.await()
                            }
                            actionQueue.addLast(
                                AgentAction.LlmResponse(
                                    if (persistedImages.isNotEmpty()) responseWithReasoning.copy(images = persistedImages)
                                    else responseWithReasoning,
                                    messageId = responseMessageId
                                )
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (!overflowRecoveryAttempted && acc.isEmpty() && reasoningAcc.isEmpty() && isContextOverflow(e)) {
                                overflowRecoveryAttempted = true
                                val recovery = contextCompactor.compactIfNeeded(state.messages, compactionProvider,
                                    currentContext.sessionId, force = true, windowProvider = aiProvider,
                                    systemPrompt = systemPrompt, tools = currentTools, currentInputTokens = predictedInput) { send(it) }
                                if (recovery.compacted) {
                                    state = state.copy(messages = recovery.messages)
                                    baselineUsage = 0
                                    baselineEstimate = 0
                                    actionQueue.addLast(AgentAction.InitRequest(recovery.messages))
                                    callError = e.message
                                    continue
                                }
                            }
                            val partial = acc.toString()
                            val reasoning = reasoningAcc.toString()
                            // When the flow is interrupted, the received thoughts must also be dropped: otherwise the finally below will clear the flow thought bubble.
                            // However, the relay message of the dropout was not generated, and the performance was "disappearing out of thin air after thinking and displaying without reporting an error".
                            // If there is text or reflection, it will be left in the library; if both are empty, no empty message will be written.
                            if (partial.isNotEmpty() || reasoning.isNotBlank()) {
                                send(AgentEvent.AssistantText(partial, emptyList(), reasoning))
                            }
                            // Automatic switching and retransmission of multiple Keys have been completed within the adapter (see AIProvider.keySwitcher);
                            // Coming here means it is not a Key problem, or all candidate Keys have failed, and the original error is reported directly.
                            val errorText = "LLM call failed: ${e.message}"
                            actionQueue.addLast(AgentAction.LlmError(errorText))
                            callError = e.message ?: e.javaClass.simpleName
                        } finally {
                            val durationMillis = (SystemClock.elapsedRealtime() - callStartElapsed).toInt()
                            val usage = finalResponse
                            // Critical: suspend must never be called during unexpansion (user point stop).
                            // Even if you use withContext(NonCancellable) to wrap Room insert, it will still crash——
                            // device tombstone (2026-10-05, 8+ recurrences) stack all falls on
                            // StatefulAgentWorkflow$executeEvents$1.invokeSuspend+0, abort copywriter
                            // "No pending exception expected: JobCancellationException" and
                            // "Unexpected instruction: unused-e5", that is, the coroutine state machine is suspending/resuming The
                            // label is messed up, and the ART interpreter subsequently crashes on an illegal instruction.
                            // Therefore, it is dispatched to an independent non-cancelable scope: launch is not a suspend function.
                            // will not suspend/resume the current coroutine, completely avoiding the state machine jump on the cancellation path.
                            val record = LlmCallRecordEntity(
                                sessionId = currentContext.sessionId,
                                providerId = providerInUse.providerId.ifBlank { null },
                                model = providerInUse.model,
                                reasoningEffort = currentContext.reasoningEffort,
                                kind = callKind,
                                inputTokens = usage?.inputTokens ?: 0,
                                outputTokens = usage?.outputTokens ?: 0,
                                cachedInputTokens = usage?.cachedInputTokens ?: 0,
                                cacheCreationTokens = usage?.cacheCreationTokens ?: 0,
                                ttfbMillis = ttfbElapsed?.toInt(),
                                durationMillis = durationMillis,
                                status = when {
                                    callCompleted -> "success"
                                    callError != null -> "error"
                                    else -> "cancelled"
                                },
                                errorMessage = callError,
                                stopReason = usage?.stopReason,
                                retryCount = retryAttempts,
                                createdAt = callStartWall
                            )
                            recordScope.launch { runCatching { llmCallRecordDao.insert(record) } }
                        }
                    }
                    is AgentSideEffect.RequestPermission -> {
                        val tool = toolRegistry.getTool(effect.toolCall.name)
                        val argsPreview = JsonObject(effect.toolCall.arguments).toString().take(500)
                        val checkResult = requestPermissionIfNeeded(tool, effect.toolCall.id, effect.toolCall.arguments, argsPreview, currentContext.mode, currentContext.sessionId)

                        if (!checkResult.approved) {
                            val rawResult = ToolResult.Error(checkResult.denyReason, checkResult.errorCode).toTransportString()
                            send(AgentEvent.ToolCallFinished(effect.toolCall.id, effect.toolCall.name, rawResult, true, argsPreview))
                        } else {
                            send(AgentEvent.ToolCallStarted(effect.toolCall.id, effect.toolCall.name, argsPreview))
                        }
                        actionQueue.addLast(AgentAction.PermissionEvaluated(effect.toolCall, checkResult.approved, argsPreview, checkResult.denyReason, checkResult.errorCode))
                    }
                    is AgentSideEffect.CancelToolBatch -> {
                        // Whole batch cancellation: The tool reissue completion event that has not been executed has been approved (the content is not executed),
                        // Let ViewModel clean up runningTool and REPLACE out the "executing" placeholder message.
                        effect.toolCalls.forEach { toolCall ->
                            send(
                                AgentEvent.ToolCallFinished(
                                    id = toolCall.id,
                                    toolName = toolCall.name,
                                    result = ToolResult.Error(
                                        "The user declined this round of tool calls; this call was not executed.",
                                        USER_REJECTED_CODE
                                    ).toTransportString(),
                                    isError = true
                                )
                            )
                        }
                    }
                    is AgentSideEffect.ExecuteToolBatch -> {
                        // Execute this batch of approved tools in parallel. First record the checkpoint in a unified manner (snapshot before editFile/writeFile modification),
                        // Execute in parallel again; the mode switching check is processed serially in the main coroutine after the results are collected (planApproval singleton).
                        val toolCalls = effect.toolCalls
                        chatToolCallsThisTurn += toolCalls.size
                        toolCalls.forEach { toolCall ->
                            if (toolCall.name == "editFile" || toolCall.name == "writeFile") {
                                (toolCall.arguments["path"] as? JsonPrimitive)?.contentOrNull?.let { path ->
                                    currentContext.sessionId?.let { sid ->
                                        checkpointManager.beforeFileModified(sid, path)
                                    }
                                }
                            }
                        }

                        val runResults = if (toolCalls.isEmpty()) {
                            emptyList()
                        } else {
                            coroutineScope {
                                toolCalls.map { toolCall ->
                                    async {
                                        val tool = toolRegistry.getTool(toolCall.name)
                                        if (tool is StreamingAgentTool) {
                                            toolInvoker.runStream(tool, toolCall, currentContext) { send(it) }
                                        } else {
                                            toolInvoker.runSync(tool, toolCall, currentContext)
                                        }
                                    }
                                }.awaitAll()
                            }
                        }

                        // Switch serial processing mode and assemble batch results.
                        val batchResults = mutableListOf<ToolBatchResult>()
                        toolCalls.forEachIndexed { index, toolCall ->
                            val runResult = runResults.getOrNull(index)
                                ?: ToolRunResult(ToolResult.Error("Tool was not executed", "TOOL_NOT_EXECUTED").toTransportString(), true)
                            var rawResult = runResult.raw
                            var isError = runResult.isError
                            val (newCtx, updated) = checkAndUpdateMode(toolCall, isError, currentContext)
                            if (updated) {
                                val reason = (toolCall.arguments["reason"] as? JsonPrimitive)?.content?.trim()
                                    ?: toolCall.arguments["reason"]?.toString()?.replace("\"", "")?.trim()
                                    ?: ""
                                send(AgentEvent.ModeChanged(newCtx.mode, reason))

                                // Hang workflow when exiting PLAN, waiting for user approval from the plan review panel before continuing
                                if (currentContext.mode == AgentMode.PLAN && newCtx.mode != AgentMode.PLAN) {
                                    val choice = planApprovalManager.awaitApproval(reason, currentContext.sessionId)
                                    if (choice == PlanApprovalChoice.APPROVE) {
                                        currentContext = newCtx
                                        // system and mode have been decoupled (SystemPromptProvider no longer injects mode prompt words),
                                        // Switch not to rebuild systemPrompt to avoid system prefix changes interrupting the cache; the mode status is informed through tool results and next round of message reminders.
                                        rawResult += buildModeSwitchNotice(newCtx.mode)
                                    } else {
                                        // The user chooses to continue feedback, rolls back to PLAN mode, corrects the tool results to let AI know that the switch is canceled and waits for user feedback
                                        currentContext = currentContext.copy(mode = AgentMode.PLAN)
                                        rawResult = ToolResult.Error(
                                            "The user wants to add notes or adjust the plan; staying in PLAN mode. Wait for their specific feedback. Do not invent changes on your own.",
                                            "MODE_SWITCH_REJECTED"
                                        ).toTransportString()
                                        isError = true
                                    }
                                } else {
                                    currentContext = newCtx
                                    rawResult += buildModeSwitchNotice(newCtx.mode)
                                }
                            }
                            batchResults.add(ToolBatchResult(toolCall.id, toolCall.name, rawResult, isError, runResult.attachments, runResult.images))
                        }

                        // Background task/subagent completion notification arriving in this round: delivered immediately on the last tool result of this batch,
                        // AI can sense it in the current round, and there is no need to wait for the end of this round to start a new round. ack is placed after the completion event is issued (the result has been dropped):
                        // When the notification is canceled midway, the notification will still remain in the queue and will be delivered by subsequent batches or the end of this round.
                        val notifySessionId = currentContext.sessionId
                        val notifications = if (notifySessionId != null && batchResults.isNotEmpty()) {
                            agentNotificationCenter.peek(notifySessionId)
                        } else {
                            emptyList()
                        }
                        if (notifications.isNotEmpty()) {
                            val modeChange = notifications.lastOrNull { it.kind == AgentNotificationKind.MODE_CHANGE }
                            val newMode = modeChange?.newMode
                            if (newMode != null) {
                                // The user switches modes during work: the permission determination for subsequent batches of this round is immediately switched to the new mode.
                                // Keeps the same set of semantics as SessionUseCase.updateMode: when entering PLAN, record the mode before entering, and clear the rest.
                                val prevMode = currentContext.mode
                                currentContext = if (newMode == AgentMode.PLAN) {
                                    currentContext.copy(
                                        mode = AgentMode.PLAN,
                                        modeBeforePlan = if (prevMode != AgentMode.PLAN) prevMode else currentContext.modeBeforePlan
                                    )
                                } else {
                                    currentContext.copy(mode = newMode, modeBeforePlan = null)
                                }
                            }
                            val last = batchResults.last()
                            var injected = eventInjector.inject(last.result, notifications)
                            if (newMode != null) {
                                // The pattern constraint prompts are dropped into the library along with the tool results and remain in the history for subsequent rounds to be used.
                                injected += buildExternalModeSwitchNotice(newMode)
                            }
                            batchResults[batchResults.lastIndex] = last.copy(result = injected)
                        }

                        // Push completion events one by one (keeping the same order as batchToolCalls) and enter the end.
                        batchResults.forEach { br ->
                            val persisted = kotlinx.coroutines.CompletableDeferred<Unit>()
                            send(AgentEvent.ToolCallFinished(br.id, br.toolName, br.result, br.isError,
                                attachments = br.attachments, persisted = persisted))
                            persisted.await()
                        }
                        if (notifySessionId != null && notifications.isNotEmpty()) {
                            agentNotificationCenter.ack(notifySessionId, notifications.map { it.seq })
                        }
                        actionQueue.addLast(AgentAction.ToolBatchFinished(batchResults))
                    }
                }
            }
        }
        
        state.error?.let { send(AgentEvent.Failed(it, state.errorCode)) }
        send(AgentEvent.Completed)
    }

    private fun isContextOverflow(error: Throwable): Boolean {
        if (error is StreamApiException && error.code == "context_window_exceeded") return true
        val text = error.message.orEmpty().lowercase()
        return listOf("context_length_exceeded", "context_window_exceeded", "maximum context length",
            "prompt is too long", "input token limit").any { it in text }
    }

    private suspend fun activeModelSupportsVision(sessionId: String?): Boolean {
        val config = resolveProviderConfig(sessionId) ?: return false
        val metadata = modelMetadataService.resolve(config.id, config.type, config.effectiveModel)
        return metadata.supportsVision
    }

    /**
     * Process the pictures in the message according to the model’s visual capabilities before sending:
     * - Support vision: return as is.
     * - Not supported: Strip all images (only affects this sending, no persistent data is left), the images in history/input will not be sent as they are
     *   The non-multimodal model causes the request to fail; the image context can still be used normally after switching back to the multimodal model.
     */
    private fun sanitizeImagesForModel(
        messages: List<AgentMessage>,
        supportsVision: Boolean
    ): List<AgentMessage> {
        if (supportsVision) return messages
        return messages.map { msg ->
            when (msg) {
                is AgentMessage.UserMessage ->
                    if (msg.images.isEmpty()) msg
                    else msg.copy(images = emptyList(), content = msg.content.ifBlank { "(Images omitted: the current model does not support image input)" })
                is AgentMessage.ToolResultMessage ->
                    if (msg.images.isEmpty()) msg else msg.copy(images = emptyList())
                is AgentMessage.AssistantMessage -> msg
            }
        }
    }

    /**
     * Inject "related skills" reminders in each round (compared to Claude Code's "Skills relevant to your task:"):
     * The skill list in the system prompt is only injected once per session. The model will be forgotten after running a few rounds of tools; before the current round of requests is sent,
     * Based on the latest user news, push the most relevant skills and their descriptions to him, increasing the `loadSkill` call rate.
     *
     * is only appended to the end of the latest user message in this round and will not be dropped into the library: the system prompts and historical messages remain unchanged byte by byte.
     * provider prefix cache hits as usual (KV Cache friendly).
     * Main agent injection only: The tool whitelist of the subagent may not include loadSkill, and its prompt word may not be injected with the skill list.
     * The first skill scan has been completed and cached when the system prompts to build. Normally, this is pure memory calculation;
     * Defensively cuts IO threads to avoid blocking IO under the real machine ROOT channel from blocking the main thread.
     */
    private suspend fun withSkillHint(
        messages: List<AgentMessage>,
        ctx: AgentContext,
        tools: List<AgentTool>
    ): List<AgentMessage> {
        if (ctx.agentDefinition != null) return messages
        if (tools.none { it.name == "loadSkill" }) return messages
        val lastUserIndex = messages.indexOfLast { it is AgentMessage.UserMessage }
        if (lastUserIndex < 0) return messages
        val lastUser = messages[lastUserIndex] as AgentMessage.UserMessage
        if (lastUser.content.isBlank()) return messages
        val hint = withContext(Dispatchers.IO) {
            runCatching { promptProvider.buildSkillHint(ctx, lastUser.content) }.getOrNull()
        } ?: return messages
        return messages.toMutableList().apply {
            this[lastUserIndex] = lastUser.copy(content = lastUser.content.trimEnd() + "\n\n" + hint)
        }
    }

    /**
     * Compression wheel dedicated provider analysis. If the user configures a compression-specific model and the provider exists, is enabled, and has an apiKey,
     * then returns a new independent AIProvider instance; otherwise returns null (the current chat model is used).
     */
    private suspend fun resolveCompactionFallbackProvider(sessionId: String? = null): AIProvider? {
        val providerId = compactionModelSettingsRepository.getCompactionProviderId().trim()
        if (providerId.isEmpty()) return null
        val model = compactionModelSettingsRepository.getCompactionModel().trim()
        if (model.isEmpty()) return null
        val config = aiProviderRepository.getProviderById(providerId) ?: return null
        if (!config.isEnabled || !config.hasUsableApiKey) return null
        return createStandaloneProvider(config.copy(selectedModel = model), sessionId)
    }

    /**
     * Special provider resolution for title generation. If the user configures a special model for title summary and the provider exists, is enabled, and has an apiKey,
     * then returns a new independent AIProvider instance; otherwise returns null (the current chat model is used).
     */
    private suspend fun resolveTitleFallbackProvider(sessionId: String?): AIProvider? {
        val providerId = titleModelSettingsRepository.getTitleProviderId().trim()
        if (providerId.isEmpty()) return null
        val model = titleModelSettingsRepository.getTitleModel().trim()
        if (model.isEmpty()) return null
        val config = aiProviderRepository.getProviderById(providerId) ?: return null
        if (!config.isEnabled || !config.hasUsableApiKey) return null
        return createStandaloneProvider(config.copy(selectedModel = model), sessionId)
    }

    /**
     * AI command inspector dedicated provider resolution. If the user configures an inspector-specific model and the provider exists, is enabled, and has an apiKey,
     * then returns a new independent AIProvider instance; otherwise returns null (the current chat model is used).
     */
    private suspend fun resolveReviewerFallbackProvider(sessionId: String?): AIProvider? {
        val providerId = reviewerModelSettingsRepository.getReviewerProviderId().trim()
        if (providerId.isEmpty()) return null
        val model = reviewerModelSettingsRepository.getReviewerModel().trim()
        if (model.isEmpty()) return null
        val config = aiProviderRepository.getProviderById(providerId) ?: return null
        if (!config.isEnabled || !config.hasUsableApiKey) return null
        return createStandaloneProvider(config.copy(selectedModel = model), sessionId)
    }

    /** AI command review conclusion: [Allow] to release directly; [Escalate] to fall back to the manual pop-up window (with the danger description of the censor, which can be empty). */
    private sealed interface AiReviewResult {
        data object Allow : AiReviewResult
        data class Escalate(val reason: String?) : AiReviewResult
    }

    /**
     * Independent review of commands in the "autonomous execution" gear: by default, it follows the current chat model, and is used if the reviewer-specific model is configured.
     * The prompt word comes from `agent/command-reviewer.md` of [SystemPromptProvider].
     * Call failure/parsing failure/UNSURE will always return [AiReviewResult.Escalate] and fall back manually (safety).
     */
    private suspend fun reviewCommandWithAi(command: String, sessionId: String?): AiReviewResult {
        return try {
            val provider = resolveReviewerFallbackProvider(sessionId) ?: getEffectiveProvider(sessionId)
            val prompt = promptProvider.resolvePrompt(COMMAND_REVIEWER_FILE)
                .replace(LEADING_COMMENT, "") + reviewerLanguageInstruction()
            val callStartWall = System.currentTimeMillis()
            val callStartElapsed = SystemClock.elapsedRealtime()
            var callCompleted = false
            var callError: String? = null
            var usage: AIResponse? = null
            val response = try {
                val resp = provider.complete(
                    systemPrompt = prompt,
                    messages = listOf(AgentMessage.UserMessage(content = "Command under review:\n```sh\n$command\n```")),
                    tools = emptyList()
                )
                usage = resp
                callCompleted = true
                resp
            } catch (e: CancellationException) {
                callError = "cancelled"
                throw e
            } catch (e: Exception) {
                callError = e.message ?: e.javaClass.simpleName
                throw e
            } finally {
                val durationMillis = (SystemClock.elapsedRealtime() - callStartElapsed).toInt()
                // Same as executeEvents: suspend is not called during cancellation and expansion, and is dispatched to the non-cancellable scope.
                val record = LlmCallRecordEntity(
                    sessionId = sessionId,
                    providerId = provider.providerId.ifBlank { null },
                    model = provider.model,
                    kind = "command_review",
                    inputTokens = usage?.inputTokens ?: 0,
                    outputTokens = usage?.outputTokens ?: 0,
                    cachedInputTokens = usage?.cachedInputTokens ?: 0,
                    cacheCreationTokens = usage?.cacheCreationTokens ?: 0,
                    ttfbMillis = null,
                    durationMillis = durationMillis,
                    status = if (callCompleted) "success" else "error",
                    errorMessage = callError,
                    stopReason = usage?.stopReason,
                    createdAt = callStartWall
                )
                recordScope.launch { runCatching { llmCallRecordDao.insert(record) } }
            }
            parseReviewVerdict(response.content)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FileLogger.w(TAG, "AI command review failed and fell back to manual confirmation", e)
            AiReviewResult.Escalate(null)
        }
    }

    /**
     * Additional instructions for the censor warning language: REASON is for people who click on the "Reject/Doubt" pop-up window.
     * The application interface language must be followed (for example, if the Chinese interface is written in Chinese), otherwise the English warning will be useless to the user.
     * Only the natural language part of REASON is constrained, and machine parsed keywords such as VERDICT/ALLOW/DENY/UNSURE are still in English.
     */
    private suspend fun reviewerLanguageInstruction(): String {
        val tag = languageSettingsRepository.snapshot() ?: Locale.getDefault().toLanguageTag()
        val name = when (tag.substringBefore('-').lowercase()) {
            "zh" -> "Simplified Chinese"
            "en" -> "English"
            "ja" -> "Japanese"
            "ko" -> "Korean"
            "ru" -> "Russian"
            "fr" -> "French"
            "de" -> "German"
            "es" -> "Spanish"
            else -> null
        }
        val lang = name ?: "the language identified by BCP-47 tag \"$tag\""
        return "\n\n<language>\nThe human approver reads $lang. " +
            "Write the REASON line in $lang. " +
            "Keep the literal keywords \"VERDICT:\", \"ALLOW\", \"DENY\", \"UNSURE\", \"REASON:\" in English exactly as specified.\n</language>"
    }

    /** Parsing inspector output: first line `VERDICT: ALLOW|DENY|UNSURE`, DENY/UNSURE can take `REASON:` lines. */
    private fun parseReviewVerdict(content: String): AiReviewResult {        val lines = content.lines()
        val verdictLine = lines.firstOrNull { it.trim().startsWith("VERDICT:", ignoreCase = true) }
            ?: return AiReviewResult.Escalate(null)
        val verdict = verdictLine.substringAfter(':').trim().uppercase()
        val reason = lines.firstOrNull { it.trim().startsWith("REASON:", ignoreCase = true) }
            ?.substringAfter(':')?.trim()?.takeIf { it.isNotEmpty() }
        return when (verdict) {
            "ALLOW" -> AiReviewResult.Allow
            "DENY" -> AiReviewResult.Escalate(reason ?: "The AI reviewer judged this command as risky")
            else -> AiReviewResult.Escalate(reason)
        }
    }

    /**
     * Generate titles for new conversations: by default, it follows the current chat model, and is used if a special model for title summary is configured.
     * The prompt word comes from `agent/title-generator.md` of [SystemPromptProvider].
     * Return null when the generation fails or the title cannot be obtained (the caller retains the temporary title).
     */
    override suspend fun generateTitle(sessionId: String, request: String): String? = runCatching {
        val provider = resolveTitleFallbackProvider(sessionId) ?: getEffectiveProvider(sessionId)
        val prompt = promptProvider.resolvePrompt(TITLE_GENERATOR_FILE)
            .replace(LEADING_COMMENT, "")
        val callStartWall = System.currentTimeMillis()
        val callStartElapsed = SystemClock.elapsedRealtime()
        var callCompleted = false
        var callError: String? = null
        var usage: AIResponse? = null
        val response = try {
            val resp = provider.complete(
                systemPrompt = prompt,
                messages = listOf(AgentMessage.UserMessage(content = request)),
                tools = emptyList()
            )
            usage = resp
            callCompleted = true
            resp
        } catch (e: CancellationException) {
            callError = "cancelled"
            throw e
        } catch (e: Exception) {
            callError = e.message ?: e.javaClass.simpleName
            throw e
        } finally {
            val durationMillis = (SystemClock.elapsedRealtime() - callStartElapsed).toInt()
            // Same as executeEvents: suspend is not called during cancellation and expansion, and is dispatched to the non-cancellable scope.
            val record = LlmCallRecordEntity(
                sessionId = sessionId,
                providerId = provider.providerId.ifBlank { null },
                model = provider.model,
                kind = "title",
                inputTokens = usage?.inputTokens ?: 0,
                outputTokens = usage?.outputTokens ?: 0,
                cachedInputTokens = usage?.cachedInputTokens ?: 0,
                cacheCreationTokens = usage?.cacheCreationTokens ?: 0,
                ttfbMillis = null,
                durationMillis = durationMillis,
                status = if (callCompleted) "success" else "error",
                errorMessage = callError,
                stopReason = usage?.stopReason,
                createdAt = callStartWall
            )
            recordScope.launch { runCatching { llmCallRecordDao.insert(record) } }
        }
        response.content.trim().take(TITLE_MAX_CHARS).ifBlank { null }
    }.onFailure { e ->
        FileLogger.w(TAG, "Failed to generate session title", e)
    }.getOrNull()

    override suspend fun generateCommitMessage(diff: String): String? = runCatching {
        if (diff.isBlank()) return@runCatching null
        val provider = getEffectiveProvider(sessionId = null)
        val prompt = promptProvider.resolvePrompt(COMMIT_GENERATOR_FILE)
            .replace(LEADING_COMMENT, "")
        val truncatedDiff = diff.take(12000)
        val resp = provider.complete(
            systemPrompt = prompt,
            messages = listOf(AgentMessage.UserMessage(content = "git diff:\n```diff\n$truncatedDiff\n```")),
            tools = emptyList()
        )
        val line = resp.content.lines().firstOrNull { it.isNotBlank() }?.trim()
            ?.removeSurrounding("`")
            ?.removePrefix("\"")
            ?.removeSuffix("\"")
            ?.trim()
        line?.take(100)?.ifBlank { null }
    }.onFailure { e ->
        FileLogger.w(TAG, "Failed to generate submission information", e)
    }.getOrNull()

    /**
     * Drop the images (base64) directly from the model to `~/.vyme/generated-images/` and return images with container path
     * UI attachments corresponding to one-to-one (the attachments only contain paths without base64, and the database rows will not be exploded when dropped into the database).
     */
    private suspend fun persistModelImages(images: List<AgentImage>): Pair<List<AgentImage>, List<AgentAttachment>> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val persisted = mutableListOf<AgentImage>()
            val attachments = mutableListOf<AgentAttachment>()
            images.forEach { image ->
                runCatching {
                    val estimatedBytes = image.base64Data.length.toLong() * 3 / 4
                    if (estimatedBytes > MAX_GENERATED_IMAGE_BYTES) return@runCatching
                    val bytes = Base64.decode(image.base64Data, Base64.DEFAULT)
                    if (bytes.isEmpty() || bytes.size > MAX_GENERATED_IMAGE_BYTES) return@runCatching
                    val unique = "${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}"
                    val targetPath = "$GENERATED_IMAGE_DIR/gen_$unique.${extForMime(image.mimeType)}"
                    fileAccess.writeBytes(targetPath, bytes, overwrite = false)
                    val displayPath = fileAccess.toDisplayPath(targetPath)
                    val localFile = fileAccess.copyToLocal(targetPath)
                    persisted.add(image.copy(path = displayPath))
                    attachments.add(
                        AgentAttachment(
                            fileName = targetPath.substringAfterLast('/'),
                            containerPath = displayPath,
                            localPath = localFile.absolutePath,
                            mimeType = image.mimeType,
                            sizeBytes = bytes.size.toLong(),
                            isImage = true
                        )
                    )
                }
            }
            persisted to attachments
        }

    private fun extForMime(mime: String): String = when (mime.lowercase()) {
        "image/jpeg" -> "jpg"
        "image/webp" -> "webp"
        else -> "png"
    }

    private fun checkAndUpdateMode(toolCall: ToolCall, isError: Boolean, currentContext: AgentContext): Pair<AgentContext, Boolean> {
        if (toolCall.name == "planMode" && !isError) {
            val action = (toolCall.arguments["action"] as? JsonPrimitive)?.content?.trim()?.lowercase()
                ?: toolCall.arguments["action"]?.toString()?.replace("\"", "")?.trim()?.lowercase()
            when (action) {
                // Remember the current mode when entering PLAN; revert to it when exiting (return to the original mode instead of BUILD after the planning round trip of BUILD/ASK→PLAN is completed).
                "enter" -> if (currentContext.mode != AgentMode.PLAN) {
                    return currentContext.copy(mode = AgentMode.PLAN, modeBeforePlan = currentContext.mode) to true
                }
                "exit" -> if (currentContext.mode == AgentMode.PLAN) {
                    return currentContext.copy(mode = currentContext.modeBeforePlan ?: AgentMode.BUILD) to true
                }
            }
        }
        return currentContext to false
    }

    /**
     * Current mode reminder: injected with the latest user messages (drawing ideas from opencode SessionReminders).
     * The mode prompt word does not enter the system - once the switch is made, the system must be rebuilt and the prefix cache must be interrupted;
     * Changed to message-level reminder: Each user request is spelled at the end of the latest user message, the position is at the end of the message flow, and the prefix remains stable.
     */
    private fun buildModeReminder(mode: AgentMode): String? = when (mode) {
        AgentMode.PLAN -> promptProvider.resolvePrompt(MODE_REMINDER_PLAN_FILE)
            .replace(LEADING_COMMENT, "")
            .trim()
            .let { "[Mode reminder] $it" }
        AgentMode.ASK -> promptProvider.resolvePrompt(MODE_REMINDER_ASK_FILE)
            .replace(LEADING_COMMENT, "")
            .trim()
            .let { "[Mode reminder] $it" }
        AgentMode.BUILD -> null
    }

    /**
     * The result of injecting the notification to be sent into the tool: priority is given to the `notifications` field at the top level of transport JSON, and the result is still legal JSON.
     * UI's formatToolResult (read-only data/message) and various structured parsing are not affected.
     * When raw has been appended by plain text such as mode switching prompt and is no longer legal JSON, it will degrade to text append.
     */
    /**
     * Get the mode reminder that should be injected this time: only if the mode is different from the last injection (including the first time), the text will be returned and recorded, otherwise it will be null.
     */
    private fun takeModeReminderIfChanged(sessionId: String?, mode: AgentMode): String? {
        if (sessionId == null) return buildModeReminder(mode)
        if (lastInjectedMode[sessionId] == mode) return null
        lastInjectedMode[sessionId] = mode
        return buildModeReminder(mode)
    }

    /** After the tool is successfully called, the mode status notification of the planMode tool result is entered (visible in the current round, no need to wait for the next user message). */
    private fun buildModeSwitchNotice(mode: AgentMode): String = when (mode) {
        AgentMode.PLAN -> "\n\n" + promptProvider.resolvePrompt(MODE_REMINDER_PLAN_FILE)
            .replace(LEADING_COMMENT, "")
            .trim()
        AgentMode.BUILD -> "\n\n[Mode change] The plan was approved. You are now in BUILD mode and may start implementing it."
        AgentMode.ASK -> "\n\n[Mode change] The plan was approved. You are back in ASK mode: stay read-only, answer follow-up questions, and do not make changes."
    }

    /** Prompt for inserting the tool result when the user manually switches modes externally (interface); distinguish it from the AI ​​self-cut [buildModeSwitchNotice] to avoid mistakenly saying "the plan has been approved". */
    private fun buildExternalModeSwitchNotice(mode: AgentMode): String = when (mode) {
        AgentMode.PLAN -> "\n\n" + promptProvider.resolvePrompt(MODE_REMINDER_PLAN_FILE)
            .replace(LEADING_COMMENT, "")
            .trim()
        AgentMode.BUILD -> "\n\n[Mode change] The user switched to BUILD mode; write operations are allowed."
        AgentMode.ASK -> "\n\n[Mode change] The user switched to ASK mode: stay read-only, answer and explore, and do not make changes."
    }

    private suspend fun requestPermissionIfNeeded(
        tool: AgentTool?,
        callId: String,
        arguments: Map<String, JsonElement>,
        argsPreview: String,
        mode: AgentMode,
        sessionId: String?
    ): PermissionCheckResult {
        if (tool == null) {
            return PermissionCheckResult(true)
        }

        // When planMode exits PLAN, there will be a plan review panel to review user decisions.
        // The permission pop-up window here is redundant and is allowed directly; there is no follow-up review panel in the direction of entering PLAN, and the permission pop-up window is still displayed.
        if (tool.name == "planMode" && mode == AgentMode.PLAN) {
            val action = (arguments["action"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()
            if (action == "exit") {
                return PermissionCheckResult(true)
            }
        }

        val eval = policyEngine.evaluate(tool, tool.name, arguments, mode)
        if (eval.verdict == ToolPermissionPolicyEngine.Verdict.DENY) {
            val reason = eval.denyReason ?: "This tool is blocked by the project safety policy"
            val code = if (mode == AgentMode.PLAN) "PLAN_MODE_REJECTED" else "SYSTEM_DENIED"
            return PermissionCheckResult(false, reason, code)
        }

        if (tool.permissionPolicy == ToolPermissionPolicy.AUTO_APPROVE) {
            return PermissionCheckResult(true)
        }

        return when (eval.verdict) {
            ToolPermissionPolicyEngine.Verdict.ALLOW -> PermissionCheckResult(true)
            ToolPermissionPolicyEngine.Verdict.DENY -> PermissionCheckResult(false)
            ToolPermissionPolicyEngine.Verdict.ASK -> {
                // "Autonomous execution" gear: first submitted to the AI command reviewer for independent review, and directly released if passed;
                // Manual pop-up window for rejection/uncertainty/failure (with a danger statement given by the censor when rejecting).
                var aiReviewNote: String? = null
                if (eval.aiReviewable) {
                    val command = ((arguments["command"] ?: arguments["input"]) as? JsonPrimitive)?.contentOrNull
                    if (command != null) {
                        when (val review = reviewCommandWithAi(command, sessionId)) {
                            is AiReviewResult.Allow -> return PermissionCheckResult(true)
                            is AiReviewResult.Escalate -> aiReviewNote = review.reason
                        }
                    }
                }
                val base = tool.buildPermissionRequest(callId, arguments, argsPreview)
                val request = base.copy(
                    title = eval.askTitle ?: base.title,
                    rememberablePatterns = eval.rememberablePatterns,
                    rememberDisabledReason = eval.rememberDisabledReason,
                    sessionId = sessionId.orEmpty(),
                    reviewNote = aiReviewNote
                )
                when (permissionManager.awaitApproval(request)) {
                    PermissionChoice.REJECT -> PermissionCheckResult(false, "The user declined this tool", "USER_REJECTED")
                    PermissionChoice.ONCE -> PermissionCheckResult(true)
                    PermissionChoice.ALWAYS -> {
                        if (eval.rememberablePatterns.isNotEmpty()) {
                            policyEngine.remember(tool.name, eval.rememberablePatterns, PermissionScope.PROJECT)
                        }
                        PermissionCheckResult(true)
                    }
                }
            }
        }
    }
}
