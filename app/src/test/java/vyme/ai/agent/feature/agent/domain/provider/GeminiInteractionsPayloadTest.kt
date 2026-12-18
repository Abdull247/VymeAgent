package vyme.ai.agent.feature.agent.domain.provider

import vyme.ai.agent.feature.agent.data.remote.gemini.InteractionStep
import vyme.ai.agent.feature.agent.domain.model.AgentImage
import vyme.ai.agent.feature.agent.domain.model.AgentMessage
import vyme.ai.agent.feature.agent.domain.tool.AgentTool
import vyme.ai.agent.feature.agent.domain.tool.ToolCall
import vyme.ai.agent.feature.agent.domain.tool.ToolParameter
import vyme.ai.agent.feature.agent.domain.tool.ToolResult
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Interactions request body construction ([buildInteractionsTools] / [buildInteractionsInput]).
 * Coverage point: tool declaration is no longer covered `functionDeclarations`, history is flat step timeline,
 * The model output step is played back as is (the signature of the thought cannot be reconstructed), and the tool call/result pairing is cleaned.
 */
class GeminiInteractionsPayloadTest {

    private class FakeTool(
        override val name: String,
        override val description: String = "desc",
        override val parameters: Map<String, ToolParameter> = emptyMap()
    ) : AgentTool() {
        override suspend fun execute(args: Map<String, JsonElement>): ToolResult =
            ToolResult.Success(JsonPrimitive("ok"))
    }

    private fun call(id: String, name: String, path: String) =
        ToolCall(id = id, name = name, arguments = mapOf("path" to JsonPrimitive(path)))

    /** step element may be Map (reconstruction) or Gson JsonObject (snapshot playback as it is), unified into JsonObject and then asserted. */
    private fun steps(messages: List<AgentMessage>): List<JsonObject> =
        buildInteractionsInput(messages).map { Gson().toJsonTree(it).asJsonObject }

    private fun json(raw: String): JsonObject =
        JsonParser.parseString(raw.replace('\'', '"')).asJsonObject

    private fun JsonObject.type(): String = get("type").asString

    @Test
    fun tool_definition_is_flat_without_function_declarations() {
        val defs = buildInteractionsTools(listOf(FakeTool("readFile")))
        assertEquals(1, defs?.size)
        val def = Gson().toJsonTree(defs!!.first()).asJsonObject
        assertEquals("function", def.get("type").asString)
        assertEquals("readFile", def.get("name").asString)
        assertTrue(def.has("description"))
        assertTrue(def.has("parameters"))
        // The [{functionDeclarations: [...]}] layer of generateContent does not exist in Interactions
        assertFalse(def.has("functionDeclarations"))
    }

    @Test
    fun no_tools_means_no_tools_field() {
        assertNull(buildInteractionsTools(emptyList()))
    }

    @Test
    fun user_message_becomes_user_input_step() {
        val result = steps(listOf(AgentMessage.UserMessage(content = "hi")))
        assertEquals(1, result.size)
        assertEquals(InteractionStep.USER_INPUT, result[0].type())
        val content = result[0].getAsJsonArray("content")
        assertEquals(1, content.size())
        assertEquals("text", content[0].asJsonObject.get("type").asString)
        assertEquals("hi", content[0].asJsonObject.get("text").asString)
    }

    @Test
    fun user_images_become_image_content_blocks() {
        val message = AgentMessage.UserMessage(
            content = "See pictures",
            images = listOf(AgentImage(mimeType = "image/png", base64Data = "AAA"))
        )
        val content = steps(listOf(message))[0].getAsJsonArray("content")
        assertEquals(2, content.size())
        val image = content[1].asJsonObject
        assertEquals("image", image.get("type").asString)
        // generateContent uses inline_data to wrap one layer, and Interactions is tiled mime_type / data
        assertEquals("image/png", image.get("mime_type").asString)
        assertEquals("AAA", image.get("data").asString)
        assertFalse(image.has("inline_data"))
    }

    @Test
    fun assistant_text_only_turn_is_rebuilt_as_model_output() {
        val result = steps(
            listOf(
                AgentMessage.UserMessage(content = "hi"),
                AgentMessage.AssistantMessage(content = "hello")
            )
        )
        assertEquals(2, result.size)
        assertEquals(InteractionStep.MODEL_OUTPUT, result[1].type())
        assertEquals("hello", result[1].getAsJsonArray("content")[0].asJsonObject.get("text").asString)
    }

    @Test
    fun tool_roundtrip_emits_function_call_then_function_result() {
        val result = steps(
            listOf(
                AgentMessage.UserMessage(content = "Read files"),
                AgentMessage.AssistantMessage(content = "", toolCalls = listOf(call("c1", "readFile", "a.kt"))),
                AgentMessage.ToolResultMessage(id = "c1", toolName = "readFile", result = "Content")
            )
        )
        assertEquals(3, result.size)
        assertEquals(InteractionStep.FUNCTION_CALL, result[1].type())
        assertEquals("c1", result[1].get("id").asString)
        assertEquals("readFile", result[1].get("name").asString)
        assertEquals(InteractionStep.FUNCTION_RESULT, result[2].type())
        // The result depends on call_id matching with the calling id
        assertEquals("c1", result[2].get("call_id").asString)
        assertEquals("Content", result[2].getAsJsonObject("result").get("result").asString)
    }

