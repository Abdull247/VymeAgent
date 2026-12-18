package vyme.ai.agent.feature.agent.data.remote.gemini

/**
 * Interactions API (`v1beta/interactions`).
 *
 * is different from `contents[].parts[]` of generateContent: a round of dialogue is split into independent steps on the timeline.
 * Tool calling, thinking, and model output each occupy one step. During stateless playback, the entire history is the step array.
 */
object InteractionStep {
    /** User input, text in `content` (Content array, also accepts plain string). */
    const val USER_INPUT = "user_input"

    /** Model output, the text is in `content` (Content array). */
    const val MODEL_OUTPUT = "model_output"

    /**
     * Thinking step: `signature` is the signature used for back-end verification, `summary` is the optional thinking summary (Content array).
     * In stateless mode, it must be returned as it is, otherwise it will not be able to connect to the previous round of reasoning context.
     */
    const val THOUGHT = "thought"

    /** Model request calling function: `id` / `name` / `arguments` (object, not string). */
    const val FUNCTION_CALL = "function_call"

    /** Function execution result: `call_id` corresponds to the called `id`, `result` is the Content array/object/string. The value of Content block `call_id` of */
    const val FUNCTION_RESULT = "function_result"
}

/** Interactions. */
object InteractionContent {
    const val TEXT = "text"
    const val IMAGE = "image"
}

/**
 * Interactions The event type of streaming SSE, the discriminating field is **`event_type`** (not `type`).
 *
 * life cycle events include `interaction` objects (including status / usage), and step events are grouped by `index`.
 * The stream ** does not send `[DONE]`**. When it ends, you can only check whether the status of the interaction has reached the final state (see [TERMINAL_STATUSES]).
 */
object InteractionEvent {
    const val STEP_START = "step.start"
    const val STEP_DELTA = "step.delta"
    const val STEP_STOP = "step.stop"

    /** Transport layer/platform error, with `error: {code, message}` itself. */
    const val ERROR = "error"

    /** Life cycle event prefix: created / in_progress / status_update / requires_action / completed, etc. */
    const val LIFECYCLE_PREFIX = "interaction."
}

/** `step.delta`. */
object InteractionDelta {
    /** Text increment, text at `text`. */
    const val TEXT = "text"

    /** Think summary increment: The text is at `content.text` (partially implemented directly in `text`). */
    const val THOUGHT_SUMMARY = "thought_summary"

    /** Another way of writing the same, this is used in the migration guide example. */
    const val THOUGHT = "thought"

    /** Thought signature, value is `signature`; hang on the corresponding thought step. */
    const val THOUGHT_SIGNATURE = "thought_signature"

    /** The tool input parameters are incremented verbatim, and the fragment is at `arguments` (migration guide writing `partial_arguments`). */
    const val ARGUMENTS = "arguments_delta"

    /** Another way of writing the same. */
    const val ARGUMENTS_LEGACY = "arguments"
}

/**
 * The final state of interaction. Reading any final state in streaming mode can stop reading the stream:
 * When there are tools to be executed, the server stops at `requires_action`, and will not issue `completed` again.
 * Just wait for `completed` and it will read all the way to the end of the stream and be mistakenly judged as a broken stream.
 */
val TERMINAL_STATUSES = setOf(
    "completed",
    "requires_action",
    "incomplete",
    "failed",
    "cancelled",
    "budget_exceeded"
)
