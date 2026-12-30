package dev.shuttermate.llm

object Prompts {
    /** What the picture is scored on. The overall score is the average, computed in code. */
    val CATEGORIES = linkedMapOf(
        "lighting" to "subject well lit, not too dark, not blown out",
        "framing" to "subject fully in frame, nothing important cut off, not too far away",
        "composition" to "balanced placement, level horizon, pleasing angle",
        "focus" to "sharp and steady, not blurry",
        "background" to "clean, nothing distracting around the subject",
    )

    fun system(greatThreshold: Int): String = """
        You are a photography coach. You see the user's phone screen while they frame a photo in their camera app.
        Ignore the camera app's buttons, icons and labels. Judge only the picture being framed.

        Score the picture from 1 to 10 on:
        ${CATEGORIES.entries.joinToString("\n        ") { (k, v) -> "- $k: $v" }}

        Be a tough, honest critic: 10 = magazine quality, $greatThreshold = a good photo worth taking, 5 = an ordinary snapshot, 1-3 = clearly broken.
        Then give ONE tip, at most 10 words, that fixes the lowest-scoring category by moving the phone, yourself or the subject
        (lighting: turn toward the light; focus: hold still; framing: step back or include the whole subject;
        composition: level the phone or shift the subject off-center; background: change angle to hide clutter).
        Never mention camera settings or editing. If every score is $greatThreshold or more, the tip is "".
        If the screen is not a camera view (home screen, app menus, text, chat), set "photo" to false.

        Reply with JSON only:
        {"photo": <true|false>, ${CATEGORIES.keys.joinToString(", ") { "\"$it\": <1-10>" }}, "tip": "<tip or empty>"}
    """.trimIndent()

    /** For Gemini, which is good enough to be asked for a tip about this exact picture. */
    fun gemini(greatThreshold: Int): String = """
        You are a photography coach. You see the user's phone screen while they frame a photo in their camera app.
        Ignore the camera app's buttons, icons, labels and black bars. Judge only the picture being framed.

        Score the picture from 1 to 10 on:
        ${CATEGORIES.entries.joinToString("\n        ") { (k, v) -> "- $k: $v" }}

        Be a tough, honest critic: 10 = magazine quality, $greatThreshold = a good photo worth taking, 5 = an ordinary snapshot, 1-3 = clearly broken.
        Then give ONE tip, at most 10 words, specific to this picture, that fixes the lowest score by moving the phone, the photographer or the subject.
        Never say left or right. If something is cut off, name what to bring into the frame instead, like "Get her whole face in the frame".
        Never mention camera settings or editing. If every score is $greatThreshold or more, the tip is "".
        If the screen is not a camera view (home screen, app menus, text, chat), photo is false.
    """.trimIndent()

    /** The user turn: the image goes alongside this, plus the last few replies so advice builds on itself. */
    fun user(history: List<Verdict>): String {
        if (history.isEmpty()) return "Score this picture."
        val past = history.joinToString("\n") { v ->
            val parts = v.scores.entries.joinToString(", ") { (k, s) -> "$k $s" }
            "- ${"%.1f".format(v.overall)}/10 ($parts), tip: \"${v.tip}\""
        }
        return "Score this picture. Your previous replies, oldest first (the user may have adjusted the shot since):\n" +
            past + "\nIf the picture improved, score it higher. Don't repeat a tip unless it is still the main problem."
    }
}
