package dev.shuttermate.llm

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import kotlin.math.roundToInt

/** A Gemini failure with a message short enough for the pill, and how long to wait before trying again. */
class GeminiException(message: String, val retryMs: Long) : IOException(message)

/**
 * The two Gemini models, over plain REST. Blocking: call from a background dispatcher.
 * The key only ever goes in a request header, never in a URL, log line or error message.
 */
class GeminiClient(private val apiKey: String) {
    private val gson = Gson()

    /** Decision 2: fixed questions in, scores and one picked tip out. Generates no text. */
    fun decide(jpeg: ByteArray): Pair<Verdict?, String> {
        val body = mapOf(
            "model" to "gemini-decision-2",
            "input" to listOf(image(jpeg), text(Decisions.CONTEXT)),
            "questions" to Decisions.QUESTIONS,
        )
        val raw = post("decisions", body)
        return Decisions.parse(raw) to raw
    }

    /** Flash-Lite: the scoring prompt plus recent replies in, JSON with a freely written tip out. */
    fun generate(jpeg: ByteArray, history: List<Verdict>, greatThreshold: Int): Pair<Verdict?, String> {
        val scores = Prompts.CATEGORIES.keys.associateWith { mapOf("type" to "integer") }
        val body = mapOf(
            "model" to "gemini-3.5-flash-lite",
            "store" to false,
            "system_instruction" to Prompts.gemini(greatThreshold),
            "input" to listOf(image(jpeg), text(Prompts.user(history))),
            "generation_config" to mapOf("thinking_level" to "minimal"),
            "response_format" to mapOf(
                "type" to "text",
                "mime_type" to "application/json",
                "schema" to mapOf(
                    "type" to "object",
                    "properties" to mapOf("photo" to mapOf("type" to "boolean")) + scores + mapOf("tip" to mapOf("type" to "string")),
                    "required" to listOf("photo") + scores.keys + "tip",
                ),
            ),
        )
        val raw = outputText(post("interactions", body))
        return VerdictParser.parse(raw) to raw
    }

    private fun image(jpeg: ByteArray) = mapOf(
        "type" to "image",
        "mime_type" to "image/jpeg",
        "resolution" to "high",
        "data" to Base64.getEncoder().encodeToString(jpeg),
    )

    private fun text(s: String) = mapOf("type" to "text", "text" to s)

    private fun post(path: String, body: Any): String {
        val conn = URL("https://generativelanguage.googleapis.com/v1beta/$path").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 8_000
            conn.readTimeout = 15_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("x-goog-api-key", apiKey)
            conn.outputStream.use { it.write(gson.toJson(body).toByteArray()) }
            val code = conn.responseCode
            if (code in 200..299) return conn.inputStream.bufferedReader().use { it.readText() }
            throw error(code, conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty())
        } catch (e: GeminiException) {
            throw e
        } catch (e: IOException) {
            throw GeminiException("No connection to Gemini", 5_000)
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        /** Pulls the model's text out of an Interactions API response. */
        fun outputText(response: String): String = runCatching {
            JsonParser.parseString(response).asJsonObject.getAsJsonArray("steps")
                .map { it.asJsonObject }
                .filter { it.get("type")?.asString == "model_output" }
                .flatMap { it.getAsJsonArray("content") ?: emptyList() }
                .mapNotNull { it.asJsonObject.get("text")?.asString }
                .joinToString("")
        }.getOrDefault("")

        fun error(code: Int, body: String): GeminiException = when {
            code == 429 && "PerDay" in body -> GeminiException("Today's free Gemini limit is used up", 10 * 60_000)
            code == 429 -> GeminiException("Gemini rate limit, waiting a bit", 15_000)
            code == 401 || code == 403 || "API key" in body || "API_KEY" in body ->
                GeminiException("Gemini rejected the API key", 60_000)
            code >= 500 -> GeminiException("Gemini is busy, retrying", 5_000)
            else -> GeminiException("Gemini error $code", 15_000)
        }
    }
}

/** The questions put to Decision 2, and how its answers become a [Verdict]. */
object Decisions {
    const val CONTEXT = "The image is a phone screenshot of a camera app. Ignore its buttons, icons, text and black bars; " +
        "judge only the picture inside the viewfinder."

    /** Below this, the screen isn't a camera view. Real viewfinders score 0.5 or more, app screens near 0. */
    private const val PHOTO_MIN = 0.25

    private const val TAKE_IT = "take_it"

    private class Tip(val advice: String, val whenToUse: String)