    @Test
    fun rebuilt_arguments_are_real_json_not_kotlinx_internals() {
        val result = steps(
            listOf(
                AgentMessage.UserMessage(content = "Read files"),
                AgentMessage.AssistantMessage(content = "", toolCalls = listOf(call("c1", "readFile", "a.kt"))),
                AgentMessage.ToolResultMessage(id = "c1", toolName = "readFile", result = "Content")
            )
        )
        val args = result[1].getAsJsonObject("arguments")
        // Passing kotlinx’s JsonObject directly to Gson will reflect {"body":...,"isString":true}
        assertEquals("a.kt", args.get("path").asString)
        assertFalse(args.has("body"))
    }

    @Test
    fun call_without_result_is_dropped_together_with_the_call() {
        val result = steps(
            listOf(
                AgentMessage.UserMessage(content = "Read files"),
                AgentMessage.AssistantMessage(content = "Good", toolCalls = listOf(call("c1", "readFile", "a.kt")))
            )
        )
        // When the user refuses to execute the call, there will be no result. If the call is left, it will be rejected by the server due to the lack of function_result.
        assertEquals(2, result.size)
        assertEquals(InteractionStep.MODEL_OUTPUT, result[1].type())
    }

    @Test
    fun orphan_tool_result_is_dropped() {
        val result = steps(
            listOf(
                AgentMessage.UserMessage(content = "hi"),
                AgentMessage.ToolResultMessage(id = "gone", toolName = "readFile", result = "Content")
            )
        )
        assertEquals(1, result.size)
        assertEquals(InteractionStep.USER_INPUT, result[0].type())
    }

    @Test
    fun out_of_order_result_is_attached_to_its_call() {
        val result = steps(
            listOf(
                AgentMessage.UserMessage(content = "Two tools"),
                AgentMessage.AssistantMessage(
                    content = "",
                    toolCalls = listOf(call("c1", "ask", "x"), call("c2", "readFile", "a.kt"))
                ),
                // askUserQuestion The result of c2 is placed first during the blocking period
                AgentMessage.ToolResultMessage(id = "c2", toolName = "readFile", result = "Content"),
                AgentMessage.ToolResultMessage(id = "c1", toolName = "ask", result = "Answer")
            )
        )
        // The two calls are written continuously first, and then the two results are written together (the same order as the official stateless example)
        assertEquals(
            listOf(
                InteractionStep.USER_INPUT,
                InteractionStep.FUNCTION_CALL,
                InteractionStep.FUNCTION_CALL,
                InteractionStep.FUNCTION_RESULT,
                InteractionStep.FUNCTION_RESULT
            ),
            result.map { it.type() }
        )
        assertEquals("c1", result[3].get("call_id").asString)
        assertEquals("c2", result[4].get("call_id").asString)
    }

    @Test
    fun snapshot_is_replayed_verbatim_keeping_thought_signature() {
        val snapshot = """
            [{'type':'thought','signature':'sig-1'},
             {'type':'function_call','id':'c1','name':'readFile','arguments':{'path':'a.kt'}}]
        """.trimIndent().replace('\'', '"')
        val result = steps(
            listOf(
                AgentMessage.UserMessage(content = "Read files"),
                AgentMessage.AssistantMessage(
                    content = "",
                    toolCalls = listOf(call("c1", "readFile", "a.kt")),
                    thinkingBlocksJson = snapshot
                ),
                AgentMessage.ToolResultMessage(id = "c1", toolName = "readFile", result = "Content")
            )
        )
        assertEquals(4, result.size)
        // The signature cannot be reconstructed and must be returned as it is, otherwise it will not be able to connect to the previous round of reasoning.
        assertEquals(InteractionStep.THOUGHT, result[1].type())
        assertEquals("sig-1", result[1].get("signature").asString)
        assertEquals(InteractionStep.FUNCTION_CALL, result[2].type())
        assertEquals(InteractionStep.FUNCTION_RESULT, result[3].type())
    }

    @Test
    fun snapshot_is_abandoned_when_a_call_lost_its_result() {
        val snapshot = """
            [{'type':'thought','signature':'sig-1'},
             {'type':'function_call','id':'c1','name':'ask','arguments':{}},
             {'type':'function_call','id':'c2','name':'readFile','arguments':{'path':'a.kt'}}]
        """.trimIndent().replace('\'', '"')
        val result = steps(
            listOf(
                AgentMessage.UserMessage(content = "Two tools"),
                AgentMessage.AssistantMessage(
                    content = "Good",
                    toolCalls = listOf(call("c1", "ask", "x"), call("c2", "readFile", "a.kt")),
                    thinkingBlocksJson = snapshot
                ),
                // c1 was rejected by the user, no results
                AgentMessage.ToolResultMessage(id = "c2", toolName = "readFile", result = "Content")
            )
        )
        // The signature in the snapshot will not match the actually issued call sequence, and will be rebuilt according to the text.
        assertEquals(
            listOf(
                InteractionStep.USER_INPUT,
                InteractionStep.MODEL_OUTPUT,
                InteractionStep.FUNCTION_CALL,
                InteractionStep.FUNCTION_RESULT
            ),
            result.map { it.type() }
        )
        assertEquals("c2", result[2].get("id").asString)
    }

