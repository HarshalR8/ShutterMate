package dev.shuttermate

import dev.shuttermate.llm.Prompts
import dev.shuttermate.llm.Verdict
import dev.shuttermate.llm.VerdictParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VerdictParserTest {
    @Test fun parsesScoresAndAverages() {
        val v = VerdictParser.parse(
            """{"photo":true,"lighting":6,"framing":4,"composition":7,"focus":9,"background":5,"tip":"Step back to fit their feet."}"""
        )!!
        assertEquals(6.2f, v.overall, 0.001f)
        assertEquals("framing", v.weakest)
        assertEquals("Step back to fit their feet", v.tip)
    }

    @Test fun toleratesMarkdownAndClamps() {
        val v = VerdictParser.parse("```json\n{\"photo\":true,\"lighting\":14,\"framing\":0.0,\"tip\":\"\"}\n```")!!
        assertEquals(mapOf("lighting" to 10, "framing" to 1), v.scores)
    }

    @Test fun notAPhotoNeedsNoScores() {
        assertFalse(VerdictParser.parse("""{"photo":false,"tip":""}""")!!.photo)
    }

    @Test fun garbageIsNull() {
        assertNull(VerdictParser.parse("Looks nice"))
        assertNull(VerdictParser.parse("""{"photo":true,"tip":"x"}"""))
    }
}

class PromptsTest {
    @Test fun firstTurnHasNoHistory() {
        assertEquals("Score this picture.", Prompts.user(emptyList()))
    }

    @Test fun historyListsPastRepliesOldestFirst() {
        val a = Verdict(true, mapOf("lighting" to 4, "framing" to 6), "Turn toward the window")
        val b = Verdict(true, mapOf("lighting" to 6, "framing" to 6), "Step back a little")
        val text = Prompts.user(listOf(a, b))
        assertTrue(text.indexOf("Turn toward the window") < text.indexOf("Step back a little"))
        assertTrue(text.contains("5.0/10 (lighting 4, framing 6)"))
    }

    @Test fun systemPromptUsesThreshold() {
        assertTrue(Prompts.system(7).contains("7 = a good photo worth taking"))
    }
}
