package vyme.ai.agent.feature.agent.domain.provider

import vyme.ai.agent.feature.agent.data.remote.gemini.InteractionStep
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Interactions streaming event parsing ([GeminiInteractionsStreamAccumulator]) and non-streaming steps parsing.
 *
 * Coverage point: After finishing, press interaction status to final state judgment (the official does not issue `[DONE]`, and the tool wheel stops at
 * `requires_action` will not be sent again `completed`), tool input parameter verbatim aggregation, thinking signature into snapshot,
 * and usage's "output does not include thinking and needs to be added."
 */
class GeminiInteractionsStreamAccumulatorTest {

    /** Event JSON is written in single quotes to avoid layers of escaping; replace it with double quotes before parsing. */
    private fun event(json: String): JsonObject =
        JsonParser.parseString(json.replace('\'', '"')).asJsonObject

    private fun feed(acc: GeminiInteractionsStreamAccumulator, vararg events: String): List<InteractionsDelta> =
        events.mapNotNull { acc.accept(event(it)) }

    private fun snapshotOf(response: AIResponse) =
        JsonParser.parseString(response.thinkingBlocksJson!!).asJsonArray

    @Test
    fun text_deltas_accumulate_and_stream_out() {
        val acc = GeminiInteractionsStreamAccumulator()
        val deltas = feed(
            acc,
            "{'event_type':'step.start','index':1,'step':{'type':'model_output'}}",
            "{'event_type':'step.delta','index':1,'delta':{'type':'text','text':'AI '}}",
            "{'event_type':'step.delta','index':1,'delta':{'type':'text','text':'works'}}",
            "{'event_type':'step.stop','index':1}",
            "{'event_type':'interaction.completed','interaction':{'id':'i1','status':'completed'}}"
        )
        assertEquals(listOf("AI ", "works"), deltas.map { (it as InteractionsDelta.Text).text })
        assertTrue(acc.terminated)
        val response = acc.toResponse()
        assertEquals("AI works", response.content)
        assertEquals("completed", response.stopReason)
        // The plain text wheel does not require snapshots and avoids double writing with the main text.
        assertNull(response.thinkingBlocksJson)
    }

    @Test
    fun thought_summary_streams_as_reasoning_and_signature_lands_in_snapshot() {
        val acc = GeminiInteractionsStreamAccumulator()
        val deltas = feed(
            acc,
            "{'event_type':'step.start','index':0,'step':{'type':'thought'}}",
            "{'event_type':'step.delta','index':0,'delta':{'type':'thought_summary','content':{'type':'text','text':'Look at the file first'}}}",
            "{'event_type':'step.delta','index':0,'delta':{'type':'thought_signature','signature':'sig-1'}}",
            "{'event_type':'step.stop','index':0}",
            "{'event_type':'step.start','index':1,'step':{'type':'model_output'}}",
            "{'event_type':'step.delta','index':1,'delta':{'type':'text','text':'OK'}}",
            "{'event_type':'interaction.completed','interaction':{'status':'completed'}}"
        )
        assertEquals("Read the file first", (deltas[0] as InteractionsDelta.Reasoning).text)
        val response = acc.toResponse()
        assertEquals("Read the file first", response.reasoning)
        assertEquals("Good", response.content)
        val snapshot = snapshotOf(response)
        assertEquals(2, snapshot.size())
        assertEquals(InteractionStep.THOUGHT, snapshot[0].asJsonObject.get("type").asString)
        // signature cannot be reconstructed and must be uploaded through snapshot
        assertEquals("sig-1", snapshot[0].asJsonObject.get("signature").asString)
        assertEquals(InteractionStep.MODEL_OUTPUT, snapshot[1].asJsonObject.get("type").asString)
    }

    @Test
    fun thought_delta_with_inline_text_is_also_accepted() {
        val acc = GeminiInteractionsStreamAccumulator()
        // Migration guide example puts the thinking text directly on delta.text
        val deltas = feed(
            acc,
            "{'event_type':'step.start','index':0,'step':{'type':'thought'}}",
            "{'event_type':'step.delta','index':0,'delta':{'type':'thought','text':'Thinking'}}"
        )
        assertEquals("Thinking", (deltas.single() as InteractionsDelta.Reasoning).text)
    }