    private val TIPS = linkedMapOf(
        TAKE_IT to Tip("", "Nothing needs fixing; the picture is already good"),
        "pan_left" to Tip("Point the phone a bit left", "Subject is cut off by, or jammed against, the left edge"),
        "pan_right" to Tip("Point the phone a bit right", "Subject is cut off by, or jammed against, the right edge"),
        "tilt_up" to Tip("Tilt up, the top is cut off", "Top of the subject, such as the head, is cut off by the top edge"),
        "tilt_down" to Tip("Tilt down, the bottom is cut off", "Bottom of the subject, such as the feet, is cut off by the bottom edge"),
        "step_back" to Tip("Step back to give it more room", "Subject is too large or too tight and needs more room"),
        "move_closer" to Tip("Move closer to your subject", "Subject is small and lost in a large scene"),
        "level_phone" to Tip("Level the phone, it's tilted", "Horizon, water line, trees or buildings are tilted"),
        "get_lower" to Tip("Get lower, down to their eye level", "Child, pet or low subject is shot from above, looking down on it"),
        "hold_steady" to Tip("Hold still, it's blurry", "Picture is smeared by motion blur"),
        "tap_focus" to Tip("Tap your subject to focus", "Subject is out of focus but there is no motion blur"),
        "more_light" to Tip("Find more light, it's too dark", "Whole picture is too dark"),
        "turn_to_light" to Tip("Turn so the light hits your subject", "Subject is backlit or in shadow while the background is bright"),
        "find_shade" to Tip("Move into softer light or shade", "Light is harsh or highlights are blown out"),
        "clean_background" to Tip("Shift sideways for a cleaner background", "Clutter or something distracting behind the subject"),
        "clear_foreground" to Tip("Move around what's blocking the view", "An object, finger or person in front blocks the subject"),
        "find_subject" to Tip("Pick one clear subject", "There is no clear subject at all"),
    )

    private fun score(question: String, vararg levels: String) =
        mapOf("type" to "score", "instructions" to question, "criteria" to levels.toList())

    val QUESTIONS: Map<String, Any> = mapOf(
        "photo" to mapOf(
            "type" to "noul",
            "instructions" to "Does this screen show a live camera viewfinder or a real-world photo scene, " +
                "rather than an app interface, home screen, settings page, menu, chat or web page?",
        ),
        "lighting" to score(
            "How good is the lighting on the main subject?",
            "Unusable: nearly black, or blown out to white",
            "Poor: subject is hard to see, very dim or badly overexposed",
            "Weak: noticeably dim, harsh or flat",
            "Fine: ordinary usable light",
            "Good: subject well lit",
            "Excellent: beautiful, flattering light",
        ),
        "framing" to score(
            "How well does the frame contain the main subject?",
            "Broken: most of the subject is outside the frame",
            "Poor: the face, head or another key part is sliced off by an edge",
            "Weak: subject is tiny in the frame or awkwardly tight",
            "Fine: subject is all there but placement is ordinary",
            "Good: subject fits the frame well",
            "Excellent: subject fills and fits the frame perfectly",
        ),
        "composition" to score(
            "How strong is the composition: balance, level horizon, use of space?",
            "Broken: chaotic with no clear subject",
            "Poor: strongly tilted, or subject jammed against an edge beside dead empty space",
            "Weak: slightly tilted or unbalanced",
            "Fine: ordinary snapshot composition",
            "Good: balanced and level",
            "Excellent: striking, professional composition",
        ),
        "focus" to score(
            "How sharp is the picture?",
            "Unusable: completely smeared or blurred",
            "Poor: obvious motion blur or missed focus on the subject",
            "Weak: slightly soft",
            "Fine: acceptably sharp",
            "Good: subject is sharp",
            "Excellent: crisp detail where it matters",
        ),
        "background" to score(
            "How well does the background support the subject?",
            "Broken: background overwhelms the subject",
            "Poor: messy or very distracting",
            "Weak: some distracting clutter",
            "Fine: ordinary, neutral background",
            "Good: clean",
            "Excellent: clean and adds to the picture",
        ),
        "tip" to mapOf(
            "type" to "choice",
            "instructions" to "The photographer can take only one action before pressing the shutter. " +
                "Which action would improve this picture the most?",
            "criteria" to TIPS.mapValues { it.value.whenToUse },
        ),
    )

    fun parse(response: String): Verdict? = runCatching {
        val answers = JsonParser.parseString(response).asJsonObject.getAsJsonObject("answers")
        if (answers.getAsJsonObject("photo").get("noul").asDouble < PHOTO_MIN) return Verdict(false, emptyMap(), "")

        // Six levels, 0..5, onto the app's 1..10 scale.
        val scores = Prompts.CATEGORIES.keys.associateWith { 1f + answers.getAsJsonObject(it).get("score").asFloat * 9f / 5f }
        // One ruined category ruins a photo, so the weakest score counts for more than its share.
        val overall = 0.6f * scores.values.average().toFloat() + 0.4f * scores.values.min()

        val ranked = answers.getAsJsonObject("tip").getAsJsonObject("probabilities").ranked()
        Verdict(
            photo = true,
            scores = scores.mapValues { it.value.roundToInt() },
            tip = TIPS[ranked.first { it != TAKE_IT }]?.advice.orEmpty(),
            overall = overall,
            nothingToFix = ranked.first() == TAKE_IT,
        )
    }.getOrNull()

    private fun JsonObject.ranked() = entrySet().sortedByDescending { it.value.asDouble }.map { it.key }
}
