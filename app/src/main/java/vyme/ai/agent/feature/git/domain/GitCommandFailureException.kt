package vyme.ai.agent.feature.git.domain

/**
 * The git command ends with a non-zero exit code (a true failure), which is different from an abnormal process crash. Carry the text output by git itself (stderr takes precedence),
 * The UI accordingly corrects the "success" false positive to "failure + reason". Representative scenarios: No signature submission configured, unauthorized, merge conflicts, no remote, etc.
 *
 * @param output git stdout+stderr Merge text into [message] for UI display and log troubleshooting.
 */
open class GitCommandFailureException(val output: String) : Exception(output)

/**
 * The git output exceeds the engine limit ([vyme.ai.agent.feature.agent.domain.container.MAX_UNBOUNDED_CHARS]) and is truncated.
 * Inherits [GitCommandFailureException], the existing failure handling path (toast) automatically takes effect; a caller with complete content is required
 * (diff takes the file content) captures it separately and downgrades it to a "file too large" prompt, instead of parsing half of the data.
 */
class GitOutputTooLargeException : GitCommandFailureException("Output too large and truncated; narrow the scope and retry")
