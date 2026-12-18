package vyme.ai.agent.feature.agent.domain.provider

import vyme.ai.agent.core.util.AILogger
import vyme.ai.agent.feature.agent.data.remote.openai.OpenAIApi
import vyme.ai.agent.feature.settings.domain.model.ProviderType
import vyme.ai.agent.feature.settings.domain.model.defaultProviderApiPath
import java.io.IOException
import vyme.ai.agent.feature.agent.data.remote.openai.ChatCompletionRequest
import vyme.ai.agent.feature.agent.data.remote.openai.OpenAIChatMessage
import vyme.ai.agent.feature.agent.domain.model.AgentImage
import vyme.ai.agent.feature.agent.domain.model.AgentMessage
import vyme.ai.agent.feature.agent.domain.tool.AgentTool
import vyme.ai.agent.feature.agent.domain.tool.ToolCall
import vyme.ai.agent.feature.agent.domain.tool.modelToolResultText
import com.google.gson.JsonParser
import javax.inject.Inject
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import vyme.ai.agent.feature.agent.data.remote.openai.OpenAIToolCall
import vyme.ai.agent.feature.agent.data.remote.openai.OpenAIToolDefinition
import vyme.ai.agent.feature.agent.data.remote.openai.OpenAIFunctionDefinition
import vyme.ai.agent.feature.agent.data.remote.openai.OpenAIImagePart
import vyme.ai.agent.feature.agent.data.remote.openai.StreamOptions

