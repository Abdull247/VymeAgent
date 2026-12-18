package vyme.ai.agent.feature.agent.domain.tool

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private val projectionJson = Json { ignoreUnknownKeys = true }

/**
 * The streamlined result text fed to the model by file-based tools, aligned with the edit / write semantics of opencode:
 * - editFile: one sentence confirmation + number of substitutions + number of added and deleted lines + diff preview (truncation);
 * - writeFile: One sentence confirmation + number of lines, no content is echoed.
 *
 * Only projects successful results, other tools/failures return null, and the caller falls back with the complete result.
 * Note: This text is only fed to the model, UI and persistence still take the complete diff of the result.
 */
fun modelToolResultText(toolName: String, transportJson: String): String? {
    val raw = transportJson.trim()
    if (raw.isEmpty()) return null
    val obj = runCatching { projectionJson.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
    if (obj["status"]?.jsonPrimitive?.contentOrNull != "success") return null
    val data = obj["data"] as? JsonObject ?: return null
    return when (toolName) {
        "editFile" -> editProjection(data)
        "writeFile" -> writeProjection(data)
        else -> null
    }
}

private fun editProjection(data: JsonObject): String? {
    val path = data["path"]?.jsonPrimitive?.contentOrNull ?: return null
    val replacements = data["replacements"]?.jsonPrimitive?.intOrNull ?: 0
    val added = data["added_lines"]?.jsonPrimitive?.intOrNull ?: 0
    val removed = data["removed_lines"]?.jsonPrimitive?.intOrNull ?: 0
    val lines = buildList {
        add("Edited file successfully: $path")
        add("Replacements: $replacements")
        add("Changed lines: +$added -$removed")
        diffPreview(data)?.let { add("```diff"); addAll(it); add("```") }
    }
    return if (lines.isEmpty()) null else lines.joinToString("\n")
}

private fun writeProjection(data: JsonObject): String? {
    val path = data["path"]?.jsonPrimitive?.contentOrNull ?: return null
    val created = data["created"]?.jsonPrimitive?.contentOrNull == "true"
    val added = data["added_lines"]?.jsonPrimitive?.intOrNull ?: 0
    val removed = data["removed_lines"]?.jsonPrimitive?.intOrNull ?: 0
    val total = data["lines_written"]?.jsonPrimitive?.intOrNull ?: data["total_lines"]?.jsonPrimitive?.intOrNull
    val verb = if (created) "Created" else "Wrote"
    val lines = buildList {
        add("$verb file successfully: $path (lines: ${total ?: "?"}, +$added -$removed)")
    }
    return lines.joinToString("\n")
}

/** Take the first few lines of diff from hunks for preview, and truncate each line if it is too long. Returns null if hunks is empty. */
private fun diffPreview(data: JsonObject): List<String>? {
    val hunks = data["hunks"]?.jsonArray ?: return null
    val all = buildList {
        hunks.forEach { el ->
            val h = el.jsonObject
            (h["diff"]?.jsonPrimitive?.contentOrNull)?.let { this += it }
        }
    }
    if (all.isEmpty()) return null
    val lines = all
        .flatMap { it.split("\n") }
        .map { if (it.length > 240) it.take(240) + "..." else it }
    return lines.take(6)
}