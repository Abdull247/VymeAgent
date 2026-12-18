package vyme.ai.agent.feature.agent.domain.provider

import vyme.ai.agent.feature.agent.data.remote.anthropic.AnthropicApi
import vyme.ai.agent.feature.agent.data.remote.anthropic.AnthropicMessageRequest
import vyme.ai.agent.feature.agent.data.remote.anthropic.AnthropicMessage
import vyme.ai.agent.feature.agent.data.remote.anthropic.AnthropicContentBlock
import vyme.ai.agent.feature.agent.data.remote.anthropic.AnthropicThinkingConfig
import vyme.ai.agent.feature.agent.data.remote.anthropic.AnthropicOutputConfig
import vyme.ai.agent.feature.agent.data.remote.anthropic.AnthropicToolDefinition
import vyme.ai.agent.core.util.AILogger
import vyme.ai.agent.feature.agent.domain.model.AgentImage
import vyme.ai.agent.feature.agent.domain.model.AgentMessage
import vyme.ai.agent.feature.agent.domain.tool.AgentTool
import vyme.ai.agent.feature.agent.domain.tool.ToolCall
import vyme.ai.agent.feature.agent.domain.tool.modelToolResultText
import vyme.ai.agent.feature.settings.domain.model.ProviderType
import vyme.ai.agent.feature.settings.domain.model.defaultProviderApiPath
import com.google.gson.JsonParser
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import javax.inject.Inject
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

