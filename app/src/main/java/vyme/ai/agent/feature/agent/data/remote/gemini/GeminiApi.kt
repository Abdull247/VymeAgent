package vyme.ai.agent.feature.agent.data.remote.gemini

import okhttp3.ResponseBody
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.HeaderMap
import retrofit2.http.POST
import retrofit2.http.Streaming
import retrofit2.http.Url

interface GeminiApi {
    @POST
    suspend fun generateContent(
        @Url url: String,
        @Header("x-goog-api-key") apiKey: String,
        @HeaderMap extraHeaders: Map<String, String> = emptyMap(),
        @Body request: Any
    ): com.google.gson.JsonObject

    @Streaming
    @POST
    fun streamGenerateContent(
        @Url url: String,
        @Header("x-goog-api-key") apiKey: String,
        @HeaderMap extraHeaders: Map<String, String> = emptyMap(),
        @Body request: Any
    ): retrofit2.Call<ResponseBody>

    /** Interactions API (`v1beta/interactions`). */
    @POST
    suspend fun createInteraction(
        @Url url: String,
        @Header("x-goog-api-key") apiKey: String,
        @HeaderMap extraHeaders: Map<String, String> = emptyMap(),
        @Body request: Any
    ): com.google.gson.JsonObject

    /**
     * Streaming request of Interactions API: the same endpoint as non-streaming **, relying on the request body `stream: true`
     * and `?alt=sse` switch to SSE, and there is no longer an independent `:streamGenerateContent` like generateContent.
     */
    @Streaming
    @POST
    fun streamInteraction(
        @Url url: String,
        @Header("x-goog-api-key") apiKey: String,
        @HeaderMap extraHeaders: Map<String, String> = emptyMap(),
        @Body request: Any
    ): retrofit2.Call<ResponseBody>
}
