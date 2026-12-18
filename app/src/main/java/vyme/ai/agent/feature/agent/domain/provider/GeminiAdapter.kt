package vyme.ai.agent.feature.agent.domain.provider

import vyme.ai.agent.core.util.AILogger
import vyme.ai.agent.feature.agent.data.remote.gemini.GeminiApi
import vyme.ai.agent.feature.agent.domain.model.AgentImage
import vyme.ai.agent.feature.agent.domain.model.AgentMessage
import vyme.ai.agent.feature.agent.domain.tool.AgentTool
import vyme.ai.agent.feature.agent.domain.tool.ToolCall
import vyme.ai.agent.feature.agent.domain.tool.modelToolResultText
import com.google.gson.JsonParser
import com.google.gson.JsonObject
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
import kotlinx.serialization.json.jsonObject
import java.io.IOException

class GeminiAdapter @Inject constructor(
    private val api: GeminiApi
) : AIProvider {

    override var apiKey = ""
    override var keySwitcher: (suspend (Throwable, String, Set<String>) -> KeySwitchOutcome?)? = null
    override var baseUrl = "https://generativelanguage.googleapis.com/"
    override var useFullUrl = false
    override var useResponseApi = false
    override var model = "gemini-1.5-flash"
    override var providerId = ""
    override var logSessionId: String? = null
    override var firstByteTimeoutMs: Long = FIRST_BYTE_TIMEOUT_MS
    override var streamIdleTimeoutMs: Long = 0L
    override var maxNetworkRetries: Int = MAX_NETWORK_RETRIES

    /** Custom request header: written out after replacing the placeholder, completely covering the default header with the same name. When */
    override var customHeaders: Map<String, String> = emptyMap()

    // Gemini sends generationConfig.maxOutputTokens (the upper limit of the output of model metadata); when it is null, this parameter is not sent, and the server default is used.
    override var maxOutputTokens: Int? = null

    // The native generateContent does not send generationConfig.temperature: starting from Gemini 2.0, the server default is 1.0, which is consistent with the recommended value.
    override var temperature: Float? = null

    private fun extraHeaders(): Map<String, String> =
        resolveCustomHeaders(customHeaders, logSessionId, apiKey)

    /**
     * Target endpoint for the Interactions API. Two differences from generateContent:
     * The model name is in the request body (so there is no special case like "the end of baseUrl is the model name"), streaming and non-streaming **the same endpoint**,
     * relies on `?alt=sse` + request body `stream: true` to switch. useFullUrl directly uses the complete baseUrl filled in by the user.
     */
    private fun resolveInteractionsUrl(stream: Boolean): String {
        if (useFullUrl) return baseUrl
        val url = joinUrl(baseUrl, "v1beta/interactions")
        return if (stream) "$url?alt=sse" else url
    }

    override suspend fun complete(
        systemPrompt: String,
        messages: List<AgentMessage>,
        tools: List<AgentTool>,
        reasoningEffort: String?
    ): AIResponse {
        if (useResponseApi) {
            return completeViaInteractions(systemPrompt, messages, tools, reasoningEffort)
        }

        val request = buildRequestBody(systemPrompt, messages, tools, reasoningEffort)

        val url = if (useFullUrl) {
            baseUrl
        } else {
            val path = if (baseUrl.trimEnd('/').endsWith(model)) {
                baseUrl.trimEnd('/') + ":generateContent"
            } else {
                joinUrl(baseUrl, "v1beta/models/$model:generateContent")
            }
            path
        }
        val seq = AILogger.logRequest(logSessionId, "Gemini", model, "POST", url, request)

        val triedKeys = mutableSetOf(apiKey)
        val response = try {
            retryStaircase(
                maxRetries = maxNetworkRetries,
                onKeyFailure = { e, _ -> switchKeyOnFailure(e, triedKeys) != null }
            ) {
                api.generateContent(url = url, apiKey = apiKey, extraHeaders = extraHeaders(), request = request)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val enriched = e.enrichWithHttpErrorBody()
            AILogger.logError(logSessionId, "Gemini", enriched, seq)
            throw enriched
        }
        AILogger.logResponse(logSessionId, "Gemini", response, seq)

        var contentText = ""
        var thinkingText = ""
        val toolCalls = mutableListOf<ToolCall>()
        val images = mutableListOf<AgentImage>()
        var finishReason: String? = null
        var partsSnapshot: String? = null

        // Occasionally there are discrepancies in the field types of non-streaming responses (candidates are missing or empty during content security interception, and finishReason/text may be
        // JSON null), Gson's getAsJsonArray/getAsJsonObject/asString will directly throw exceptions in these situations.
        // Aligned with the streaming path (:208-218): each field is guarded with takeIf { !it.isJsonNull }, and the entire runCatching section is covered.
        // A bad response returns a clear result with stopReason for processing by the upper layer instead of throwing a parsing exception to the user.
        val parseFailure = runCatching {
            val candidates = response.get("candidates")?.takeIf { it.isJsonArray }?.asJsonArray
            candidates?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject?.let { candidate ->
                finishReason = candidate.get("finishReason")?.takeIf { !it.isJsonNull }?.asString
                val content = candidate.get("content")?.takeIf { it.isJsonObject }?.asJsonObject
                val parts = content?.get("parts")?.takeIf { it.isJsonArray }?.asJsonArray
                parts?.forEach { partEl ->
                    val part = partEl.asJsonObject
                    val isThought = part.get("thought")?.takeIf { !it.isJsonNull }?.asBoolean == true
                    if (part.has("text")) {
                        val text = part.get("text")?.takeIf { !it.isJsonNull }?.asString ?: ""
                        if (isThought) thinkingText += text else contentText += text
                    }
                    part.inlineImagePart()?.let { images.add(it) }
                    if (part.has("functionCall")) {
                        val fnCall = part.get("functionCall")?.takeIf { it.isJsonObject }?.asJsonObject
                        val name = fnCall?.get("name")?.takeIf { !it.isJsonNull }?.asString ?: ""
                        // When called in parallel, the server will give the id; if it is missing, the function name will be used (if the tool with the same name is called twice, the id will be bumped).
                        val callId = fnCall?.get("id")?.takeIf { !it.isJsonNull }?.asString?.takeIf { it.isNotBlank() } ?: name
                        val argsStr = fnCall?.get("args")?.takeIf { it.isJsonObject }?.asJsonObject?.toString() ?: "{}"
                        val argsJson = parseArgs(argsStr)
                        toolCalls.add(ToolCall(id = callId, name = name, arguments = argsJson))
                    }
                }
                partsSnapshot = snapshotOf(parts)
            }

            // Content Security Interception: candidates is empty but promptFeedback gives blockReason(SAFETY/PROHIBITED_CONTENT
            // etc.), throw it as stopReason, and the upper layer will press "Stop" accordingly to display the reason instead of silently returning a blank text.
            if (finishReason == null && (candidates == null || candidates.size() == 0)) {
                response.get("promptFeedback")?.takeIf { it.isJsonObject }?.asJsonObject
                    ?.get("blockReason")?.takeIf { !it.isJsonNull }?.asString
                    ?.let { finishReason = it }
            }
        }.exceptionOrNull()

        val usageMetadata = response.get("usageMetadata")?.takeIf { it.isJsonObject }?.asJsonObject
        val inputTokens = usageMetadata?.get("promptTokenCount")?.takeIf { !it.isJsonNull }?.asInt ?: 0
        // candidatesTokenCount does not include thinking tokens, and thinking is charged based on the output price, so the sum of the two is the real output.
        val outputTokens = (usageMetadata?.get("candidatesTokenCount")?.takeIf { !it.isJsonNull }?.asInt ?: 0) +
            (usageMetadata?.get("thoughtsTokenCount")?.takeIf { !it.isJsonNull }?.asInt ?: 0)
        val cachedInputTokens = usageMetadata?.get("cachedContentTokenCount")?.takeIf { !it.isJsonNull }?.asInt ?: 0

        // The response structure is damaged (the parsing process throws an exception) and there is no displayable body/reason: return an explicit abort result instead of crashing,
        // stopReason=failed hits isAborted, the upper layer will display the error text.
        val aborted = parseFailure != null && finishReason == null
        return AIResponse(
            content = contentText,
            toolCalls = toolCalls,
            stopReason = if (aborted) "failed" else finishReason,
            stopDetail = if (aborted) parseFailure?.message ?: "Failed to parse Gemini response" else null,
            reasoning = thinkingText.ifEmpty { null },
            thinkingBlocksJson = partsSnapshot,
            inputTokens = inputTokens,
            outputTokens = outputTokens,
            cachedInputTokens = cachedInputTokens,
            images = images
        )
    }

    override fun completeStream(
        systemPrompt: String,
        messages: List<AgentMessage>,
        tools: List<AgentTool>,
        reasoningEffort: String?
    ): Flow<AIStreamChunk> = flow {
        if (useResponseApi) {
            streamViaInteractions(systemPrompt, messages, tools, reasoningEffort)
            return@flow
        }

        val request = buildRequestBody(systemPrompt, messages, tools, reasoningEffort)

        val url = if (useFullUrl) {
            baseUrl
        } else {
            val path = if (baseUrl.trimEnd('/').endsWith(model)) {
                baseUrl.trimEnd('/') + ":streamGenerateContent?alt=sse"
            } else {
                joinUrl(baseUrl, "v1beta/models/$model:streamGenerateContent?alt=sse")
            }
            path
        }
        
        val seq = AILogger.logRequest(logSessionId, "Gemini", model, "POST", url, request)
        val sseLog = AILogger.beginRawSse(logSessionId, "Gemini", seq)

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
                val toolCalls = mutableListOf<ToolCall>()
                val images = mutableListOf<AgentImage>()
                // Model wheel parts snapshot as is: text fragments are merged by segment, functionCall and thoughtSignature are retained as they are.
                val snapshotParts = mutableListOf<JsonObject>()
                var currentFinishReason: String? = null
                // Reached the end of the stream without waiting for finishReason (peer EOF/agent disconnected early/network switching);
                // Downgrade delivery when there is already text instead of failing the whole round. See [logStreamTruncated] for details.
                var truncatedByNetwork = false
                var sseLines = 0
                var streamInputTokens = 0
                var streamOutputTokens = 0
                var streamCachedInputTokens = 0

                val body = firstContent.awaitBody(api.streamGenerateContent(url = url, apiKey = apiKey, extraHeaders = extraHeaders(), request = request))

                body.use { rb ->
                    firstContent.attach { rb.close() }
                    val idleWatchdog = launchStreamIdleWatchdog(streamIdleTimeoutMs) { firstContent.closeBody() }
                    val closeHandle = coroutineContext[Job]?.invokeOnCompletion {
                        runCatching { rb.close() }
                    }
                    try {
                        val reader = rb.charStream().buffered()
                        // After receiving finishReason, break ends normally; readLine() returns null, indicating that it has not arrived yet.
                        // The connection is gone. Only when the text has not been received will an exception be thrown to allow retry/logging to take over; once the words have been spoken, the delivery will be downgraded.
                        // (mark truncated output, automatically continued by Agent loop) to avoid failure of the entire round and invalidation of all outgoing content.
                        while (true) {
                            coroutineContext.ensureActive()
                            val line = reader.readLine()
                            if (line == null) {
                                if (!textBuilder.isSalvageableAfterTruncation()) {
                                    throw IOException("SSE stream interrupted (possible network drop)")
                                }
                                truncatedByNetwork = true
                                logStreamTruncated("Gemini", textBuilder.length, sseLines)
                                break
                            }
                            sseLines++
                            idleWatchdog.touch()
                            if (!line.startsWith("data:")) continue
                            val data = line.removePrefix("data:").trim()
                            if (data.isEmpty()) continue
                            sseLog.append(line)
                            val obj = runCatching { JsonParser.parseString(data).asJsonObject }.getOrNull() ?: continue
                            
                            try {
                                obj.get("usageMetadata")?.takeIf { it.isJsonObject }?.asJsonObject?.let { um ->
                                    streamInputTokens = um.get("promptTokenCount")?.takeIf { !it.isJsonNull }?.asInt ?: streamInputTokens
                                    // Thinking token is not in candidatesTokenCount, but it is charged according to the output price. The sum of the two is the real output.
                                    val candidateTokens = um.get("candidatesTokenCount")?.takeIf { !it.isJsonNull }?.asInt
                                    val thoughtTokens = um.get("thoughtsTokenCount")?.takeIf { !it.isJsonNull }?.asInt
                                    if (candidateTokens != null || thoughtTokens != null) {
                                        streamOutputTokens = (candidateTokens ?: 0) + (thoughtTokens ?: 0)
                                    }
                                    streamCachedInputTokens = um.get("cachedContentTokenCount")?.takeIf { !it.isJsonNull }?.asInt ?: streamCachedInputTokens
                                }
                                val chunkCandidates = obj.getAsJsonArray("candidates")
                                chunkCandidates?.firstOrNull()?.asJsonObject?.let { candidate ->
                                    val reason = candidate.get("finishReason")?.takeIf { !it.isJsonNull }?.asString
                                    if (reason != null && reason != "null") currentFinishReason = reason

                                    val content = candidate.getAsJsonObject("content")
                                    content?.getAsJsonArray("parts")?.forEach { partEl ->
                                        val part = partEl.asJsonObject
                                        val isThought = part.get("thought")?.asBoolean == true
                                        if (part.has("functionCall")) {
                                            firstContent.receivedContent()
                                            onContent()
                                            budget.add(part.toString())
                                        }
                                        accumulateSnapshotPart(snapshotParts, part, isThought)
                                        if (part.has("text")) {
                                            val text = part.get("text")?.asString ?: ""
                                            if (text.isNotEmpty()) {
                                                budget.add(text)
                                                if (isThought) {
                                                    // Thinking about increment: only the UI is displayed in real time, not included in the main text, not included in the main text (not dropped into the library, and can be safely re-streamed when retrying)
                                                    firstContent.receivedContent()
                                                    onContent()
                                                    emit(AIStreamChunk.ReasoningDelta(text))
                                                } else {
                                                    textBuilder.append(text)
                                                    firstContent.receivedContent()
                                                    onContent()
                                                    emit(AIStreamChunk.TextDelta(text))
                                                }
                                            }
                                        }
                                        part.inlineImagePart()?.let { img ->
                                            images.add(img)
                                            firstContent.receivedContent()
                                            onContent()
                                        }
                                        if (part.has("functionCall")) {
                                            val fnCall = part.getAsJsonObject("functionCall")
                                            val name = fnCall.get("name")?.asString ?: ""
                                            // Notify the UI as soon as the tool name appears, replace "thinking" with a specific scene
                                            if (name.isNotEmpty()) emit(AIStreamChunk.ToolCallDeclared(name))
                                            val callId = fnCall.get("id")?.takeIf { !it.isJsonNull }?.asString?.takeIf { it.isNotBlank() } ?: name
                                            val argsStr = fnCall.getAsJsonObject("args")?.toString() ?: "{}"
                                            val argsJson = parseArgs(argsStr)
                                            toolCalls.add(ToolCall(id = callId, name = name, arguments = argsJson))
                                        }
                                    }
                                }
                                if (currentFinishReason != null) break
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                coroutineContext.ensureActive()
                                // ignore
                            }
                        }
                    } finally {
                        idleWatchdog.cancel()
                        closeHandle?.dispose()
                    }
                }

                // When downgrading, mark stopReason as length, so that the Agent cycle will automatically continue writing instead of judging the entire round to fail.
                val truncated = truncatedByNetwork && currentFinishReason == null
                emit(AIStreamChunk.Final(AIResponse(content = textBuilder.toString(), toolCalls = toolCalls, stopReason = if (truncated) STREAM_TRUNCATED_STOP_REASON else currentFinishReason, thinkingBlocksJson = snapshotOf(snapshotParts), inputTokens = streamInputTokens, outputTokens = streamOutputTokens, cachedInputTokens = streamCachedInputTokens, images = images)))
                    }
                },
                onRetry = { attempt, max, error -> emit(AIStreamChunk.Retrying(attempt, max, error)) }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            coroutineContext.ensureActive()
            val enriched = e.enrichWithHttpErrorBody()
            AILogger.logError(logSessionId, "Gemini", enriched, seq)
            throw enriched
        } finally {
            sseLog.finish()
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Interactions request body. The differences with generateContent focus on four places:
     * - `system_instruction` is the **top-level string**, no longer the `{role, parts}` object;
     * - The history is a flat sequence of steps (see [buildInteractionsInput]), and the model name goes into the request body;
     * - Tool declaration is flat and no longer sets `functionDeclarations`;
     * - Thinking only has `thinking_level` (the `thinkingBudget` of the 2.5 series does not exist here).
     *
     * Fixed issue `store=false` Go stateless: the local messages list is the only source of truth, context compression, regeneration,
     * Failure retries rely on the client to hold the entire history, and the server status will directly conflict with these.
     * Not sent `temperature`——This field does not exist in the GenerationConfig of Interactions.
     */
    private fun buildInteractionsRequest(
        systemPrompt: String,
        messages: List<AgentMessage>,
        tools: List<AgentTool>,
        reasoningEffort: String?,
        stream: Boolean
    ): Map<String, Any?> {
        val request = mutableMapOf<String, Any?>(
            "model" to model,
            "input" to buildInteractionsInput(messages),
            "store" to false
        )
        if (systemPrompt.isNotBlank()) request["system_instruction"] = systemPrompt
        buildInteractionsTools(tools)?.let { request["tools"] = it }
        if (stream) request["stream"] = true

        val generationConfig = mutableMapOf<String, Any>()
        maxOutputTokens?.takeIf { it > 0 }?.let { generationConfig["max_output_tokens"] = it }
        interactionsThinkingLevel(reasoningEffort)?.let {
            generationConfig["thinking_level"] = it
            // If you don’t explicitly ask for an abstract, you can only get the reflection signature, but not the displayable reflection text, and the reflection area in the UI will always be empty.
            // Posted together with thinking_level: Models that do not think (gemma/image/music) should not receive these two fields.
            generationConfig["thinking_summaries"] = "auto"
        }
        if (generationConfig.isNotEmpty()) request["generation_config"] = generationConfig
        return request
    }

    /** Thinking intensity → `thinking_level`, only supports minimal/low/medium/high; none skips (no thinking), xhigh/max normalized to high. */
    private fun interactionsThinkingLevel(reasoningEffort: String?): String? = when (reasoningEffort) {
        null, "none" -> null
        "xhigh", "max" -> "high"
        else -> reasoningEffort
    }

    /**
     * Non-streaming requests for Interactions. Results are parsed from the `steps` timeline (see [parseInteractionSteps]),
     * The end reason is no longer `finishReason` but interaction’s `status`: `incomplete` means hitting the output upper limit.
     * `requires_action` means there is a tool to be executed, and the values are normalized to [interactionStopReason].
     */
    private suspend fun completeViaInteractions(
        systemPrompt: String,
        messages: List<AgentMessage>,
        tools: List<AgentTool>,
        reasoningEffort: String?
    ): AIResponse {
        val url = resolveInteractionsUrl(stream = false)
        val request = buildInteractionsRequest(systemPrompt, messages, tools, reasoningEffort, stream = false)
        val seq = AILogger.logRequest(logSessionId, "Gemini", model, "POST", url, request)

        val triedKeys = mutableSetOf(apiKey)
        val response = try {
            retryStaircase(
                maxRetries = maxNetworkRetries,
                onKeyFailure = { e, _ -> switchKeyOnFailure(e, triedKeys) != null }
            ) {
                api.createInteraction(url = url, apiKey = apiKey, extraHeaders = extraHeaders(), request = request)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val enriched = e.enrichWithHttpErrorBody()
            AILogger.logError(logSessionId, "Gemini", enriched, seq)
            throw enriched
        }
        AILogger.logResponse(logSessionId, "Gemini", response, seq)

        val parsed = parseInteractionSteps(response.get("steps")?.takeIf { it.isJsonArray }?.asJsonArray)
        val usage = parseInteractionsUsage(response.get("usage")?.takeIf { it.isJsonObject }?.asJsonObject)
        val status = response.get("status")?.takeIf { it.isJsonPrimitive }?.asString
        // When status=failed, the text is usually empty. The reason is only in errors, which is taken out and given to the upper layer for display. Streaming requests for
        val errorDetail = response.get("errors")?.takeIf { it.isJsonArray }?.asJsonArray
            ?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
            ?.get("message")?.takeIf { it.isJsonPrimitive }?.asString

        return AIResponse(
            content = parsed.text,
            toolCalls = parsed.toolCalls,
            stopReason = interactionStopReason(status),
            stopDetail = errorDetail,
            reasoning = parsed.reasoning.takeIf { it.isNotEmpty() },
            thinkingBlocksJson = parsed.stepsSnapshotJson,
            inputTokens = usage.inputTokens,
            outputTokens = usage.outputTokens,
            cachedInputTokens = usage.cachedInputTokens,
            images = parsed.images
        )
    }

    /**
     * Interactions. Unlike generateContent's candidates sharding, here is a semantic event stream
     * (see [GeminiInteractionsStreamAccumulator]) without `[DONE]`: end by interaction
     * status reaches the final state and is not truncated until the end of the stream has been read.
     */
    private suspend fun FlowCollector<AIStreamChunk>.streamViaInteractions(
        systemPrompt: String,
        messages: List<AgentMessage>,
        tools: List<AgentTool>,
        reasoningEffort: String?
    ) {
        val url = resolveInteractionsUrl(stream = true)
        val request = buildInteractionsRequest(systemPrompt, messages, tools, reasoningEffort, stream = true)
        val seq = AILogger.logRequest(logSessionId, "Gemini", model, "POST", url, request)
        // Raw SSE is placed in batches (see AILogger.beginRawSse), and this round ends with finally.
        val sseLog = AILogger.beginRawSse(logSessionId, "Gemini", seq)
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
                    val acc = GeminiInteractionsStreamAccumulator()

                    val body = firstContent.awaitBody(api.streamInteraction(
                        url = url,
                        apiKey = apiKey,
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
                            // The same strategy as generateContent: it will be lost before the final state is reached, and it will be thrown only when the text has not been received.
                            // If there is an exception, retry will take over; once the words have been spoken, the delivery will be downgraded (the mark will be truncated and continued by the Agent in a loop).
                            while (!acc.terminated) {
                                coroutineContext.ensureActive()
                                val line = reader.readLine()
                                if (line == null) {
                                    if (acc.streamedTextLength <= 0) {
                                        throw IOException("SSE stream interrupted: interaction never reached a terminal state (possible network drop)")
                                    }
                                    acc.markTruncatedByNetwork()
                                    logStreamTruncated("Gemini/Interactions", acc.streamedTextLength, sseLines)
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
                                // The field type exception of a single event should not destroy the entire stream and only skip the event;
                                // However, StreamApiException (error event) and cancellation signals must be released.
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
                                    is InteractionsDelta.Text -> {
                                        firstContent.receivedContent()
                                        onContent()
                                        emit(AIStreamChunk.TextDelta(delta.text))
                                    }
                                    // The thinking increment is only used for UI display and is not included in the text; receiving it means that the connection is active.
                                    is InteractionsDelta.Reasoning -> {
                                        firstContent.receivedContent()
                                        onContent()
                                        emit(AIStreamChunk.ReasoningDelta(delta.text))
                                    }
                                    // The tool name arrives before the parameters: notify the UI to change the status to a specific scenario in advance
                                    is InteractionsDelta.ToolCallDeclared -> {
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
            AILogger.logError(logSessionId, "Gemini", enriched, seq)
            throw enriched
        } finally {
            sseLog.finish()
        }
    }

    /**
     * Request body shared by generateContent / streamGenerateContent. In
     * `generationConfig`, thinkingConfig and maxOutputTokens must be written together (two assignments will overwrite each other).
     */
    private fun buildRequestBody(
        systemPrompt: String,
        messages: List<AgentMessage>,
        tools: List<AgentTool>,
        reasoningEffort: String?
    ): MutableMap<String, Any> {
        val request = mutableMapOf<String, Any>(
            "contents" to convertToGeminiContents(messages)
        )
        if (systemPrompt.isNotBlank()) {
            request["systemInstruction"] = mapOf(
                "role" to "system",
                "parts" to listOf(mapOf("text" to systemPrompt))
            )
        }
        tools.takeIf { it.isNotEmpty() }?.map { tool ->
            mapOf(
                "name" to tool.name,
                "description" to tool.description,
                "parameters" to tool.toJsonSchema()
            )
        }?.let { request["tools"] = listOf(mapOf("functionDeclarations" to it)) }

        val generationConfig = mutableMapOf<String, Any>()
        buildThinkingConfig(reasoningEffort)?.let { generationConfig["thinkingConfig"] = it }
        maxOutputTokens?.takeIf { it > 0 }?.let { generationConfig["maxOutputTokens"] = it }
        if (generationConfig.isNotEmpty()) request["generationConfig"] = generationConfig
        return request
    }

    /**
     * As-is snapshot of model wheel parts; generated only when there is content that needs to be returned as-is (thoughtSignature or functionCall),
     * The plain text wheel returns null, allowing history to be reconstructed normally (avoiding double-writing of text).
     */
    private fun snapshotOf(parts: com.google.gson.JsonArray?): String? {
        if (parts == null || parts.size() == 0) return null
        val needsSnapshot = parts.any { el ->
            val o = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@any false
            o.has("functionCall") || o.has("thoughtSignature") || o.has("inlineData")
        }
        return if (needsSnapshot) parts.toString() else null
    }

    private fun snapshotOf(parts: List<JsonObject>): String? {
        if (parts.isEmpty()) return null
        val array = com.google.gson.JsonArray().apply { parts.forEach { add(it) } }
        return snapshotOf(array)
    }

    /**
     * Merge a streaming part into the snapshot: functionCall is kept as a separate segment; text fragments are merged into segments according to "thought or not".
     * The thoughtSignature on the shard is written back to the segment it belongs to (the signature is part-level metadata and will only arrive with a certain shard).
     */
    /** Picture part (camelCase's inlineData / snake_case's inline_data) → [AgentImage]; the image directly from the image model arrives in one piece. */
    private fun JsonObject.inlineImagePart(): AgentImage? =
        (get("inlineData") ?: get("inline_data"))?.takeIf { it.isJsonObject }?.asJsonObject?.let { inline ->
            val data = inline.get("data")?.takeIf { !it.isJsonNull }?.asString
            if (data.isNullOrBlank()) null
            else AgentImage(
                mimeType = inline.get("mimeType")?.takeIf { !it.isJsonNull }?.asString
                    ?: inline.get("mime_type")?.takeIf { !it.isJsonNull }?.asString
                    ?: "image/png",
                base64Data = data
            )
        }

    private fun accumulateSnapshotPart(snapshot: MutableList<JsonObject>, part: JsonObject, isThought: Boolean) {
        if (part.has("functionCall")) {
            snapshot.add(part.deepCopy())
            return
        }
        if (!part.has("text")) {
            // The image arrives in one block, and no text fragments can be merged. The snapshot is taken as it is for the next round of editing (including metadata such as SynthID).
            if (part.has("thoughtSignature") || part.has("inlineData")) snapshot.add(part.deepCopy())
            return
        }
        val last = snapshot.lastOrNull()?.takeIf { prev ->
            !prev.has("functionCall") &&
                prev.has("text") &&
                (prev.get("thought")?.asBoolean == true) == isThought
        }
        if (last != null) {
            last.addProperty("text", last.get("text").asString + (part.get("text")?.asString ?: ""))
            part.get("thoughtSignature")?.takeIf { !it.isJsonNull }?.let { last.add("thoughtSignature", it) }
        } else {
            snapshot.add(part.deepCopy())
        }
    }

    /** Restore the snapshot into the parts array; return null when it is empty or damaged, and the caller will roll back and rebuild the logic. */
    private fun decodeSnapshotParts(json: String): com.google.gson.JsonArray? {
        if (json.isBlank()) return null
        return runCatching {
            JsonParser.parseString(json).asJsonArray.takeIf { it.size() > 0 }
        }.getOrNull()
    }

    /** Thinking intensity → Gemini thinkingConfig. If the model name contains gemini-3, use thinkingLevel, otherwise use thinkingBudget (2.5 series). Explicitly includeThoughts to return thoughts. */
    private fun buildThinkingConfig(reasoningEffort: String?): Map<String, Any>? {
        if (reasoningEffort == null) return null
        return if (model.contains("gemini-3")) {
            // thinkingLevel only supports minimal/low/medium/high; none skips (no thinking), xhigh/max normalizes to high (the UI will show all gears when the metadata misses)
            val level = when (reasoningEffort) {
                "none" -> return null
                "xhigh", "max" -> "high"
                else -> reasoningEffort
            }
            mapOf("thinkingLevel" to level, "includeThoughts" to true)
        } else {
            val budget = when (reasoningEffort) {
                "low" -> 1024
                "medium" -> 4096
                "high", "xhigh", "max" -> 8192
                else -> return null
            }
            mapOf("thinkingBudget" to budget, "includeThoughts" to true)
        }
    }

    private fun parseArgs(raw: String): kotlinx.serialization.json.JsonObject {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return kotlinx.serialization.json.JsonObject(emptyMap())
        return runCatching { Json.parseToJsonElement(trimmed).jsonObject }.getOrElse { kotlinx.serialization.json.JsonObject(emptyMap()) }
    }

    private fun convertToGeminiContents(messages: List<AgentMessage>): List<Map<String, Any>> {
        val result = mutableListOf<Map<String, Any>>()
        // Defensive tracking: whether the previous assistant (i.e. model) message contains functionCall
        var lastModelHadFunctionCall = false
        // Multiple tool results of the same model round must be merged into the same user content: Gemini is compatible with each when called in parallel.
        // The gateways are all paired according to "return all functionResponse in one round". If it is split into multiple rounds, it will be judged as tool result missing (HTTP 400).
        var pendingToolResponseParts: MutableList<Map<String, Any>>? = null

        for (message in messages) {
            when (message) {
                is AgentMessage.UserMessage -> {
                    val parts = mutableListOf<Map<String, Any>>()
                    if (message.content.isNotBlank()) {
                        parts.add(mapOf("text" to message.content))
                    }
                    message.images.forEach { image ->
                        parts.add(image.toGeminiInlineDataPart())
                    }
                    result.add(
                        mapOf(
                            "role" to "user",
                            "parts" to parts
                        )
                    )
                    lastModelHadFunctionCall = false
                    pendingToolResponseParts = null
                }
                is AgentMessage.AssistantMessage -> {
                    lastModelHadFunctionCall = message.toolCalls.isNotEmpty()
                    pendingToolResponseParts = null
                    // When the previous round of model output has the original snapshot, it is directly returned as it is: thoughtSignature is part-level metadata.
                    // Rebuilding parts will lose the signature, and the Gemini 3 series will not be able to connect to the previous round of inference context.
                    val snapshot = decodeSnapshotParts(message.thinkingBlocksJson)
                    if (snapshot != null) {
                        result.add(mapOf("role" to "model", "parts" to snapshot))
                        continue
                    }
                    val parts = mutableListOf<Map<String, Any>>()
                    if (message.content.isNotEmpty()) {
                        parts.add(mapOf("text" to message.content))
                    }
                    for (toolCall in message.toolCalls) {
                        parts.add(
                            mapOf(
                                "functionCall" to mapOf(
                                    "name" to toolCall.name,
                                    "args" to toolCall.arguments
                                )
                            )
                        )
                    }
                    if (parts.isNotEmpty()) {
                        result.add(
                            mapOf(
                                "role" to "model",
                                "parts" to parts
                            )
                        )
                    }
                }
                is AgentMessage.ToolResultMessage -> {
                    // Defensive cleanup: skip orphaned functionResponse without paired functionCall
                    if (!lastModelHadFunctionCall) continue
                    val parts = pendingToolResponseParts ?: mutableListOf<Map<String, Any>>().also {
                        result.add(mapOf("role" to "user", "parts" to it))
                        pendingToolResponseParts = it
                    }
                    // The file tool feeds the model with simplified projected text, and the UI/persistence still provides complete results.
                    val modelText = message.modelResult
                        ?: modelToolResultText(message.toolName, message.result)
                        ?: message.result
                    // name sends the function name, and brings an additional id back for matching when calling in parallel (the id of the old data is the function name, and the id is not sent at this time).
                    val functionName = message.toolName.ifBlank { message.id }
                    val functionResponse = mutableMapOf<String, Any>(
                        "name" to functionName,
                        "response" to mapOf("result" to modelText)
                    )
                    if (message.id.isNotBlank() && message.id != functionName) {
                        functionResponse["id"] = message.id
                    }
                    parts.add(mapOf("functionResponse" to functionResponse))
                    message.images.forEach { image ->
                        parts.add(image.toGeminiInlineDataPart())
                    }
                }
            }
        }
        return result
    }

    private fun AgentImage.toGeminiInlineDataPart(): Map<String, Any> {
        return mapOf(
            "inline_data" to mapOf(
                "mime_type" to mimeType,
                "data" to base64Data
            )
        )
    }
}