    @Test
    fun snapshot_drops_echoed_input_steps() {
        // The server may echo the user_input / function_result we sent and save it for the next round to repeat.
        val steps = listOf(
            json("{'type':'user_input','content':[{'type':'text','text':'hi'}]}"),
            json("{'type':'thought','signature':'sig-1'}"),
            json("{'type':'function_result','call_id':'c1','result':[]}"),
            json("{'type':'model_output','content':[{'type':'text','text':'hello'}]}")
        )
        val snapshot = JsonParser.parseString(snapshotInteractionSteps(steps)!!).asJsonArray
        assertEquals(2, snapshot.size())
        assertEquals(InteractionStep.THOUGHT, snapshot[0].asJsonObject.type())
        assertEquals(InteractionStep.MODEL_OUTPUT, snapshot[1].asJsonObject.type())
    }

    @Test
    fun pure_text_turn_needs_no_snapshot() {
        val steps = listOf(json("{'type':'model_output','content':[{'type':'text','text':'hello'}]}"))
        // Plain text can be reconstructed from the main text, and dropping the snapshot will only result in double writing of the main text.
        assertNull(snapshotInteractionSteps(steps))
    }

    @Test
    fun tool_result_is_emitted_as_plain_result_object_without_images() {
        val result = steps(
            listOf(
                AgentMessage.UserMessage(content = "Screenshot"),
                AgentMessage.AssistantMessage(content = "", toolCalls = listOf(call("c1", "shot", "x"))),
                AgentMessage.ToolResultMessage(
                    id = "c1",
                    toolName = "shot",
                    result = "Screenshot taken",
                    images = listOf(AgentImage(mimeType = "image/png", base64Data = "BBB"))
                )
            )
        )
        // result is returned as an object (compatible with the rejection of array result when some transit gateways convert generateContent);
        // The image produced by the tool is not returned - the image has been displayed to the user, and entering the context will only expand the token.
        val resultObj = result[2].getAsJsonObject("result")
        assertEquals("Screenshot taken", resultObj.get("result").asString)
        assertFalse(resultObj.has("images"))
    }

    @Test
    fun assistant_generated_images_are_rebuilt_into_model_output_blocks() {
        val result = steps(
            listOf(
                AgentMessage.UserMessage(content = "Draw a cat"),
                AgentMessage.AssistantMessage(
                    content = "Finished",
                    images = listOf(AgentImage(mimeType = "image/png", base64Data = "CCC"))
                )
            )
        )
        assertEquals(InteractionStep.MODEL_OUTPUT, result[1].type())
        val content = result[1].getAsJsonArray("content")
        assertEquals(2, content.size())
        assertEquals("text", content[0].asJsonObject.get("type").asString)
        assertEquals("image", content[1].asJsonObject.get("type").asString)
        // Interactions' image block tiles mime_type/data (different from generateContent's inline_data)
        assertEquals("image/png", content[1].asJsonObject.get("mime_type").asString)
        assertEquals("CCC", content[1].asJsonObject.get("data").asString)
    }

    @Test
    fun assistant_image_turn_abandons_snapshot_to_keep_base64_out_of_db() {
        // If the picture snapshot is played back as it is, it will carry a large base64 (4K picture about 10MB), which will overwhelm the database row.
        // Therefore, if there is a picture, the snapshot will be discarded and reconstructed according to text + picture (the impact of signature loss is controllable).
        val snapshot = """
            [{'type':'thought','signature':'sig-1'}]
        """.trimIndent().replace('\'', '"')
        val result = steps(
            listOf(
                AgentMessage.UserMessage(content = "Draw a cat"),
                AgentMessage.AssistantMessage(
                    content = "Finished",
                    thinkingBlocksJson = snapshot,
                    images = listOf(AgentImage(mimeType = "image/png", base64Data = "CCC"))
                )
            )
        )
        assertEquals(InteractionStep.MODEL_OUTPUT, result[1].type())
        val content = result[1].getAsJsonArray("content")
        assertEquals(2, content.size())
        assertEquals("image", content[1].asJsonObject.get("type").asString)
        assertEquals("CCC", content[1].asJsonObject.get("data").asString)
    }

    @Test
    fun assistant_pure_image_turn_emits_model_output_with_image_only() {
        val result = steps(
            listOf(
                AgentMessage.UserMessage(content = "Draw a cat"),
                AgentMessage.AssistantMessage(
                    content = "",
                    images = listOf(AgentImage(mimeType = "image/png", base64Data = "CCC"))
                )
            )
        )
        assertEquals(InteractionStep.MODEL_OUTPUT, result[1].type())
        val content = result[1].getAsJsonArray("content")
        assertEquals(1, content.size())
        assertEquals("image", content[0].asJsonObject.get("type").asString)
    }
}
