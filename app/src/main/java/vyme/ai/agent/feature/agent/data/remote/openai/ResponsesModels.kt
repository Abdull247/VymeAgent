package vyme.ai.agent.feature.agent.data.remote.openai

/**
 * Function tool definition of Responses API: fields are laid directly on the item, there is no Chat Completions
 * `function` Nesting levels. Sending a nested structure will be rejected by the server with "tools[0]: missing field `name`".
 */
data class ResponsesToolDefinition(
    val type: String = "function",
    val name: String,
    val description: String,
    val parameters: Map<String, Any>,
    /**
     * In the official schema, `strict` does not have the optional mark, and is always false: strict mode requires the parameter schema to be entered.
     * Meets the structured output subset (all fields required + additionalProperties:false), but the tool does not guarantee it.
     */
    val strict: Boolean = false
)

/**
 * Responses Semantic event type for streaming SSE.
 * Unlike Chat Completions' delta frames, the stream ends with one of [COMPLETED] / [INCOMPLETE] / [FAILED],
 * ** is not sent `data: [DONE]`**, so the end judgment can only look at the termination event.
 */
object ResponsesEvent {
    const val OUTPUT_TEXT_DELTA = "response.output_text.delta"
    /** Model refuses to answer: The refusal indicates that separate events and separate parts will not appear in output_text. */
    const val REFUSAL_DELTA = "response.refusal.delta"
    const val REASONING_TEXT_DELTA = "response.reasoning_text.delta"
    /** The thinking summary of the official reasoning model (o series/gpt-5 series) follows this event instead of reasoning_text. */
    const val REASONING_SUMMARY_TEXT_DELTA = "response.reasoning_summary_text.delta"
    const val OUTPUT_ITEM_ADDED = "response.output_item.added"
    const val OUTPUT_ITEM_DONE = "response.output_item.done"
    const val FUNCTION_CALL_ARGS_DELTA = "response.function_call_arguments.delta"
    const val FUNCTION_CALL_ARGS_DONE = "response.function_call_arguments.done"
    const val COMPLETED = "response.completed"
    const val INCOMPLETE = "response.incomplete"
    const val FAILED = "response.failed"
    /** Transport layer error event: juxtaposed with three termination events, with code/message itself. */
    const val ERROR = "error"
    /** Same as above, the official SDK handles both namings. */
    const val RESPONSE_ERROR = "response.error"
}

/** Responses input/output item’s `type` value. */
object ResponsesItem {
    const val MESSAGE = "message"
    const val FUNCTION_CALL = "function_call"
    const val FUNCTION_CALL_OUTPUT = "function_call_output"
    const val REASONING = "reasoning"
    /** The image item produced by the model through the server-side image_generation tool, `result` is base64. */
    const val IMAGE_GENERATION_CALL = "image_generation_call"
}

/** Responses content part’s `type` value. */
object ResponsesPart {
    const val INPUT_TEXT = "input_text"
    const val OUTPUT_TEXT = "output_text"
    const val INPUT_IMAGE = "input_image"
    const val REASONING_TEXT = "reasoning_text"
    /** The `summary` array element type of reasoning item. */
    const val SUMMARY_TEXT = "summary_text"
    /** When the model refuses to answer the part in the message item, the text is in the `refusal` field instead of `text`. */
    const val REFUSAL = "refusal"
}
