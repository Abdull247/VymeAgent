package vyme.ai.agent.feature.agent.domain.tool.search

import vyme.ai.agent.core.util.FileLogger
import vyme.ai.agent.feature.agent.domain.tool.AgentTool
import vyme.ai.agent.feature.agent.domain.tool.ParameterType
import vyme.ai.agent.feature.agent.domain.tool.ToolParameter
import vyme.ai.agent.feature.agent.domain.tool.ToolCapability
import vyme.ai.agent.feature.agent.domain.tool.ToolResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import javax.inject.Inject

class WebFetchTool @Inject constructor() : AgentTool() {

    private companion object {
        const val TAG = "WebFetchTool"
        // Newer desktop Chrome version, with the following sec-ch-ua / sec-fetch-* request headers to get closer to the real browser fingerprint
        const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/132.0.0.0 Safari/537.36"
        const val MAX_LENGTH = 100_000 // Limit the maximum number of extracted characters to prevent context explosion
    }

    override val name = "webfetch"
    override val description = "Fetch an HTTP/HTTPS page. Can extract clean body text or return raw HTML."
    override val capabilities = setOf(ToolCapability.NETWORK_READ)

    override val parameters: Map<String, ToolParameter> = mapOf(
        "url" to ToolParameter(
            name = "url",
            type = ParameterType.STRING,
            description = "Full URL to fetch (must start with http:// or https://)",
            required = true
        ),
        "format" to ToolParameter(
            name = "format",
            type = ParameterType.STRING,
            description = "Return format: text (default; strip ads/scripts/styles, keep body) or html (raw HTML source)",
            enum = listOf("text", "html"),
            required = false
        )
    )

    override suspend fun execute(args: Map<String, JsonElement>): ToolResult {
        val url = args["url"]?.jsonPrimitive?.contentOrNull ?: return ToolResult.Error("Missing required parameter: url")
        val format = args["format"]?.jsonPrimitive?.contentOrNull ?: "text"

        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return ToolResult.Error("url must start with http:// or https://")
        }

        return withContext(Dispatchers.IO) {
            try {
                FileLogger.i(TAG, "fetching page: $url, format=$format")

                // Captures non-HTTP connection exceptions (DNS, timeout, SSL, etc.) from the top level, and directly passes the specific reasons back to AI without making any guesses.
                val doc = try {
                    fetchDocument(url)
                } catch (e: FetchException) {
                    return@withContext ToolResult.Error(e.detailedMessage(url))
                }

                // Extract on request
                val resultText = when (format) {
                    "html" -> doc.outerHtml()
                    else -> extractCleanText(doc)
                }
                
                val finalOutput = if (resultText.length > MAX_LENGTH) {
                    resultText.take(MAX_LENGTH) + "\n\n[Page content too long; truncated]"
                } else {
                    resultText
                }

                ToolResult.Success(kotlinx.serialization.json.JsonPrimitive(finalOutput))
            } catch (e: Exception) {
                FileLogger.e(TAG, "fetch page exception", e)
                ToolResult.Error("Fetch failed: ${e.message}")
            }
        }
    }

    private fun fetchDocument(url: String): Document {
        return try {
            Jsoup.connect(url)
                .userAgent(USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.9")
                // Real desktop Chrome will definitely send sec-ch-ua series client prompts
                .header("Sec-Ch-Ua", "\"Chromium\";v=\"132\", \"Not A(Brand\";v=\"99\", \"Google Chrome\";v=\"132\"")
                .header("Sec-Ch-Ua-Mobile", "?0")
                .header("Sec-Ch-Ua-Platform", "\"Windows\"")
                // Fetch Metadata request header, which is required when modern browsers send page requests
                .header("Sec-Fetch-Dest", "document")
                .header("Sec-Fetch-Mode", "navigate")
                .header("Sec-Fetch-Site", "none")
                .header("Sec-Fetch-User", "?1")
                .header("Upgrade-Insecure-Requests", "1")
                // 3xx redirects follow by default and are explicitly declared; limit the response body size to avoid overly large pages filling up the memory
                .followRedirects(true)
                .maxBodySize(5 * 1024 * 1024) // 5MB
                .timeout(15000) // 15 seconds timeout
                .ignoreContentType(true)
                .get()
        } catch (e: org.jsoup.HttpStatusException) {
            FileLogger.e(TAG, "HTTP status error: ${e.statusCode} - ${e.getUrl()}", e)
            // Pass the real status code and original exception text back to the AI; do not blur it.
            throw FetchException("HTTP ${e.statusCode}: ${e.message ?: "no status description"}")
        } catch (e: org.jsoup.UnsupportedMimeTypeException) {
            FileLogger.e(TAG, "unsupported response type: ${e.getMimeType()} - ${e.getUrl()}", e)
            throw FetchException("Unsupported response MIME type: ${e.getMimeType()}")
        } catch (e: java.net.SocketTimeoutException) {
            FileLogger.e(TAG, "request timeout: $url", e)
            throw FetchException("Request timed out (no response within 15 seconds)")
        } catch (e: java.net.UnknownHostException) {
            FileLogger.e(TAG, "DNS lookup failed: $url", e)
            throw FetchException("Cannot resolve host: ${url}")
        } catch (e: javax.net.ssl.SSLException) {
            FileLogger.e(TAG, "SSL handshake failed: $url", e)
            throw FetchException("SSL/TLS handshake failed: ${e.message ?: "unknown reason"}")
        } catch (e: java.io.IOException) {
            FileLogger.e(TAG, "network I/O error: ${e.message} - $url", e)
            throw FetchException("Network I/O error: ${e.message ?: "unknown reason"}")
        }
    }

    /** Package failures during the crawling process into exceptions carrying specific information so that they can be passed back to AI instead of vague prompts. */
    private class FetchException(val detail: String) : RuntimeException(detail) {
        fun detailedMessage(url: String): String = "Failed to fetch $url: $detail"
    }

    /**
     * Extract clean body text and preserve line breaks between paragraphs.
     */
    private fun extractCleanText(doc: Document): String {
        // Remove redundant invisible content
        doc.select("script, style, iframe, nav, footer, header, noscript, .ad, .advertisement").remove()
        
        // To prevent Jsoup’s .text() from crowding all lines together, add line breaks to block-level elements
        doc.select("p, h1, h2, h3, h4, h5, h6, li, div, br").append("\\n")
        
        val rawText = doc.body()?.text() ?: ""
        
        // Restore line breaks and clean up redundant blank lines
        return rawText.replace("\\n", "\n")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
    }
}