    @Test
    fun function_call_name_is_declared_at_step_start() {
        val acc = GeminiInteractionsStreamAccumulator()

        // The name is reached at step.start: the UI relies on it to change "thinking" into a specific scene in advance
        val declared = acc.accept(
            event("{'event_type':'step.start','index':1,'step':{'type':'function_call','id':'fc_1','name':'readFile'}}")
        )
        assertEquals("readFile", (declared as InteractionsDelta.ToolCallDeclared).name)

        // The same step is only broadcast once, and parameter increment does not generate a statement.
        assertNull(
            acc.accept(event("{'event_type':'step.delta','index':1,'delta':{'type':'arguments_delta','arguments':'{}'}}"))
        )

        // The statement cannot interrupt other parsing of this step: the complete arguments brought by step.start will still fall into the aggregation result
        val withArgs = GeminiInteractionsStreamAccumulator()
        withArgs.accept(
            event("{'event_type':'step.start','index':1,'step':{'type':'function_call','id':'fc_2','name':'readFile','arguments':{'path':'b.kt'}}}")
        )
        withArgs.accept(event("{'event_type':'interaction.requires_action','interaction':{'status':'requires_action'}}"))
        val call = withArgs.toResponse().toolCalls.single()
        assertEquals("readFile", call.name)
        assertEquals("b.kt", call.arguments["path"].toString().trim('"'))
    }

    @Test
    fun function_call_arguments_are_accumulated_from_deltas() {
        val acc = GeminiInteractionsStreamAccumulator()
        feed(
            acc,
            "{'event_type':'step.start','index':1,'step':{'type':'function_call','id':'fc_1','name':'readFile'}}",
            "{'event_type':'step.delta','index':1,'delta':{'type':'arguments_delta','arguments':'{\\'path\\':'}}",
            "{'event_type':'step.delta','index':1,'delta':{'type':'arguments_delta','arguments':'\\'a.kt\\'}'}}",
            "{'event_type':'step.stop','index':1,'status':'waiting'}",
            "{'event_type':'interaction.requires_action','interaction':{'status':'requires_action'}}"
        )
        val response = acc.toResponse()
        val call = response.toolCalls.single()
        assertEquals("fc_1", call.id)
        assertEquals("readFile", call.name)
        assertEquals("a.kt", call.arguments["path"].toString().trim('"'))
        assertEquals("requires_action", response.stopReason)
    }

    @Test
    fun requires_action_terminates_the_stream() {
        val acc = GeminiInteractionsStreamAccumulator()
        feed(acc, "{'event_type':'interaction.created','interaction':{'status':'in_progress'}}")
        assertFalse(acc.terminated)
        // The tool wheel stops at requires_action, and the server will not send completed again; just waiting for completed will be mistakenly judged as flow interruption.
        feed(acc, "{'event_type':'interaction.status_update','interaction_id':'i1','status':'requires_action'}")
        assertTrue(acc.terminated)
    }

    @Test
    fun status_written_only_in_the_event_name_is_still_recognized() {
        val acc = GeminiInteractionsStreamAccumulator()
        feed(acc, "{'event_type':'interaction.requires_action','interaction':{'id':'i1'}}")
        assertTrue(acc.terminated)
        assertEquals("requires_action", acc.toResponse().stopReason)
    }

    @Test
    fun migration_guide_style_type_field_is_accepted() {
        val acc = GeminiInteractionsStreamAccumulator()
        // The REST example in the migration guide uses `type` instead of the reference document’s `event_type`
        val deltas = feed(
            acc,
            "{'type':'step.start','index':0,'step':{'type':'model_output'}}",
            "{'type':'step.delta','index':0,'delta':{'type':'text','text':'hi'}}",
            "{'type':'interaction.completed','interaction':{'status':'completed'}}"
        )
        assertEquals("hi", (deltas.single() as InteractionsDelta.Text).text)
        assertTrue(acc.terminated)
    }

    @Test
    fun usage_adds_thought_tokens_into_output() {
        val acc = GeminiInteractionsStreamAccumulator()
        feed(
            acc,
            "{'event_type':'interaction.completed','interaction':{'status':'completed','usage':" +
                "{'total_input_tokens':7,'total_output_tokens':20,'total_thought_tokens':22,'total_cached_tokens':3}}}"
        )
        val response = acc.toResponse()
        assertEquals(7, response.inputTokens)
        // total_output_tokens does not include thinking, while thinking is charged according to the output price (official example total = 7+20+22 = 49)
        assertEquals(42, response.outputTokens)
        assertEquals(3, response.cachedInputTokens)
    }

    @Test
    fun incomplete_status_is_treated_as_truncation() {
        val acc = GeminiInteractionsStreamAccumulator()
        feed(
            acc,
            "{'event_type':'step.start','index':0,'step':{'type':'model_output'}}",
            "{'event_type':'step.delta','index':0,'delta':{'type':'text','text':'half sentence'}}",
            "{'event_type':'interaction.completed','interaction':{'status':'incomplete'}}"
        )
        // The semantics of hitting the output upper limit change from finishReason=MAX_TOKENS to status=incomplete,
        // Only when normalized to length can trigger the upper layer continuation, otherwise the answer will be silently truncated.
        val response = acc.toResponse()
        assertEquals("length", response.stopReason)
        assertTrue(response.isTruncated)
    }