class AnthropicAdapter @Inject constructor(
    private val api: AnthropicApi
) : AIProvider {

    override var apiKey = ""
    override var keySwitcher: (suspend (Throwable, String, Set<String>) -> KeySwitchOutcome?)? = null
    override var baseUrl = "https://api.anthropic.com/"
    override var useFullUrl = false
    override var useResponseApi = false
    override var model = "claude-3-5-sonnet-20241022"
    override var providerId = ""
    override var logSessionId: String? = null
    override var firstByteTimeoutMs: Long = FIRST_BYTE_TIMEOUT_MS
    override var streamIdleTimeoutMs: Long = 0L
    override var maxNetworkRetries: Int = MAX_NETWORK_RETRIES

    /** Whether to enable explicit cache breakpoints (cache_control). Enabled by default; turned off by the setting item when the third-party compatible gateway strictly verifies unknown fields. */
    var cacheBreakpointsEnabled: Boolean = true

    /** Custom request header: written out after replacing the placeholder, completely covering the default header with the same name. When */
    override var customHeaders: Map<String, String> = emptyMap()

    override var maxOutputTokens: Int? = null

    // is null, the request body does not contain temperature (Gson skips the null field), and it is left to the server for default; when thinking is turned on, the official requirement must be without it.
    override var temperature: Float? = null

    private fun extraHeaders(): Map<String, String> =
        resolveCustomHeaders(customHeaders, logSessionId, apiKey)

    override suspend fun complete(
        systemPrompt: String,
        messages: List<AgentMessage>,
        tools: List<AgentTool>,
        reasoningEffort: String?
    ): AIResponse {
        val anthropicMessages = convertToAnthropicMessages(messages, cacheBreakpointsEnabled)

        val toolDefs = tools.takeIf { it.isNotEmpty() }?.mapIndexed { index, tool ->
            AnthropicToolDefinition(
                name = tool.name,
                description = tool.description,
                input_schema = tool.toJsonSchema(),
                // The breakpoint budget is limited (maximum 4 per request), and tools only hit the last one.
                cache_control = if (cacheBreakpointsEnabled && index == tools.lastIndex) CACHE_BREAKPOINT else null
            )
        }

        val url = if (useFullUrl) baseUrl else joinUrl(baseUrl, defaultProviderApiPath(ProviderType.ANTHROPIC))
        val (thinking, outputConfig) = buildThinkingConfig(reasoningEffort)
        val request = AnthropicMessageRequest(
            model = model,
            messages = anthropicMessages,
            system = buildSystemPayload(systemPrompt),
            max_tokens = resolveMaxTokens(thinking),
            temperature = if (thinking != null) null else temperature,
            thinking = thinking,
            output_config = outputConfig,
            tools = toolDefs,
            stream = false
        )
        val seq = AILogger.logRequest(logSessionId, "Anthropic", model, "POST", url, request)

        val triedKeys = mutableSetOf(apiKey)
        val response = try {
            retryStaircase(
                maxRetries = maxNetworkRetries,
                onKeyFailure = { e, _ -> switchKeyOnFailure(e, triedKeys) != null }
            ) {
                api.createMessage(url = url, apiKey = apiKey, extraHeaders = extraHeaders(), request = request)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val enriched = e.enrichWithHttpErrorBody()
            AILogger.logError(logSessionId, "Anthropic", enriched, seq)
            throw enriched
        }
        AILogger.logResponse(logSessionId, "Anthropic", response, seq)

        var contentText = ""
        var thinkingText = ""
        var signature: String? = null
        val toolCalls = mutableListOf<ToolCall>()
        // thinking / redacted_thinking blocks are retained in their original order and must not be modified or rearranged when returned.
        val thinkingBlocks = mutableListOf<AnthropicContentBlock>()

        for (block in response.content) {
            when (block.type) {
                "text" -> contentText += block.text ?: ""
                "thinking" -> {
                    thinkingText += block.thinking ?: ""
                    signature = block.signature ?: signature
                    thinkingBlocks.add(block)
                }
                "redacted_thinking" -> thinkingBlocks.add(block)
                "tool_use" -> {
                    val arguments = block.input?.let { mapToJson(it) } ?: JsonObject(emptyMap())
                    toolCalls.add(
                        ToolCall(
                            id = block.id ?: "",
                            name = block.name ?: "",
                            arguments = arguments
                        )
                    )
                }
            }
        }

        return AIResponse(content = contentText, toolCalls = toolCalls, stopReason = response.stop_reason, stopDetail = response.stop_details?.explanation, reasoning = thinkingText.ifEmpty { null }, signature = signature, thinkingBlocksJson = encodeThinkingBlocks(thinkingBlocks), inputTokens = totalInputTokens(response.usage.input_tokens, response.usage.cache_read_input_tokens, response.usage.cache_creation_input_tokens), outputTokens = response.usage.output_tokens, cachedInputTokens = response.usage.cache_read_input_tokens ?: 0, cacheCreationTokens = response.usage.cache_creation_input_tokens ?: 0)
    }

    override fun completeStream(
        systemPrompt: String,
        messages: List<AgentMessage>,
        tools: List<AgentTool>,
        reasoningEffort: String?
    ): Flow<AIStreamChunk> = flow {
        val anthropicMessages = convertToAnthropicMessages(messages, cacheBreakpointsEnabled)
        val toolDefs = tools.takeIf { it.isNotEmpty() }?.mapIndexed { index, tool ->
            AnthropicToolDefinition(
                name = tool.name,
                description = tool.description,
                input_schema = tool.toJsonSchema(),
                cache_control = if (cacheBreakpointsEnabled && index == tools.lastIndex) CACHE_BREAKPOINT else null
            )
        }

        val url = if (useFullUrl) baseUrl else joinUrl(baseUrl, defaultProviderApiPath(ProviderType.ANTHROPIC))
        val (thinking, outputConfig) = buildThinkingConfig(reasoningEffort)
        val request = AnthropicMessageRequest(
            model = model,
            messages = anthropicMessages,
            system = buildSystemPayload(systemPrompt),
            max_tokens = resolveMaxTokens(thinking),
            temperature = if (thinking != null) null else temperature,
            thinking = thinking,
            output_config = outputConfig,
            tools = toolDefs,
            stream = true
        )
        val seq = AILogger.logRequest(logSessionId, "Anthropic", model, "POST", url, request)
        // Raw SSE is placed in batches (see AILogger.beginRawSse), and this round ends with finally.
        val sseLog = AILogger.beginRawSse(logSessionId, "Anthropic", seq)

        // The entire streaming request can be retried; the upper layer will receive the Retrying event and clear the displayed text before retrying.
        val triedKeys = mutableSetOf(apiKey)
        try {
            streamWithStaircaseRetry(
                maxRetries = maxNetworkRetries,
                onKeyFailure = { e, canRetry ->
                    val outcome = switchKeyOnFailure(e, triedKeys)
                    if (outcome != null && canRetry) {
                        emit(AIStreamChunk.KeySwitched(outcome.newIndex, outcome.total))
                        true
                    } else false
                },
                attemptOnce = { onContent ->
                    withFirstContentTimeout(firstByteTimeoutMs) { firstContent ->
            val textBuilder = StringBuilder()
            val budget = StreamBudget()
            // content block index -> tool_use in accumulation (only tool_use block creates entries, order preserving).
            val toolBlocks = LinkedHashMap<Int, ToolBlockAcc>()
            var stopReason: String? = null
            var stopDetail: String? = null
            // Reached the end of the stream without receiving message_stop (peer EOF/agent disconnected early/network switching).
            // Downgrade delivery when there is already text instead of failing the whole round. See [logStreamTruncated] for details.
            var truncatedByNetwork = false
            var sseLines = 0
            var streamInputTokens = 0
            var streamOutputTokens = 0
            var streamCachedInputTokens = 0
            var streamCacheCreationTokens = 0
            // The encrypted signature of the thinking block (carried by the signature_delta event) is thrown back with the Final for the tool to loop back.
            var signature: String? = null
            // content block index -> thinking / redacted_thinking accumulation; slot by index to avoid multiple thinking blocks being merged in one round.
            val thinkingBlocks = LinkedHashMap<Int, ThinkingBlockAcc>()

            val body = firstContent.awaitBody(api.streamMessage(url = url, apiKey = apiKey, extraHeaders = extraHeaders(), request = request))

            body.use { rb ->
                firstContent.attach { rb.close() }
                val idleWatchdog = launchStreamIdleWatchdog(streamIdleTimeoutMs) { firstContent.closeBody() }
                val closeHandle = coroutineContext[Job]?.invokeOnCompletion {
                    runCatching { rb.close() }
                }
                try {
                    val reader = rb.charStream().buffered()
                    // After receiving the message_stop event from the server, the break ends normally; readLine() returns null Description
                    // The end mark has not yet arrived and the connection is lost (network interruption/TCP reset/agent disconnected early).
                    // Only when the text has not been received, an exception is thrown and retry/logging takes over - then resending is safe and possible to get a complete answer;
                    // Downgrade delivery after the word has been spoken (the output is marked to be truncated and automatically continued by the Agent loop),
                    // Otherwise, users will see that the entire round has failed and all previously streamed content will be invalidated.
                    while (true) {
                        coroutineContext.ensureActive()
                        val line = reader.readLine()
                        if (line == null) {
                            if (!textBuilder.isSalvageableAfterTruncation()) {
                                throw IOException("SSE stream interrupted: no message_stop terminator received (possible network drop)")
                            }
                            truncatedByNetwork = true
                            logStreamTruncated("Anthropic", textBuilder.length, sseLines)
                            break
                        }
                        sseLines++
                        idleWatchdog.touch()
                        if (!line.startsWith("data:")) continue
                        val data = line.removePrefix("data:").trim()
                        if (data.isEmpty()) continue
                        sseLog.append(line)
                        val obj = runCatching { JsonParser.parseString(data).asJsonObject }.getOrNull() ?: continue
                        // Single-line SSE analysis: Field types of different upstreams/models occasionally differ, Gson’s getAsJsonObject/getAsJsonArray
                        // ClassCastException will be thrown directly when the type does not match, and asString/asInt will throw UnsupportedOperationException for non-original values.
                        // Single-line exceptions should not interrupt the entire stream - loose parsing, only skip the line if an error occurs; CancellationException must be passed.
                        try {
                            when (obj.get("type")?.asString) {
                                "error" -> {
                                    val errObj = obj.getAsJsonObject("error")
                                    val code = errObj?.get("type")?.takeIf { !it.isJsonNull }?.asString
                                    val msg = errObj?.get("message")?.takeIf { !it.isJsonNull }?.asString ?: "Unknown error"
                                    throw StreamApiException(code, msg)
                                }
                                "message_start" -> {
                                    val usage = obj.get("message")?.takeIf { it.isJsonObject }?.asJsonObject
                                        ?.get("usage")?.takeIf { it.isJsonObject }?.asJsonObject
                                    streamInputTokens = usage?.get("input_tokens")?.takeIf { !it.isJsonNull }?.asInt ?: 0
                                    // The number of cache hits/writes is returned in the usage of message_start; some upstream will be completed in message_delta, see the coverage logic of this branch.
                                    streamCachedInputTokens = usage?.get("cache_read_input_tokens")?.takeIf { !it.isJsonNull }?.asInt ?: 0
                                    streamCacheCreationTokens = usage?.get("cache_creation_input_tokens")?.takeIf { !it.isJsonNull }?.asInt ?: 0
                                }
                                "content_block_start" -> {
                                    val index = obj.get("index")?.asInt ?: continue
                                    val block = obj.getAsJsonObject("content_block")
                                    when (block?.get("type")?.asString) {
                                        "tool_use" -> {
                                            firstContent.receivedContent()
                                            onContent()
                                            val name = block.get("name")?.asString ?: ""
                                            toolBlocks[index] = ToolBlockAcc(
                                                id = block.get("id")?.asString ?: "",
                                                name = name
                                            )
                                            // The tool name arrives before the parameters: immediately tell the UI "what the model is going to adjust",
                                            // Avoid stopping at "Thinking" during parameter streaming
                                            if (name.isNotEmpty()) emit(AIStreamChunk.ToolCallDeclared(name))
                                        }
                                        "thinking" -> thinkingBlocks[index] = ThinkingBlockAcc(type = "thinking").also { acc ->
                                            val initial = block.get("thinking")?.takeIf { !it.isJsonNull }?.asString ?: ""
                                            budget.add(initial)
                                            acc.thinking.append(initial)
                                            if (initial.isNotEmpty()) {
                                                firstContent.receivedContent()
                                                onContent()
                                            }
                                            acc.signature = block.get("signature")?.takeIf { !it.isJsonNull }?.asString
                                        }
                                        // The data of redacted_thinking is given all at once in the start event, and there is no corresponding delta.
                                        "redacted_thinking" -> thinkingBlocks[index] = ThinkingBlockAcc(type = "redacted_thinking").also { acc ->
                                            acc.data = block.get("data")?.takeIf { !it.isJsonNull }?.asString
                                            if (!acc.data.isNullOrEmpty()) {
                                                firstContent.receivedContent()
                                                onContent()
                                            }
                                        }
                                    }
                                }
                                "content_block_delta" -> {
                                    val delta = obj.getAsJsonObject("delta") ?: continue
                                    when (delta.get("type")?.asString) {
                                        "text_delta" -> {
                                            val t = delta.get("text")?.asString ?: ""
                                            if (t.isNotEmpty()) {
                                                budget.add(t)
                                                textBuilder.append(t)
                                                firstContent.receivedContent()
                                                onContent()
                                                emit(AIStreamChunk.TextDelta(t))
                                            }
                                        }
                                        "thinking_delta" -> {
                                            val t = delta.get("thinking")?.asString ?: ""
                                            if (t.isNotEmpty()) {
                                                budget.add(t)
                                                obj.get("index")?.asInt?.let { idx ->
                                                    thinkingBlocks.getOrPut(idx) { ThinkingBlockAcc(type = "thinking") }
                                                        .thinking.append(t)
                                                }
                                                // The thinking content will not be dropped into the library and can be retried and re-streamed. However, when received, it means that the connection is alive and the first byte timeout is cancelled.
                                                firstContent.receivedContent()
                                                onContent()
                                                emit(AIStreamChunk.ReasoningDelta(t))
                                            }
                                        }
                                        "signature_delta" -> {
                                            val sig = delta.get("signature")?.asString ?: ""
                                            if (sig.isNotEmpty()) {
                                                signature = sig
                                                obj.get("index")?.asInt?.let { idx ->
                                                    thinkingBlocks.getOrPut(idx) { ThinkingBlockAcc(type = "thinking") }
                                                        .signature = sig
                                                }
                                            }
                                        }
                                        "input_json_delta" -> {
                                            val index = obj.get("index")?.asInt
                                            val partial = delta.get("partial_json")?.asString ?: ""
                                            budget.add(partial)
                                            if (index != null) toolBlocks[index]?.args?.append(partial)
                                        }
                                    }
                                }
                                "message_stop" -> break
                                "message_delta" -> {
                                    val delta = obj.get("delta")?.takeIf { it.isJsonObject }?.asJsonObject
                                    delta?.get("stop_reason")?.takeIf { !it.isJsonNull }?.asString?.let {
                                        stopReason = it
                                    }
                                    delta?.get("stop_details")?.takeIf { it.isJsonObject }?.asJsonObject
                                        ?.get("explanation")?.takeIf { !it.isJsonNull }?.asString?.let {
                                            stopDetail = it
                                        }
                                    val usage = obj.get("usage")?.takeIf { it.isJsonObject }?.asJsonObject
                                    // The usage of official protocol message_delta only has output_tokens, but some upstreams (such as New API transfer)
                                    // will carry the complete usage here, and input_tokens here is the final value, which may be different from message_start.
                                    // Therefore, it is overwritten as it exists to avoid undercounting the uncached part of the total input.
                                    usage?.get("input_tokens")?.takeIf { !it.isJsonNull }?.asInt?.let {
                                        streamInputTokens = it
                                    }
                                    usage?.get("output_tokens")?.takeIf { !it.isJsonNull }?.asInt?.let {
                                        streamOutputTokens = it
                                    }
                                    usage?.get("cache_read_input_tokens")?.takeIf { !it.isJsonNull }?.asInt?.let {
                                        streamCachedInputTokens = it
                                    }
                                    usage?.get("cache_creation_input_tokens")?.takeIf { !it.isJsonNull }?.asInt?.let {
                                        streamCacheCreationTokens = it
                                    }
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            coroutineContext.ensureActive()
                            // The SSE parsing of this line failed and was skipped; the accumulated text and subsequent lines are not affected.
                        }
                    }
                } finally {
                    idleWatchdog.cancel()
                    closeHandle?.dispose()
                }
            }

            val toolCalls = toolBlocks.values
                // When the flow is cut off, the input parameters will almost certainly be cut in half. The risk of executing the tool (writing files/running commands) with incomplete parameters is far greater than losing the call.
                .filter { !truncatedByNetwork || looksLikeCompleteJsonObject(it.args.toString()) }
                .map { acc ->
                    ToolCall(id = acc.id, name = acc.name, arguments = parseArgs(acc.args.toString()))
                }
            emit(AIStreamChunk.Final(AIResponse(content = textBuilder.toString(), toolCalls = toolCalls, stopReason = if (truncatedByNetwork) STREAM_TRUNCATED_STOP_REASON else stopReason, stopDetail = stopDetail, signature = signature, thinkingBlocksJson = encodeThinkingBlocks(thinkingBlocks.values.map { it.toBlock() }), inputTokens = totalInputTokens(streamInputTokens, streamCachedInputTokens, streamCacheCreationTokens), outputTokens = streamOutputTokens, cachedInputTokens = streamCachedInputTokens, cacheCreationTokens = streamCacheCreationTokens)))
                    }
                },
                onRetry = { attempt, max, error -> emit(AIStreamChunk.Retrying(attempt, max, error)) }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            coroutineContext.ensureActive()
            val enriched = e.enrichWithHttpErrorBody()
            AILogger.logError(logSessionId, "Anthropic", enriched, seq)
            throw enriched
        } finally {
            // Regardless of success/failure/cancellation, write the original SSE that has been received to disk (it will continue from the last interruption when retrying).
            sseLog.finish()
        }
    }.flowOn(Dispatchers.IO)

    /** The tool_use status accumulated by content block index during the streaming process. */
    private class ToolBlockAcc(val id: String, val name: String) {
        val args = StringBuilder()
    }

    /** The accumulated thinking / redacted_thinking status by content block index during streaming. */
    private class ThinkingBlockAcc(val type: String) {
        val thinking = StringBuilder()
        var signature: String? = null
        var data: String? = null

        fun toBlock(): AnthropicContentBlock = AnthropicContentBlock(
            type = type,
            thinking = if (type == "thinking") thinking.toString() else null,
            signature = signature,
            data = data
        )
    }

    /**
     * Maximum output token: Prioritize the output upper limit of model metadata, and fall back to [DEFAULT_MAX_TOKENS] when missing.
     * When thinking is turned on, the thinking budget is included in max_tokens, and space for the text must be left, so it must not be less than the budget + [MIN_CONTENT_TOKENS].
     */
    private fun resolveMaxTokens(thinking: AnthropicThinkingConfig?): Int {
        val limit = maxOutputTokens?.takeIf { it > 0 } ?: DEFAULT_MAX_TOKENS
        val budget = thinking?.budget_tokens ?: return limit
        return maxOf(limit, budget + MIN_CONTENT_TOKENS)
    }

    /** thinking / redacted_thinking Chunks serialized as-is as snapshots; null if no chunks exist. */
    private fun encodeThinkingBlocks(blocks: List<AnthropicContentBlock>): String? =
        blocks.takeIf { it.isNotEmpty() }?.let { gson.toJson(it) }

    /** Snapshot of deserialized [encodeThinkingBlocks]; returns empty list when corrupted or empty, rollback of old logic by caller. */
    private fun decodeThinkingBlocks(json: String): List<AnthropicContentBlock> {
        if (json.isBlank()) return emptyList()
        return runCatching {
            gson.fromJson(json, Array<AnthropicContentBlock>::class.java)?.toList().orEmpty()
        }.getOrDefault(emptyList())
    }

    /**
     * Thinking intensity → Anthropic thinking configuration.
     * - New model (4.6+/5 series, supports adaptive): the effort level is directly transmitted to output_config, and thinking uses adaptive+summarized;
     *   "none" turns off thinking with disabled; "minimal" has no corresponding file and is normalized to low (officially only low/medium/high/xhigh/max).
     * - Old model (4.5 and earlier, budget_tokens only): low/medium/high mapping 1024/4096/8192 (must be less than max_tokens),
     *   minimal is normalized to low, xhigh/max is normalized to high.
     */
    private fun buildThinkingConfig(reasoningEffort: String?): Pair<AnthropicThinkingConfig?, AnthropicOutputConfig?> {
        if (reasoningEffort == null) return null to null
        if (supportsAdaptiveThinking()) {
            if (reasoningEffort == "none") {
                return AnthropicThinkingConfig(type = "disabled") to null
            }
            // There is no minimal file in the official effort, and it is normalized to low to avoid 400 for illegal transparent transmission.
            val effort = if (reasoningEffort == "minimal") "low" else reasoningEffort
            return AnthropicThinkingConfig(type = "adaptive", display = "summarized") to AnthropicOutputConfig(effort = effort)
        }
        val budget = when (reasoningEffort) {
            // Anthropic without minimal file: normalize to the nearest low (to avoid the split of 400 on one side and ignore the other in the same gear). Does
            "minimal", "low" -> 1024
            "medium" -> 4096
            "high", "xhigh", "max" -> 8192
            else -> return null to null
        }
        return AnthropicThinkingConfig(type = "enabled", budget_tokens = budget) to null
    }

    /** support adaptive thinking: 4.6+ and 5 series (claude-<family>-4-6/4-7/4-8 or major version 5). */
    private fun supportsAdaptiveThinking(): Boolean {
        val m = Regex("claude-(?:opus|sonnet|haiku|fable|mythos)-(\\d+)(?:-(\\d+))?").find(model)
        val major = m?.groupValues?.get(1)?.toIntOrNull() ?: return false
        val minor = m?.groupValues?.get(2)?.toIntOrNull()
        return major >= 5 || (major == 4 && (minor ?: 0) >= 6)
    }

    /** Parse the accumulated tool input parameter JSON string into JsonObject; fall back to an empty object when it is empty or illegal. */
    private fun parseArgs(raw: String): JsonObject {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return JsonObject(emptyMap())
        return runCatching { Json.parseToJsonElement(trimmed).jsonObject }.getOrElse { JsonObject(emptyMap()) }
    }

    private fun convertToAnthropicMessages(messages: List<AgentMessage>, addMessageBreakpoint: Boolean): MutableList<AnthropicMessage> {
        val result = mutableListOf<AnthropicMessage>()
        // Defensive tracking: whether the previous assistant message contains tool_use
        var lastAssistantHadToolUse = false
        // The index of the last ordinary user message (non tool_result) in result, for messages breakpoint management.
        var lastPlainUserIndex: Int? = null

        for (message in messages) {
            when (message) {
                is AgentMessage.UserMessage -> {
                    result.add(AnthropicMessage(role = "user", content = message.toAnthropicUserContent()))
                    lastPlainUserIndex = result.lastIndex
                    lastAssistantHadToolUse = false
                }
                is AgentMessage.AssistantMessage -> {
                    val contentBlocks = mutableListOf<AnthropicContentBlock>()
                    // When the tool loops/multiple rounds, the thinking / redacted_thinking blocks of the previous round must be returned as they are and in the original order, otherwise 400 will be returned.
                    // Prioritizes the use of native snapshots (the only form that can satisfy "no modification"); when restoring old data/backup with only a signature, a single block will be returned.
                    val snapshot = decodeThinkingBlocks(message.thinkingBlocksJson)
                    if (snapshot.isNotEmpty()) {
                        contentBlocks.addAll(snapshot)
                    } else if (message.signature.isNotEmpty()) {
                        contentBlocks.add(
                            AnthropicContentBlock(
                                type = "thinking",
                                thinking = message.reasoning,
                                signature = message.signature
                            )
                        )
                    }
                    if (message.content.isNotEmpty()) {
                        contentBlocks.add(AnthropicContentBlock(type = "text", text = message.content))
                    }

                    for (toolCall in message.toolCalls) {
                         @Suppress("UNCHECKED_CAST")
                         val inputMap = jsonElementToMap(JsonObject(toolCall.arguments)) as Map<String, Any>

                         contentBlocks.add(
                            AnthropicContentBlock(
                                type = "tool_use",
                                id = toolCall.id,
                                name = toolCall.name,
                                input = inputMap
                            )
                        )
                    }

                    lastAssistantHadToolUse = message.toolCalls.isNotEmpty()

                    if (contentBlocks.isNotEmpty()) {
                        result.add(AnthropicMessage(role = "assistant", content = contentBlocks))
                    }
                }
                is AgentMessage.ToolResultMessage -> {
                    // Defensive cleanup: skip orphan tool_result without paired tool_use
                    if (!lastAssistantHadToolUse) continue
                    // The file tool feeds the model with simplified projected text (reducing the token returned by the complete diff), and the UI/persistence still uses the complete result.
                    val modelText = message.modelResult
                        ?: modelToolResultText(message.toolName, message.result)
                        ?: message.result
                    val content: Any = if (message.images.isNotEmpty()) {
                        val contentList = mutableListOf<AnthropicContentBlock>()
                        if (modelText.isNotBlank()) {
                            contentList.add(AnthropicContentBlock(type = "text", text = modelText))
                        }
                        message.images.forEach { img ->
                            contentList.add(img.toAnthropicImageBlock())
                        }
                        contentList
                    } else {
                        modelText
                    }
                    val resultBlock = AnthropicContentBlock(
                        type = "tool_result",
                        tool_use_id = message.id,
                        content = content
                    )
                    // For multiple tool_uses in the same assistant, their tool_result must all be put into the following user message:
                    // The official terminal will merge consecutive user messages into one round, but some compatible gateways will not merge and will report directly.
                    // "`tool_use` ids were found without `tool_result` blocks immediately after"。
                    val previous = result.lastOrNull()
                    val previousBlocks = (previous?.content as? List<*>)?.filterIsInstance<AnthropicContentBlock>()
                    if (
                        previous?.role == "user" &&
                        !previousBlocks.isNullOrEmpty() &&
                        previousBlocks.all { it.type == "tool_result" }
                    ) {
                        result[result.lastIndex] = previous.copy(content = previousBlocks + resultBlock)
                    } else {
                        result.add(AnthropicMessage(role = "user", content = listOf(resultBlock)))
                    }
                }
            }
        }

        // messages breakpoint: Hit the text block of the last ordinary user message (Anthropic does not allow hitting the tool_result/thinking/image block).
        // If the last user in the tool loop is tool_result, do not set a breakpoint. Just keep the two breakpoints of system+tools.
        if (addMessageBreakpoint) {
            val idx = lastPlainUserIndex
            if (idx != null) {
                val msg = result[idx]
                val newContent = when (val c = msg.content) {
                    is String -> listOf(
                        AnthropicContentBlock(type = "text", text = c, cache_control = CACHE_BREAKPOINT)
                    )
                    is List<*> -> {
                        val blocks = c.map { it as AnthropicContentBlock }
                        val lastText = blocks.indexOfLast { it.type == "text" }
                        if (lastText >= 0) {
                            blocks.mapIndexed { i, b ->
                                if (i == lastText) b.copy(cache_control = CACHE_BREAKPOINT) else b
                            }
                        } else {
                            blocks
                        }
                    }
                    else -> c
                }
                result[idx] = msg.copy(content = newContent)
            }
        }

        return result
    }

    /** Explicit caching of breakpoint values: Anthropic ephemeral prompt caching. */
    private fun buildSystemPayload(systemPrompt: String): Any? {
        if (systemPrompt.isBlank()) return null
        if (!cacheBreakpointsEnabled) return systemPrompt
        return listOf(
            mapOf(
                "type" to "text",
                "text" to systemPrompt,
                "cache_control" to CACHE_BREAKPOINT
            )
        )
    }

    /** Convert a Map<String, Any> (from Gson) to a JsonObject */
    private fun mapToJson(map: Map<String, Any>): JsonObject {
        val mutable = mutableMapOf<String, kotlinx.serialization.json.JsonElement>()
        for ((k, v) in map) {
            mutable[k] = when (v) {
                is String -> JsonPrimitive(v)
                is Number -> JsonPrimitive(v)
                is Boolean -> JsonPrimitive(v)
                is Map<*, *> -> {
                    @Suppress("UNCHECKED_CAST")
                    mapToJson(v as Map<String, Any>)
                }
                else -> JsonPrimitive(v.toString())
            }
        }
        return JsonObject(mutable)
    }

    /** Convert a JsonObject back to Map<String, Any> for Anthropic API */
    private fun jsonElementToMap(element: kotlinx.serialization.json.JsonElement): Any {
        return when (element) {
            is JsonObject -> element.mapValues { (_, v) -> jsonElementToMap(v) }
            is kotlinx.serialization.json.JsonArray -> element.map { jsonElementToMap(it) }
            is JsonPrimitive -> element.contentOrNull ?: ""
        }
    }

    private fun AgentMessage.UserMessage.toAnthropicUserContent(): Any {
        if (images.isEmpty()) return content

        val blocks = mutableListOf<AnthropicContentBlock>()
        if (content.isNotBlank()) {
            blocks.add(AnthropicContentBlock(type = "text", text = content))
        }
        images.forEach { image ->
            blocks.add(image.toAnthropicImageBlock())
        }
        return blocks
    }

    private fun AgentImage.toAnthropicImageBlock(): AnthropicContentBlock {
        return AnthropicContentBlock(
            type = "image",
            source = mapOf(
                "type" to "base64",
                "media_type" to mimeType,
                "data" to base64Data
            )
        )
    }

    private companion object {
        /** Explicit cache breakpoint: Anthropic ephemeral prompt caching. */
        val CACHE_BREAKPOINT = mapOf("type" to "ephemeral")

        /**
         * Anthropic's `input_tokens` only counts cache misses, and cache_read / cache_creation is added to the total input——
         * is aligned with OpenAI (`prompt_tokens` including `cached_tokens`) and Gemini (`promptTokenCount`).
         * Context occupancy, compression trigger, cost and cache hit rate are all calculated based on total input.
         */
        fun totalInputTokens(input: Int, cacheRead: Int?, cacheCreation: Int?): Int =
            input + (cacheRead ?: 0) + (cacheCreation ?: 0)

        /** The maximum output token when the model metadata lacks the output upper limit. */
        const val DEFAULT_MAX_TOKENS = 16384

        /** The minimum number of tokens reserved for the text when thinking is enabled (max_tokens must be greater than the thinking budget). */
        const val MIN_CONTENT_TOKENS = 4096

        val gson = com.google.gson.Gson()
    }
}
