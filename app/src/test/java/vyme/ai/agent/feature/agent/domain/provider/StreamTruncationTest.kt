package vyme.ai.agent.feature.agent.domain.provider

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Downgraded delivery ([StreamTruncation]) when the streaming response "the end mark is not received, the connection is lost".
 *
 * Coverage points:
 * - The judgment only depends on whether the text is non-empty (it is meaningless to downgrade when there is only the thinking/tool name, and you still need to retry)
 * - Half JSON input parameters must be identified and discarded (executing a tool with incomplete parameters is more dangerous than calling it with discarded parameters)
 * - After downgrading, the Agent cycle will be automatically renewed only when stopReason falls within [AIResponse.TRUNCATION_STOP_REASONS]
 * - Streams that have been terminated normally will not be truncated by mistake
 */
class StreamTruncationTest {

    private fun event(json: String): JsonObject =
        JsonParser.parseString(json.replace('\'', '"')).asJsonObject

    @Test
    fun salvageableOnlyWhenTextIsNotBlank() {
        assertFalse("".isSalvageableAfterTruncation())
        assertFalse("   \n\t".isSalvageableAfterTruncation())
        assertTrue("Half a sentence".isSalvageableAfterTruncation())
    }

    @Test
    fun completeJsonObjectIsDetected() {
        assertTrue(looksLikeCompleteJsonObject("{\"path\":\"a.txt\"}"))
        assertTrue(looksLikeCompleteJsonObject("{}"))
        // When the current is cut off, the parameters will almost certainly stop at half
        assertFalse(looksLikeCompleteJsonObject("{\"path\":\"a.tx"))
        assertFalse(looksLikeCompleteJsonObject("{\"path\":"))
        assertFalse(looksLikeCompleteJsonObject(""))
    }

    @Test
    fun responsesTruncationMarksLengthAndSalvagesText() {
        val acc = ResponsesStreamAccumulator()
        acc.accept(event("{'type':'response.output_text.delta','delta':'A paragraph that has been streamed'}"))
        assertFalse(acc.terminated)

        acc.markNetworkTruncated()

        val response = acc.toResponse()
        assertEquals("A paragraph that has been streamed", response.content)
        // stopReason must hit TRUNCATION_STOP_REASONS, otherwise the Agent loop will not continue writing
        assertEquals(STREAM_TRUNCATED_STOP_REASON, response.stopReason)
        assertTrue(response.isTruncated)
    }

    @Test
    fun responsesAlreadyTerminatedIsNotMarkedTruncated() {
        val acc = ResponsesStreamAccumulator()
        acc.accept(event("{'type':'response.output_text.delta','delta':'Full answer'}"))
        acc.accept(
            JsonObject().apply {
                addProperty("type", "response.completed")
                add("response", JsonObject().apply { addProperty("status", "completed") })
            }
        )
        assertTrue(acc.terminated)

        // Setting the bit after reaching the final state should be ignored: normal completion cannot be mistakenly marked as truncation
        acc.markNetworkTruncated()

        val response = acc.toResponse()
        assertFalse(response.isTruncated)
    }

    @Test
    fun responsesTruncationDropsHalfWrittenToolArguments() {
        val acc = ResponsesStreamAccumulator()
        acc.accept(event("{'type':'response.output_text.delta','delta':'Let me read a file first'}"))

        val item = JsonObject().apply {
            addProperty("type", "function_call")
            addProperty("id", "fc_1")
            addProperty("call_id", "c1")
            addProperty("name", "writeFile")
        }
        acc.accept(
            JsonObject().apply {
                addProperty("type", "response.output_item.added")
                addProperty("output_index", 0)
                add("item", item)
            }
        )
        // The parameters only flowed halfway and then the connection was disconnected.
        acc.accept(
            JsonObject().apply {
                addProperty("type", "response.function_call_arguments.delta")
                addProperty("output_index", 0)
                addProperty("item_id", "fc_1")
                addProperty("delta", "{\"path\":\"a.tx")
            }
        )

        acc.markNetworkTruncated()

        val response = acc.toResponse()
        assertTrue(response.isTruncated)
        // It is much more dangerous to write a file with incomplete parameters than to throw away the call.
        assertTrue("Calls with half-parameters must be discarded", response.toolCalls.isEmpty())
        assertEquals("Let me read a file first", response.content)
    }

    @Test
    fun geminiInteractionsTruncationMarksLength() {
        val acc = GeminiInteractionsStreamAccumulator()
        acc.accept(
            event("{'event_type':'interaction.start','interaction':{'status':'in_progress'}}")
        )
        acc.accept(
            event(
                "{'event_type':'step.start','index':0,'step':" +
                    "{'type':'model_output','id':'s0'}}"
            )
        )
        acc.accept(
            event("{'event_type':'step.delta','index':0,'delta':'A section that has been streamed'}")
        )
        assertFalse(acc.terminated)

        acc.markTruncatedByNetwork()

        val response = acc.toResponse()
        assertTrue(response.isTruncated)
        assertEquals(STREAM_TRUNCATED_STOP_REASON, response.stopReason)
    }
}
