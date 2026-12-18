package vyme.ai.agent.feature.agent.domain.tool.question

/**
 * After AI calls the ask_user_question tool, it suspends the request object waiting for the user's answer.
 *
 * @param id The unique identifier of this call (corresponding to ToolCall.id), used for pairing when resolve.
 * @param questions 1-4 questions to be asked from the user this time.
 */
data class PendingUserQuestion(
    val id: String,
    val questions: List<QuestionItem>
)

/**
 * Single question.
 *
 * @param question The complete question text, such as "Which library should be used to make HTTP requests?"
 * @param header short tag (≤12 characters), displayed as Chip/Tag, such as "library" and "solution".
 * @param options 2-4 default options (the UI will automatically add an "other" option).
 * @param multiSelect Whether to allow multiple selections. false = single selection RadioButton, true = multiple selection Checkbox.
 */
data class QuestionItem(
    val question: String,
    val header: String,
    val options: List<QuestionOption>,
    val multiSelect: Boolean = false
)

/**
 * Single option.
 *
 * @param label option label (short 1-5 words), such as "OkHttp (recommended)".
 * @param description Option description, explaining the meaning or pros and cons of selecting it.
 */
data class QuestionOption(
    val label: String,
    val description: String
)

/**
 * All user answers to a ask_user_question.
 *
 * @param answers Each question corresponds to a [SingleAnswer]. If the user clicks "Supplement", this list will be empty.
 */
data class UserQuestionAnswer(
    val answers: List<SingleAnswer>
)

/**
 * Response to a single question.
 *
 * @param question Original question text (facilitates AI to determine which question the answer is for).
 * @param selected The option label list selected by the user (single selection = 1 element, multiple selections may be multiple).
 * @param customText If the user selects "Other" and enters custom text, it is stored in this field; otherwise, it is null.
 */
data class SingleAnswer(
    val question: String,
    val selected: List<String>,
    val customText: String? = null
)