class OpenAIAdapter @Inject constructor(
    private val api: OpenAIApi
) : AIProvider {

    override var apiKey = ""
    override var keySwitcher: (suspend (Throwable, String, Set<String>) -> KeySwitchOutcome?)? = null
    override var baseUrl = "https://api.openai.com/"
    override var useFullUrl = false
    override var useResponseApi = false
    override var model = "gpt-4-turbo"
    override var providerId = ""
    override var logSessionId: String? = null
    override var firstByteTimeoutMs: Long = FIRST_BYTE_TIMEOUT_MS
    override var streamIdleTimeoutMs: Long = 0L
    override var maxNetworkRetries: Int = MAX_NETWORK_RETRIES

    /**
     * Whether to send `prompt_cache_key` in the Chat Completion path (cache shard route).
     * Closed by default - OpenAI official Chat Completion does not accept unknown fields (400); only third-party compatible services (DeepInfra/Cerebras, etc.) support it.
     * Responses API path is officially natively supported, sent unconditionally, and is not affected by this switch.
     */
    var chatCacheKeyEnabled: Boolean = false

    /** Custom request header: written out after replacing the placeholder, completely covering the default header with the same name. When */
    override var customHeaders: Map<String, String> = emptyMap()

    // The OpenAI system does not send the output upper limit parameter (use the server default), which is only reserved for interface integrity.
    override var maxOutputTokens: Int? = null

    // When null, the request body does not contain temperature (Gson skips the null field), and the server defaults.
    override var temperature: Float? = null

    private fun extraHeaders(): Map<String, String> =
        resolveCustomHeaders(customHeaders, logSessionId, apiKey)

    /**
     * Target endpoint: Use `v1/responses` when Responses API is enabled, otherwise use the chat/completions path ([defaultProviderApiPath]).
     * When usingResponseApi, the request body is in Responses format (`input`). If it still hits chat/completions, it will be rejected by the server as
     * "missing field `messages`" is rejected, so the endpoint must be cut simultaneously. useFullUrl directly uses the complete baseUrl filled in by the user.
     */
    private fun resolveApiUrl(): String {
        if (useFullUrl) return baseUrl
        val path = if (useResponseApi) "v1/responses" else defaultProviderApiPath(ProviderType.OPENAI)
        return joinUrl(baseUrl, path)
    }

    override suspend fun complete(
        systemPrompt: String,
        messages: List<AgentMessage>,
        tools: List<AgentTool>,
        reasoningEffort: String?
    ): AIResponse {
        if (useResponseApi) return completeViaResponses(systemPrompt, messages, tools, reasoningEffort)

        val openAIMessages = buildList {
            if (systemPrompt.isNotBlank()) {
                add(OpenAIChatMessage(role = systemRoleForModel(), content = systemPrompt))
            }
            addAll(convertToOpenAIMessages(messages))
        }

        val toolDefs = tools.takeIf { it.isNotEmpty() }?.map { tool ->
            OpenAIToolDefinition(
                function = OpenAIFunctionDefinition(
                    name = tool.name,
                    description = tool.description,
                    parameters = tool.toJsonSchema()
                )
            )
        }

        val url = resolveApiUrl()
        val request = ChatCompletionRequest(
            model = model,
            messages = openAIMessages,
            temperature = temperature,
            reasoning_effort = normalizeReasoningEffort(reasoningEffort),
            tools = toolDefs,
            tool_choice = if (toolDefs != null) "auto" else null,
            stream = false,
            prompt_cache_key = if (chatCacheKeyEnabled) logSessionId else null
        )
        val seq = AILogger.logRequest(logSessionId, "OpenAI", model, "POST", url, request)

        val triedKeys = mutableSetOf(apiKey)
        val response = try {
            retryStaircase(
                maxRetries = maxNetworkRetries,
                onKeyFailure = { e, _ -> switchKeyOnFailure(e, triedKeys) != null }
            ) {
                api.createChatCompletion(url = url, authorization = "Bearer $apiKey", extraHeaders = extraHeaders(), request = request)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val enriched = e.enrichWithHttpErrorBody()
            AILogger.logError(logSessionId, "OpenAI", enriched, seq)
            throw enriched
        }
        AILogger.logResponse(logSessionId, "OpenAI", response, seq)

        val message = response.choices.firstOrNull()?.message
        val finishReason = response.choices.firstOrNull()?.finish_reason
        val content = message?.content.asTextContent()
        val images = message?.images?.mapNotNull { it.toAgentImage() } ?: emptyList()
        val toolCalls = message?.tool_calls?.map { convertToToolCall(it) } ?: emptyList()
        val reasoning = message?.reasoning_content?.takeIf { it.isNotEmpty() }
            ?: message?.reasoning?.takeIf { it.isNotEmpty() }
        val usage = response.usage

        return AIResponse(content = content, toolCalls = toolCalls, stopReason = finishReason, reasoning = reasoning, inputTokens = usage?.prompt_tokens ?: 0, outputTokens = usage?.completion_tokens ?: 0, cachedInputTokens = usage?.prompt_tokens_details?.cached_tokens ?: 0, cacheCreationTokens = usage?.prompt_tokens_details?.cache_write_tokens ?: 0, images = images)
    }

    /**
     * o series inference models do not accept system role and require developer to be used instead.
     * Determined by prefix: o1/o3/o4 and subsequent o series (o5, o6...), and gpt-5 series (officially classified into the same "inference model" role agreement),
     * Always use developer. gpt-4 and earlier, and third-party compatible services (deepseek/kimi/minimax/moonshot, etc.) do not hit
     * prefix, continue to use system, it will not be affected.
     */
    private fun systemRoleForModel(): String = when {
        model.startsWith("o", ignoreCase = true) -> "developer"
        model.startsWith("gpt-5", ignoreCase = true) -> "developer"
        else -> "system"
    }

    /**
     * Thinking intensity → OpenAI reasoning_effort.
     * The reasoning_effort of OpenAI official Chat Completions only accepts low/medium/high (gpt-5 series additional support
     * none/minimal, but the o series does not accept it), "none"/"minimal" will be passed through as it is on most inference models.
     * Here "none"/"minimal" is explicitly skipped (this field is not sent and left to the server for default), and "xhigh"/"max" is normalized to high
     * (OpenAI has no higher grade), low/medium/high are transparently transmitted as they are. Align with Anthropic/Gemini's "If you can't express it, skip it" strategy.
     */
    private fun normalizeReasoningEffort(effort: String?): String? = when (effort) {
        null -> null
        "none", "minimal" -> null
        "xhigh", "max" -> "high"
        else -> effort
    }

    /**
     * Responses request body. system prompt enters `input` as the first message item (equivalent to top-level `instructions`,
     * The server also processes the first system message), so it no longer sends `instructions` separately.
     */
    private fun buildResponsesRequest(
        systemPrompt: String,
        messages: List<AgentMessage>,
        tools: List<AgentTool>,
        reasoningEffort: String?,
        stream: Boolean
    ): Map<String, Any?> {
        val isDeepSeek = model.contains("deepseek", ignoreCase = true)
        val request = mutableMapOf<String, Any?>(
            "model" to model,
            "input" to buildResponsesInput(
                systemPrompt = systemPrompt,
                systemRole = systemRoleForModel(),
                messages = messages,
                // DeepSeek thinking mode: Requests with tools must return the thinking content of each historical round (same as Chat reasoning_content on
                // Completions); the official/common path will also be automatically returned when there is a legal snapshot.
                includeReasoningItems = isDeepSeek
            )
        )
        buildResponsesTools(tools)?.let {
            request["tools"] = it
            request["tool_choice"] = "auto"
        }
        if (stream) request["stream"] = true
        normalizeReasoningEffort(reasoningEffort)?.let { effort ->
            if (isDeepSeek) {
                request["reasoning"] = mapOf("effort" to effort)
            } else {
                // OpenAI official/general Responses specification: explicitly enable reflection summary (summary: "auto"),
                // And request the encrypted_content ciphertext for continuous reasoning of stateless multi-round dialogues.
                request["reasoning"] = mapOf("effort" to effort, "summary" to "auto")
                request["include"] = listOf("reasoning.encrypted_content")
            }
        }
        // OpenAI official Responses natively supports prompt_cache_key (the same session is routed to the same cache shard);
        // Services that automatically manage cache (such as DeepSeek) will silently ignore this field and will not report an error.
        logSessionId?.let { request["prompt_cache_key"] = it }
        return request
    }

    /**
     * Responses API for non-streaming requests. The differences from Chat Completions focus on three areas: flat tool definition fields,
     * The history is a sequence of input items (see [buildResponsesInput]), and the results are parsed from the top-level item of `output`
     * (The tool call is an independent function_call item, not in the content of the assistant message).
     */
    private suspend fun completeViaResponses(
        systemPrompt: String,
        messages: List<AgentMessage>,
        tools: List<AgentTool>,
        reasoningEffort: String?
    ): AIResponse {
        val url = resolveApiUrl()
        val request = buildResponsesRequest(systemPrompt, messages, tools, reasoningEffort, stream = false)
        val seq = AILogger.logRequest(logSessionId, "OpenAI", model, "POST", url, request)

        val triedKeys = mutableSetOf(apiKey)
        val response = try {
            retryStaircase(
                maxRetries = maxNetworkRetries,
                onKeyFailure = { e, _ -> switchKeyOnFailure(e, triedKeys) != null }
            ) {
                api.createResponses(url = url, authorization = "Bearer $apiKey", extraHeaders = extraHeaders(), request = request)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val enriched = e.enrichWithHttpErrorBody()
            AILogger.logError(logSessionId, "OpenAI", enriched, seq)
            throw enriched
        }
        AILogger.logResponse(logSessionId, "OpenAI", response, seq)

        val parsed = parseResponsesOutput(response.get("output")?.takeIf { it.isJsonArray }?.asJsonArray)
        val usage = parseResponsesUsage(response.get("usage")?.takeIf { it.isJsonObject }?.asJsonObject)
        val status = response.get("status")?.takeIf { it.isJsonPrimitive }?.asString
        val incompleteReason = response.get("incomplete_details")?.takeIf { it.isJsonObject }?.asJsonObject
            ?.get("reason")?.takeIf { it.isJsonPrimitive }?.asString
        return AIResponse(
            content = parsed.text,
            toolCalls = parsed.toolCalls,
            stopReason = responsesStopReason(status, incompleteReason, parsed.toolCalls.isNotEmpty()),
            reasoning = parsed.reasoning.takeIf { it.isNotEmpty() },
            thinkingBlocksJson = parsed.thinkingBlocksJson,
            inputTokens = usage.inputTokens,
            outputTokens = usage.outputTokens,
            cachedInputTokens = usage.cachedInputTokens,
            images = parsed.images
        )
    }

    override fun completeStream(
        systemPrompt: String,
        messages: List<AgentMessage>,
        tools: List<AgentTool>,
        reasoningEffort: String?
    ): Flow<AIStreamChunk> = flow {
        if (useResponseApi) {
            streamViaResponses(systemPrompt, messages, tools, reasoningEffort)
            return@flow
        }

        val openAIMessages = buildList {
            if (systemPrompt.isNotBlank()) {
                add(OpenAIChatMessage(role = systemRoleForModel(), content = systemPrompt))
            }
            addAll(convertToOpenAIMessages(messages))
        }
        val toolDefs = tools.takeIf { it.isNotEmpty() }?.map { tool ->
            OpenAIToolDefinition(
                function = OpenAIFunctionDefinition(
                    name = tool.name,
                    description = tool.description,
                    parameters = tool.toJsonSchema()
                )
            )
        }

        val url = resolveApiUrl()

        val request = ChatCompletionRequest(
            model = model,
            messages = openAIMessages,
            temperature = temperature,
            reasoning_effort = normalizeReasoningEffort(reasoningEffort),
            tools = toolDefs,
            tool_choice = if (toolDefs != null) "auto" else null,
            stream = true,
            stream_options = StreamOptions(include_usage = true),
            prompt_cache_key = if (chatCacheKeyEnabled) logSessionId else null
        )
        val seq = AILogger.logRequest(logSessionId, "OpenAI", model, "POST", url, request)
        // Raw SSE is placed in batches (see AILogger.beginRawSse), and this round ends with finally.
        val sseLog = AILogger.beginRawSse(logSessionId, "OpenAI", seq)

        // The entire streaming request can be retried; the upper layer will receive the Retrying event and clear the displayed text before retrying.
        try {
            val triedKeys = mutableSetOf(apiKey)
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
            // tool_call index -> Tool calls in accumulation (order preserving).
            val toolAccs = LinkedHashMap<Int, OpenAIToolAcc>()
            // Image generation extension: Some compatible services return images as a whole in delta.images (data URL of image_url).
            val streamedImages = mutableListOf<AgentImage>()
            var finishReason: String? = null
            // Reached the end of the stream without receiving [DONE] (peer EOF/proxy early disconnection/network switching);
            // Downgrade delivery when there is already text instead of failing the whole round. See [logStreamTruncated] for details.
            var truncatedByNetwork = false
            var sseLines = 0
            var streamInputTokens = 0
            var streamOutputTokens = 0
            var streamCachedInputTokens = 0
            var streamCacheCreationTokens = 0

            val body = firstContent.awaitBody(api.streamChatCompletion(
                url = url,
                authorization = "Bearer $apiKey",
                extraHeaders = extraHeaders(),
                request = request
            ))

            body.use { rb ->
                firstContent.attach { rb.close() }
                val idleWatchdog = launchStreamIdleWatchdog(streamIdleTimeoutMs) { firstContent.closeBody() }
                val closeHandle = coroutineContext[Job]?.invokeOnCompletion {
                    runCatching { rb.close() }
                }
                try {
                    val reader = rb.charStream().buffered()
                    // After receiving the [DONE] mark from the server, break ends normally; readLine() returns null, indicating that the end mark has not yet arrived.
                    // The connection is lost (network interruption/TCP reset/proxy disconnected early).
                    // Only when the text has not been received will an exception be thrown and retry/log will take over; once the words have been spoken, the delivery will be downgraded.
                    // (mark truncated output, automatically continued by Agent loop) to avoid failure of the entire round and invalidation of all outgoing content.
                    while (true) {
                        coroutineContext.ensureActive()
                        val line = reader.readLine()
                        if (line == null) {
                            if (!textBuilder.isSalvageableAfterTruncation()) {
                                throw IOException("SSE stream interrupted: no [DONE] terminator received (possible network drop)")
                            }
                            truncatedByNetwork = true
                            logStreamTruncated("OpenAI", textBuilder.length, sseLines)
                            break
                        }
                        sseLines++
                        idleWatchdog.touch()
                        if (!line.startsWith("data:")) continue
                        val data = line.removePrefix("data:").trim()
                        if (data.isEmpty()) continue
                        sseLog.append(line)
                        if (data == "[DONE]") break
                        val obj = runCatching { JsonParser.parseString(data).asJsonObject }.getOrNull() ?: continue
                        obj.get("error")?.takeIf { it.isJsonObject }?.asJsonObject?.let { errObj ->
                            val code = errObj.get("code")?.takeIf { !it.isJsonNull }?.asString
                            val msg = errObj.get("message")?.takeIf { !it.isJsonNull }?.asString ?: "Unknown error"
                            throw StreamApiException(code, msg)
                        }
                        // Single-line SSE analysis: There are occasional discrepancies in the field types of different upstream/models (such as writing objects as arrays and strings as objects),
                        // Gson’s getAsJsonObject/getAsJsonArray will directly throw ClassCastException when the types do not match.
                        // asString/asInt throws UnsupportedOperationException for non-primitive values.
                        // A single-line exception should not interrupt the entire flow - the parsing here is relaxed, and only the line is skipped when an error occurs; the accumulated text and subsequent lines are not affected.
                        // CancellationException must be released, otherwise the coroutine cancellation signal will be swallowed.
                        try {
                            obj.get("usage")?.takeIf { it.isJsonObject }?.asJsonObject?.let { u ->
                                streamInputTokens = u.get("prompt_tokens")?.takeIf { !it.isJsonNull }?.asInt ?: streamInputTokens
                                streamOutputTokens = u.get("completion_tokens")?.takeIf { !it.isJsonNull }?.asInt ?: streamOutputTokens
                                streamCachedInputTokens = u.getAsJsonObject("prompt_tokens_details")?.get("cached_tokens")?.takeIf { !it.isJsonNull }?.asInt ?: streamCachedInputTokens
                                streamCacheCreationTokens = u.getAsJsonObject("prompt_tokens_details")?.get("cache_write_tokens")?.takeIf { !it.isJsonNull }?.asInt ?: streamCacheCreationTokens
                            }
                            val choice = obj.getAsJsonArray("choices")?.firstOrNull()?.asJsonObject ?: continue
                            val delta = choice.getAsJsonObject("delta") ?: continue

                            choice.get("finish_reason")?.takeIf { !it.isJsonNull }?.asString?.let {
                                finishReason = it
                            }

                            // Text increment
                            delta.get("content")?.takeIf { !it.isJsonNull }?.asString?.let { c ->
                                if (c.isNotEmpty()) {
                                    budget.add(c)
                                    textBuilder.append(c)
                                    firstContent.receivedContent()
                                    onContent()
                                    emit(AIStreamChunk.TextDelta(c))
                                }
                            }
                            // Increasing thinking process: standard OpenAI adopts reasoning_content, some third-party compatible services
                            // (like mimo) Go to top-level reasoning or reasoning_details (reasoning.text array).
                            // Only the UI is displayed in real time and is not included in the main text (thinking is not left in the library, just re-flow when retrying, no risk of duplicate text),
                            // But receiving it means that the connection is alive and the first byte timeout is cancelled.
                            val reasoningText = delta.get("reasoning_content")?.takeIf { !it.isJsonNull }?.asString
                                ?: delta.get("reasoning")?.takeIf { !it.isJsonNull }?.asString
                                ?: delta.get("reasoning_details")?.takeIf { it.isJsonArray }?.asJsonArray
                                    ?.joinToString("") { el ->
                                        el.asJsonObject.get("text")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                                    }
                            if (!reasoningText.isNullOrEmpty()) {
                                budget.add(reasoningText)
                                firstContent.receivedContent()
                                onContent()
                                emit(AIStreamChunk.ReasoningDelta(reasoningText))
                            }
                            // Tool call increment: aggregate id/name/arguments fragments by index.
                            // Some models (such as DeepSeek) only pass arguments fragments in subsequent incremental chunks.
                            // id and name are empty strings "" and should not overwrite the valid values received - otherwise the first chunk
                            // The complete id/name received will be cleared by subsequent null values, causing the ToolCall to be lost.
                            delta.getAsJsonArray("tool_calls")?.takeIf { it.size() > 0 }?.let {
                                firstContent.receivedContent()
                                onContent()
                            }
                            delta.getAsJsonArray("tool_calls")?.forEach { el ->
                                val tc = el.asJsonObject
                                val idx = tc.get("index")?.asInt ?: 0
                                val acc = toolAccs.getOrPut(idx) { OpenAIToolAcc() }
                                // Only update when id/name is non-null to prevent the null value of the incremental chunk from overwriting the valid value of the first chunk.
                                tc.get("id")?.takeIf { !it.isJsonNull }?.asString?.takeIf { it.isNotEmpty() }?.let { acc.id = it }
                                tc.getAsJsonObject("function")?.let { fn ->
                                    fn.get("name")?.takeIf { !it.isJsonNull }?.asString?.takeIf { it.isNotEmpty() }?.let { name ->
                                        // Get the tool name for the first time (subsequent increments only give arguments fragment): Notify UI
                                        // "What are you going to adjust for the model?" to avoid being stuck in "thinking" during long parameter streaming.
                                        if (acc.name.isEmpty()) emit(AIStreamChunk.ToolCallDeclared(name))
                                        acc.name = name
                                    }
                                    fn.get("arguments")?.takeIf { !it.isJsonNull }?.asString?.let { budget.add(it); acc.args.append(it) }
                                }
                            }
                            // Expansion of raw pictures: Pictures arrive in one piece, without increment, and are accumulated until the final delivery workflow is released.
                            delta.getAsJsonArray("images")?.forEach { el ->
                                val img = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                                img.toOpenAIAgentImage()?.let { image ->
                                    streamedImages.add(image)
                                    firstContent.receivedContent()
                                    onContent()
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: StreamApiException) {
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

            val toolCalls = toolAccs.values
                .filter { it.id.isNotEmpty() || it.name.isNotEmpty() }
                // When the flow is cut off, the input parameters will almost certainly be cut in half: the risk of executing the tool (writing files/running commands) with incomplete parameters is far greater than losing the call.
                .filter { !truncatedByNetwork || looksLikeCompleteJsonObject(it.args.toString()) }
                .map { acc -> ToolCall(id = acc.id, name = acc.name, arguments = parseToolArguments(acc.args.toString())) }
            emit(AIStreamChunk.Final(AIResponse(content = textBuilder.toString(), toolCalls = toolCalls, stopReason = if (truncatedByNetwork) STREAM_TRUNCATED_STOP_REASON else finishReason, inputTokens = streamInputTokens, outputTokens = streamOutputTokens, cachedInputTokens = streamCachedInputTokens, cacheCreationTokens = streamCacheCreationTokens, images = streamedImages)))
                    }
            },
            onRetry = { attempt, max, error -> emit(AIStreamChunk.Retrying(attempt, max, error)) }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            coroutineContext.ensureActive()
            val enriched = e.enrichWithHttpErrorBody()
            AILogger.logError(logSessionId, "OpenAI", enriched, seq)
            throw enriched
        } finally {
            // Regardless of success/failure/cancellation, write the original SSE that has been received to disk (it will continue from the last interruption when retrying).
            sseLog.finish()
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Responses API for streaming requests. Unlike Chat Completions' delta frames, here is a stream of semantic events (see
     * [ResponsesStreamAccumulator]), and **Officially not issued `[DONE]`**: To end, you can only press response.completed /
     * incomplete / failed judgment. If you continue to use the old method of "reporting a disconnection if [DONE] is not received", the normal end will be regarded as an error.
     * Therefore, [ResponsesStreamAccumulator.terminated] is used as the exit condition. It is considered truncated when the end of the stream is not terminated.
     */
    private suspend fun FlowCollector<AIStreamChunk>.streamViaResponses(
        systemPrompt: String,
        messages: List<AgentMessage>,
        tools: List<AgentTool>,
        reasoningEffort: String?
    ) {
        val url = resolveApiUrl()
        val request = buildResponsesRequest(systemPrompt, messages, tools, reasoningEffort, stream = true)
        val seq = AILogger.logRequest(logSessionId, "OpenAI", model, "POST", url, request)
        // Raw SSE is placed in batches (see AILogger.beginRawSse), and this round ends with finally.
        val sseLog = AILogger.beginRawSse(logSessionId, "OpenAI", seq)
        try {
            val triedKeys = mutableSetOf(apiKey)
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
                    val acc = ResponsesStreamAccumulator()

                    val body = firstContent.awaitBody(api.streamResponses(
                        url = url,
                        authorization = "Bearer $apiKey",
                        extraHeaders = extraHeaders(),
                        request = request
                    ))

                    body.use { rb ->
                        firstContent.attach { rb.close() }
                        val idleWatchdog = launchStreamIdleWatchdog(streamIdleTimeoutMs) { firstContent.closeBody() }
                        val closeHandle = coroutineContext[Job]?.invokeOnCompletion {
                            runCatching { rb.close() }
                        }
                        try {
                            val reader = rb.charStream().buffered()
                            var sseLines = 0
                            while (!acc.terminated) {
                                coroutineContext.ensureActive()
                                val line = reader.readLine()
                                if (line == null) {
                                    // The connection is gone before the termination event. The exception will be thrown until the text is received and the retry/log will take over;
                                    // After the word has been spoken, it will be downgraded and delivered (marked as truncated output, automatically continued by the Agent loop).
                                    if (!acc.hasSalvageableText()) {
                                        throw IOException("SSE stream interrupted: no response.completed event received (possible network drop)")
                                    }
                                    logStreamTruncated("OpenAI/Responses", acc.textLength, sseLines)
                                    acc.markNetworkTruncated()
                                    break
                                }
                                sseLines++
                                idleWatchdog.touch()
                                if (!line.startsWith("data:")) continue
                                val data = line.removePrefix("data:").trim()
                                if (data.isEmpty()) continue
                                sseLog.append(line)
                                // Official Responses do not send [DONE], but some compatible services will resend it, and the flow is deemed to have ended when received.
                                if (data == "[DONE]") break
                                val obj = runCatching { JsonParser.parseString(data).asJsonObject }.getOrNull() ?: continue
                                obj.get("error")?.takeIf { it.isJsonObject }?.asJsonObject?.let { errObj ->
                                    val code = errObj.get("code")?.takeIf { !it.isJsonNull }?.asString
                                    val msg = errObj.get("message")?.takeIf { !it.isJsonNull }?.asString ?: "Unknown error"
                                    throw StreamApiException(code, msg)
                                }
                                // The field type exception of a single event should not destroy the entire stream and only skip the event;
                                // But StreamApiException (response.failed) and cancellation signals must be released.
                                val delta = try {
                                    acc.accept(obj).also {
                                        if (acc.receivedContent) {
                                            firstContent.receivedContent()
                                            onContent()
                                        }
                                    }
                                } catch (e: StreamApiException) {
                                    throw e
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    coroutineContext.ensureActive()
                                    null
                                }
                                when (delta) {
                                    is ResponsesDelta.Text -> {
                                        firstContent.receivedContent()
                                        onContent()
                                        emit(AIStreamChunk.TextDelta(delta.text))
                                    }
                                    // Thinking increment is only used for UI display and is not included in the main text; when received, it means that the connection is alive and the first byte timeout is cancelled.
                                    is ResponsesDelta.Reasoning -> {
                                        firstContent.receivedContent()
                                        onContent()
                                        emit(AIStreamChunk.ReasoningDelta(delta.text))
                                    }
                                    // The tool name arrives before the parameters: notify the UI to change the status to a specific scenario in advance
                                    is ResponsesDelta.ToolCallDeclared -> {
                                        firstContent.receivedContent()
                                        onContent()
                                        emit(AIStreamChunk.ToolCallDeclared(delta.name))
                                    }
                                    null -> {}
                                }
                            }
                        } finally {
                            idleWatchdog.cancel()
                            closeHandle?.dispose()
                        }
                    }

                    emit(AIStreamChunk.Final(acc.toResponse()))
                    }
                },
                onRetry = { attempt, max, error -> emit(AIStreamChunk.Retrying(attempt, max, error)) }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            coroutineContext.ensureActive()
            val enriched = e.enrichWithHttpErrorBody()
            AILogger.logError(logSessionId, "OpenAI", enriched, seq)
            throw enriched
        } finally {
            sseLog.finish()
        }
    }

    /** Tool call status accumulated by index during the streaming process. */
    private class OpenAIToolAcc {
        var id = ""
        var name = ""
        val args = StringBuilder()
    }

    private fun convertToOpenAIMessages(messages: List<AgentMessage>): MutableList<OpenAIChatMessage> {
        val raw = messages.map { message ->
            when (message) {
                is AgentMessage.UserMessage -> OpenAIChatMessage(
                    role = "user",
                    content = message.toOpenAIUserContent()
                )
                is AgentMessage.AssistantMessage -> {
                    val toolCalls = if (message.toolCalls.isNotEmpty()) {
                        message.toolCalls.map { convertToOpenAIToolCall(it) }
                    } else null
                    // DeepSeek thinking mode requires that the reasoning_content field of the assistant message must exist
                    // (Even if it is an empty string, it must be brought), otherwise the API will report 400 when the tool calls reincarnation.
                    val reasoningContent = if (model.contains("deepseek", ignoreCase = true)) {
                        message.reasoning
                    } else {
                        message.reasoning.ifEmpty { null }
                    }
                    OpenAIChatMessage(
                        role = "assistant",
                        content = message.content,
                        tool_calls = toolCalls,
                        reasoning_content = reasoningContent
                    )
                }
                is AgentMessage.ToolResultMessage -> {
                    // The file tool feeds the model with simplified projected text (reducing the token returned by the complete diff), and the UI/persistence still uses the complete result.
                    val modelText = message.modelResult
                        ?: modelToolResultText(message.toolName, message.result)
                        ?: message.result
                    val content: Any = if (message.images.isNotEmpty()) {
                        val parts = mutableListOf<Map<String, Any>>()
                        if (modelText.isNotBlank()) {
                            parts.add(mapOf("type" to "text", "text" to modelText))
                        }
                        message.images.forEach { image ->
                            parts.add(image.toOpenAIImagePart())
                        }
                        parts
                    } else {
                        modelText
                    }
                    OpenAIChatMessage(
                        role = "tool",
                        content = content,
                        tool_call_id = message.id
                    )
                }
            }
        }

        // Defensive cleaning: ensure that assistant(tool_calls) and its tool response message are paired one by one according to tool_call_id and followed closely.
        // Avoid upstream 400. Scenarios that may break pairing:
        // 1) Concurrent/asynchronous tool results are placed out of order (such as other tool results jumping in the queue while askUserQuestion is blocked and waiting),
        //    assistant(tool_calls) and its response are separated by other messages → Attach the matching tool response back to immediately follow it;
        // 2) Orphan tool message (predecessor assistant has no tool_calls, such as context compression causing pairing break) → skip,
        //    Otherwise OpenAI reports "Messages with role 'tool' must be a response to a preceding
        //    message with 'tool_calls'"；
        // 3) There is no corresponding response for the tool_calls declared by assistant (for example, some calls are not executed due to user rejection) → cropping,
        //    Otherwise, OpenAI reports "insufficient tool messages following tool_calls message".
        val cleaned = mutableListOf<OpenAIChatMessage>()
        val consumed = BooleanArray(raw.size)
        for (i in raw.indices) {
            if (consumed[i]) continue
            val msg = raw[i]
            if (msg.role == "assistant" && msg.tool_calls?.isNotEmpty() == true) {
                val remaining = msg.tool_calls!!.map { it.id }.toMutableSet()
                val matchedTools = mutableListOf<OpenAIChatMessage>()
                for (j in i + 1 until raw.size) {
                    if (consumed[j]) continue
                    val m = raw[j]
                    if (m.role == "tool" && m.tool_call_id != null && m.tool_call_id in remaining) {
                        matchedTools.add(m)
                        consumed[j] = true
                        remaining.remove(m.tool_call_id)
                        if (remaining.isEmpty()) break
                    }
                }
                val keptCalls = if (remaining.isEmpty()) msg.tool_calls
                else msg.tool_calls!!.filter { it.id !in remaining }
                cleaned.add(if (keptCalls === msg.tool_calls) msg else msg.copy(tool_calls = keptCalls.ifEmpty { null }))
                cleaned.addAll(matchedTools)
            } else if (msg.role == "tool") {
                consumed[i] = true // Orphan tool message, skip
            } else {
                cleaned.add(msg)
            }
        }
        return cleaned
    }

    private fun AgentMessage.UserMessage.toOpenAIUserContent(): Any {
        if (images.isEmpty()) return content

        val parts = mutableListOf<Map<String, Any>>()
        if (content.isNotBlank()) {
            parts.add(mapOf("type" to "text", "text" to content))
        }
        images.forEach { image ->
            parts.add(image.toOpenAIImagePart())
        }
        return parts
    }

    private fun AgentImage.toOpenAIImagePart(): Map<String, Any> = mapOf(
        "type" to "image_url",
        "image_url" to mapOf(
            "url" to "data:$mimeType;base64,$base64Data",
            "detail" to "auto"
        )
    )

    /** `data:` URL (base64 embedded) → AgentImage; remote URL / non-base64 / illegal will return null. */
    private fun dataUrlToAgentImage(url: String): AgentImage? {
        if (!url.startsWith("data:", ignoreCase = true)) return null
        val comma = url.indexOf(',')
        if (comma < 0) return null
        val header = url.substring(5, comma)
        if (!header.contains(";base64", ignoreCase = true)) return null
        val mime = header.substringBefore(';').ifBlank { "image/png" }
        val data = url.substring(comma + 1)
        if (data.isBlank()) return null
        return AgentImage(mimeType = mime, base64Data = data)
    }

    /** Single element in streaming delta.images → AgentImage. */
    private fun com.google.gson.JsonObject.toOpenAIAgentImage(): AgentImage? {
        val url = when (val img = get("image_url")) {
            is com.google.gson.JsonPrimitive -> img.asString
            is com.google.gson.JsonObject -> img.get("url")?.takeIf { it.isJsonPrimitive }?.asString
            else -> null
        } ?: return null
        return dataUrlToAgentImage(url)
    }

    /** Single image item for non-streaming message.images → AgentImage. */
    private fun OpenAIImagePart.toAgentImage(): AgentImage? {
        val url = image_url?.url ?: return null
        return dataUrlToAgentImage(url)
    }

    /**
     * The content returned by OpenAI chat completion may be a string or an array (multimodal/graph model).
     * The array element may contain the base64 data URL of image_url (several MB). Direct toString() will convert the entire base64
     * is used as assistant text and is dropped into the library, causing the SQLite CursorWindow to explode and cause a startup crash. Only the text part is extracted here,
     * Only keep the description/remote URL reference of the image, and never write base64 into the content.
     */
    private fun Any?.asTextContent(): String = when (this) {
        null -> ""
        is String -> this
        is List<*> -> extractTextFromContentParts(this)
        else -> toString()
    }

    private fun extractTextFromContentParts(parts: List<*>): String {
        val text = StringBuilder()
        for (part in parts) {
            when (part) {
                is Map<*, *> -> {
                    when (val type = part["type"] as? String) {
                        "text", "input_text", "output_text" -> {
                            (part["text"] as? String)?.let { text.append(it) }
                        }
                        "image_url" -> {
                            val url = when (val img = part["image_url"]) {
                                is String -> img
                                is Map<*, *> -> img["url"] as? String
                                else -> null
                            }
                            if (url != null && url.startsWith("data:image", ignoreCase = true)) {
                                text.append("\n[Image omitted: inline image data too large]")
                            } else if (!url.isNullOrBlank()) {
                                text.append("\n[Image: ").append(url).append("]")
                            }
                        }
                        "input_image" -> {
                            text.append("\n[Image omitted: inline image data too large]")
                        }
                        else -> {}
                    }
                }
                is String -> text.append(part)
                else -> {}
            }
        }
        return text.toString()
    }

    private fun convertToToolCall(openAIToolCall: OpenAIToolCall): ToolCall {
        val argumentsJson = runCatching {
            Json.parseToJsonElement(openAIToolCall.function.arguments).jsonObject
        }.getOrElse { JsonObject(emptyMap()) }
        return ToolCall(
            id = openAIToolCall.id,
            name = openAIToolCall.function.name,
            arguments = argumentsJson
        )
    }

    private fun convertToOpenAIToolCall(toolCall: ToolCall): OpenAIToolCall {
        return OpenAIToolCall(
            id = toolCall.id,
            type = "function",
            function = vyme.ai.agent.feature.agent.data.remote.openai.OpenAIFunctionCall(
                name = toolCall.name,
                arguments = JsonObject(toolCall.arguments).toString()
            )
        )
    }
}
