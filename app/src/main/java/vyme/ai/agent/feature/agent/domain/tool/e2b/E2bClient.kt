package vyme.ai.agent.feature.agent.domain.tool.e2b

import vyme.ai.agent.core.net.AppProxy
import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.settings.data.repository.E2bConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Result of one envd command run inside an E2B sandbox. */
data class E2bExecResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean = false
)

class E2bApiException(
    val code: Int,
    override val message: String
) : Exception(message)

/**
 * E2B cloud sandboxes: lifetime on `https://api.e2b.app` (X-API-Key) plus command execution
 * through the envd Connect endpoint (`process.Process/Start`, server streaming over connect+json).
 */
@Singleton
class E2bClient @Inject constructor() {

    private val json = Json { ignoreUnknownKeys = true }

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .proxyAuthenticator(AppProxy.okHttpAuthenticator)
            .build()
    }

    /** No read timeout: an envd stream stays open while the command runs. */
    private val streamClient: OkHttpClient by lazy {
        client.newBuilder()
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }

    fun apiBase(config: E2bConfig): String =
        config.apiUrl.trim().ifBlank { E2bConfig.DEFAULT_API_URL }.trimEnd('/')

    suspend fun createSandbox(
        config: E2bConfig,
        template: String,
        timeoutSec: Int
    ): JsonObject = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("templateID", template.ifBlank { E2bConfig.DEFAULT_TEMPLATE })
            put("timeout", timeoutSec.coerceIn(MIN_LIFETIME_SEC, MAX_LIFETIME_SEC))
            put("metadata", buildJsonObject { put("app", "vyme") })
        }
        requestJson(config, "POST", "/sandboxes", body).jsonObject
    }

    suspend fun getSandbox(config: E2bConfig, sandboxId: String): JsonObject =
        withContext(Dispatchers.IO) { requestJson(config, "GET", "/sandboxes/$sandboxId").jsonObject }

    suspend fun listSandboxes(config: E2bConfig): JsonArray = withContext(Dispatchers.IO) {
        val el = requestJson(config, "GET", "/sandboxes")
        val obj = el as? JsonObject
        (el as? JsonArray)
            ?: (obj?.get("sandboxes") as? JsonArray)
            ?: (obj?.get("data") as? JsonArray)
            ?: JsonArray(emptyList())
    }

    suspend fun killSandbox(config: E2bConfig, sandboxId: String) = withContext(Dispatchers.IO) {
        requestJson(config, "DELETE", "/sandboxes/$sandboxId")
    }

    suspend fun pauseSandbox(config: E2bConfig, sandboxId: String) = withContext(Dispatchers.IO) {
        requestJson(config, "POST", "/sandboxes/$sandboxId/pause", buildJsonObject { put("memory", true) })
    }

    suspend fun resumeSandbox(config: E2bConfig, sandboxId: String, timeoutSec: Int) = withContext(Dispatchers.IO) {
        requestJson(
            config,
            "POST",
            "/sandboxes/$sandboxId/resume",
            buildJsonObject {
                put("timeout", timeoutSec.coerceIn(MIN_LIFETIME_SEC, MAX_LIFETIME_SEC))
                put("memory", true)
            }
        )
    }

    suspend fun testConnection(config: E2bConfig): Result<String> = runCatching {
        if (config.apiKey.isBlank()) error("API key is empty")
        val sandboxes = listSandboxes(config)
        "Connected. ${sandboxes.size} sandbox(es) visible."
    }

    /**
     * Runs one shell command inside the sandbox through envd (`process.Process/Start`).
     * The response is a connect+json server stream: each message is a 5-byte envelope
     * (flags + big-endian length) followed by the JSON payload.
     */
    suspend fun runCommand(
        config: E2bConfig,
        sandboxId: String,
        accessToken: String,
        command: String,
        cwd: String,
        timeoutSec: Int
    ): E2bExecResult = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put(
                "process",
                buildJsonObject {
                    put("cmd", "/bin/bash")
                    put(
                        "args",
                        buildJsonArray {
                            add(JsonPrimitive("-lc"))
                            add(JsonPrimitive(command))
                        }
                    )
                    put("cwd", cwd)
                }
            )
            put("stdin", false)
        }.toString()
        val body = frame(START_STREAM_FLAG, payload) + frame(END_STREAM_FLAG, "{}")
        val builder = Request.Builder()
            .url("$ENVD_API_URL/process.Process/Start".toHttpUrl())
            .header("Content-Type", "application/connect+json")
            .header("Connect-Protocol-Version", "1")
            .header("Connect-Timeout-Ms", ((timeoutSec + 15).coerceAtLeast(30) * 1000).toString())
            .header("E2b-Sandbox-Id", sandboxId)
            .header("E2b-Sandbox-Port", ENVD_PORT)
            .post(body.toRequestBody(CONNECT_MEDIA))
        if (accessToken.isNotBlank()) builder.header("X-Access-Token", accessToken)

        val stdout = StringBuilder()
        val stderr = StringBuilder()
        var exitCode = 0
        var streamError: String? = null
        val response = streamClient.newCall(builder.build()).execute()
        try {
            if (response.code !in 200..299) {
                throw apiError(response.code, response.body?.string().orEmpty())
            }
            val source = response.body?.source()
                ?: throw E2bApiException(response.code, "Empty envd stream")
            while (true) {
                val flags = try {
                    source.readByte().toInt() and 0xFF
                } catch (e: java.io.EOFException) {
                    break
                }
                val length = try {
                    source.readInt()
                } catch (e: java.io.EOFException) {
                    break
                }
                if (length < 0 || length > MAX_MESSAGE_BYTES) {
                    throw E2bApiException(500, "Invalid envd frame length: $length")
                }
                val text = source.readByteArray(length.toLong()).toString(Charsets.UTF_8)
                val message = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
                if (message != null) {
                    message["error"]?.let { err ->
                        streamError = (err as? JsonObject)
                            ?.get("message")?.jsonPrimitive?.contentOrNull
                            ?: err.jsonPrimitive.contentOrNull
                            ?: err.toString()
                    }
                    message["event"]?.jsonObject?.let { event ->
                        event["data"]?.jsonObject?.let { data ->
                            val chunk = decodeChunk(data["output"]?.jsonPrimitive?.contentOrNull)
                            if (data["error"]?.jsonPrimitive?.contentOrNull == "true") {
                                stderr.append(chunk)
                            } else {
                                stdout.append(chunk)
                            }
                        }
                        event["end"]?.jsonObject?.let { end ->
                            exitCode = end["exitCode"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
                                ?: exitCode
                        }
                        event["error"]?.let { err ->
                            streamError = (err as? JsonObject)
                                ?.get("message")?.jsonPrimitive?.contentOrNull
                                ?: err.toString()
                        }
                    }
                }
                if (flags and END_STREAM_FLAG != 0) break
            }
        } finally {
            response.close()
        }
        if (streamError != null) {
            throw E2bApiException(500, streamError ?: "envd stream failed")
        }
        E2bExecResult(
            exitCode = exitCode,
            stdout = stdout.toString(),
            stderr = stderr.toString()
        )
    }

    private fun frame(flags: Int, payload: String): ByteArray {
        val data = payload.toByteArray(Charsets.UTF_8)
        val header = java.nio.ByteBuffer.allocate(5)
            .put(flags.toByte())
            .putInt(data.size)
            .array()
        return header + data
    }

    /** connect+json sends `bytes` fields as base64; fall back to plain text when it is not base64. */
    private fun decodeChunk(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        return runCatching {
            String(java.util.Base64.getDecoder().decode(raw), Charsets.UTF_8)
        }.getOrElse { raw }
    }

    private suspend fun requestJson(
        config: E2bConfig,
        method: String,
        path: String,
        body: JsonObject? = null
    ): JsonElement = withContext(Dispatchers.IO) {
        val builder = Request.Builder()
            .url("${apiBase(config)}$path".toHttpUrl())
            .header("X-API-Key", config.apiKey)
            .header("Accept", "application/json")
            .header("User-Agent", "vyme/1.0")
        val requestBody = when {
            body != null -> body.toString().toRequestBody(JSON_MEDIA)
            method == "POST" -> "{}".toRequestBody(JSON_MEDIA)
            else -> null
        }
        builder.method(method, requestBody)
        client.newCall(builder.build()).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (resp.code !in 200..299) throw apiError(resp.code, text)
            if (method == "DELETE" || text.isBlank()) return@use JsonObject(emptyMap())
            runCatching { json.parseToJsonElement(text) }
                .getOrElse { JsonObject(mapOf("raw" to JsonPrimitive(text))) }
        }
    }

    private fun apiError(code: Int, text: String): E2bApiException {
        val parsed = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
        val message = parsed?.get("message")?.jsonPrimitive?.contentOrNull
            ?: parsed?.get("error")?.jsonPrimitive?.contentOrNull
            ?: parsed?.get("error")?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
            ?: "E2B HTTP $code"
        FileLogger.w(TAG, "E2B HTTP $code: $message")
        return E2bApiException(code, message)
    }

    companion object {
        private const val TAG = "E2bClient"
        private const val ENVD_API_URL = "https://sandbox.e2b.app"
        private const val ENVD_PORT = "49983"
        private const val MIN_LIFETIME_SEC = 60
        private const val MAX_LIFETIME_SEC = 3600
        private const val START_STREAM_FLAG = 0x00
        private const val END_STREAM_FLAG = 0x02
        private const val MAX_MESSAGE_BYTES = 8 * 1024 * 1024
        private val JSON_MEDIA = "application/json".toMediaType()
        private val CONNECT_MEDIA = "application/connect+json".toMediaType()

        fun sandboxIdOf(obj: JsonObject): String? =
            obj["sandboxID"]?.jsonPrimitive?.contentOrNull
                ?: obj["sandboxId"]?.jsonPrimitive?.contentOrNull
                ?: obj["id"]?.jsonPrimitive?.contentOrNull

        fun accessTokenOf(obj: JsonObject): String? =
            obj["envdAccessToken"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }

        const val HOME = "/home/user"
    }
}
