package dev.shuttermate.llm

import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * One reply from the model: per-category scores and a tip. [photo] false = not a camera view.
 * [nothingToFix] = the model's own pick was "just take it", whatever the score.
 */
data class Verdict(
    val photo: Boolean,
    val scores: Map<String, Int>,
    val tip: String,
    val overall: Float = if (scores.isEmpty()) 0f else scores.values.average().toFloat(),
    val nothingToFix: Boolean = false,
) {
    /** Worth pressing the shutter: over the line, or just under it with nothing the model would change. */
    fun isGood(greatThreshold: Int) = overall >= greatThreshold || (nothingToFix && overall >= greatThreshold - 1)

    val weakest: String? get() = scores.minByOrNull { it.value }?.key
}

object VerdictParser {
    /** Tolerant: takes the first {...} block in the output; null if a photo came back without scores. */
    fun parse(raw: String): Verdict? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val obj = runCatching { JsonParser.parseString(raw.substring(start, end + 1)).asJsonObject }
            .getOrNull() ?: return null
        val photo = obj.bool("photo") ?: true
        val scores = Prompts.CATEGORIES.keys
            .mapNotNull { k -> obj.int(k)?.let { k to it.coerceIn(1, 10) } }
            .toMap()
        if (photo && scores.isEmpty()) return null
        return Verdict(photo, scores, obj.str("tip").trim('"', ' ').trimEnd('.'))
    }

    private fun JsonObject.str(key: String): String =
        runCatching { get(key)?.takeIf { it.isJsonPrimitive }?.asString }.getOrNull().orEmpty().trim()

    private fun JsonObject.bool(key: String): Boolean? =
        runCatching { get(key)?.takeIf { it.isJsonPrimitive }?.asBoolean }.getOrNull()

    private fun JsonObject.int(key: String): Int? =
        runCatching { get(key)?.takeIf { it.isJsonPrimitive }?.asDouble?.toInt() }.getOrNull()
}