    @Test
    fun failed_status_carries_error_message_for_the_user() {
        val acc = GeminiInteractionsStreamAccumulator()
        feed(
            acc,
            "{'event_type':'interaction.completed','interaction':{'status':'failed'," +
                "'errors':[{'code':'internal','message':'The backend has deserted'}]}} When"
        )
        val response = acc.toResponse()
        assertTrue(response.isAborted)
        // failed, the text is usually empty, and the user will see a blank bubble when it ends silently.
        assertEquals("The backend is deserted", response.stopDetail)
    }

    @Test
    fun error_event_throws_for_retry_classification() {
        val acc = GeminiInteractionsStreamAccumulator()
        val error = runCatching {
            acc.accept(event("{'event_type':'error','error':{'code':'not_found','message':'Not found'}}"))
        }.exceptionOrNull()
        assertTrue(error is StreamApiException)
        assertEquals("not_found", (error as StreamApiException).code)
    }

    @Test
    fun non_stream_steps_parse_text_thought_and_function_call() {
        val steps = JsonParser.parseString(
            """
            [{'type':'thought','signature':'sig-1','summary':[{'type':'text','text':'think about it'}]},
             {'type':'model_output','content':[{'type':'text','text':'for you'}]},
             {'type':'function_call','id':'fc_1','name':'readFile','arguments':{'path':'a.kt'}}]
            """.trimIndent().replace('\'', '"')
        ).asJsonArray

        val parsed = parseInteractionSteps(steps)
        assertEquals("for you", parsed.text)
        assertEquals("Think about it", parsed.reasoning)
        val call = parsed.toolCalls.single()
        assertEquals("fc_1", call.id)
        assertEquals("readFile", call.name)
        assertEquals("a.kt", call.arguments["path"].toString().trim('"'))
        // If you have thought / function_call, you must leave a snapshot postback
        assertEquals(3, JsonParser.parseString(parsed.stepsSnapshotJson!!).asJsonArray.size())
    }

    @Test
    fun stream_falls_back_to_steps_carried_by_the_terminal_event() {
        val acc = GeminiInteractionsStreamAccumulator()
        // When all deltas are lost in the middle, the steps in the termination event are used to make up for it.
        feed(
            acc,
            "{'event_type':'interaction.completed','interaction':{'status':'completed','steps':" +
                "[{'type':'model_output','content':[{'type':'text','text':'Text'}]}]}}"
        )
        assertEquals("Secret text", acc.toResponse().content)
    }

    @Test
    fun usage_riding_on_step_delta_metadata_is_absorbed() {
        val acc = GeminiInteractionsStreamAccumulator()
        feed(
            acc,
            "{'event_type':'step.delta','index':0,'delta':{'type':'text','text':'hi'}," +
                "'metadata':{'total_usage':{'total_input_tokens':5,'total_output_tokens':2}}}"
        )
        assertEquals(5, acc.toResponse().inputTokens)
    }

    @Test
    fun parse_steps_extracts_image_blocks_from_model_output() {
        val steps = JsonParser.parseString(
            """
            [{'type':'model_output','content':[
              {'type':'text','text':'Finished painting'},
              {'type':'image','mime_type':'image/png','data':'AAAABB=='}]}]
            """.trimIndent().replace('\'', '"')
        ).asJsonArray
        val output = parseInteractionSteps(steps)
        assertEquals("Finished", output.text)
        assertEquals(1, output.images.size)
        assertEquals("image/png", output.images[0].mimeType)
        assertEquals("AAAABB==", output.images[0].base64Data)
    }

    @Test
    fun stream_start_event_with_image_content_lands_in_response_images() {
        val acc = GeminiInteractionsStreamAccumulator()
        // Under streaming, the entire image arrives with the complete load of step.start, and no streaming increment is generated.
        feed(
            acc,
            "{'event_type':'step.start','index':0,'step':{'type':'model_output','content':[" +
                "{'type':'text','text':'Tulai'},{'type':'image','mime_type':'image/png','data':'QUJD'}]}}",
            "{'event_type':'step.stop','index':0}",
            "{'event_type':'interaction.completed','interaction':{'status':'completed','steps':[]}}"
        )
        val response = acc.toResponse()
        assertEquals("Picture", response.content)
        assertEquals(1, response.images.size)
        assertEquals("image/png", response.images[0].mimeType)
        assertEquals("QUJD", response.images[0].base64Data)
    }

    @Test
    fun terminal_event_steps_with_images_are_the_fallback() {
        val acc = GeminiInteractionsStreamAccumulator()
        // When step.start does not include a picture, the steps carried by the termination event will analyze the picture.
        feed(
            acc,
            "{'event_type':'interaction.completed','interaction':{'status':'completed','steps':" +
                "[{'type':'model_output','content':[{'type':'image','mime_type':'image/jpeg','data':'MTIz'}]}]}}"
        )
        val response = acc.toResponse()
        assertEquals(1, response.images.size)
        assertEquals("image/jpeg", response.images[0].mimeType)
        assertEquals("MTIz", response.images[0].base64Data)
    }
}
