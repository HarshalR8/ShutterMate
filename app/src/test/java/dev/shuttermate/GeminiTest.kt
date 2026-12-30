package dev.shuttermate

import dev.shuttermate.llm.Decisions
import dev.shuttermate.llm.GeminiClient
import dev.shuttermate.llm.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class DecisionsTest {
    private fun reply(photo: Double, scores: List<Double>, tips: String) = """{"answers":{
        "photo":{"type":"noul","noul":$photo},
        "lighting":{"score":${scores[0]}},"framing":{"score":${scores[1]}},"composition":{"score":${scores[2]}},
        "focus":{"score":${scores[3]}},"background":{"score":${scores[4]}},
        "tip":{"type":"choice","choice":"x","probabilities":{$tips}}}}"""

    @Test fun mapsLevelsToTenAndPicksTheBestFix() {
        val v = Decisions.parse(reply(0.9, listOf(5.0, 0.0, 5.0, 5.0, 5.0), """"take_it":0.1,"pan_left":0.7,"level_phone":0.2"""))!!
        assertEquals(listOf(10, 1, 10, 10, 10), v.scores.values.toList())
        assertEquals("Point the phone a bit left", v.tip)
        assertFalse(v.nothingToFix)
        // The average alone would be 8.2; one ruined category has to pull it under the line.
        assertEquals(5.3f, v.overall, 0.05f)
        assertFalse(v.isGood(7))
    }

    @Test fun nothingToFixOnlyCountsNearTheLine() {
        val near = Decisions.parse(reply(0.9, List(5) { 3.1 }, """"take_it":0.6,"pan_left":0.4"""))!!
        assertTrue(near.overall < 7 && near.isGood(7))
        val bad = Decisions.parse(reply(0.9, List(5) { 1.0 }, """"take_it":0.6,"pan_left":0.4"""))!!
        assertFalse(bad.isGood(7))
        assertEquals("Point the phone a bit left", bad.tip)
    }

    @Test fun appScreensAreNotPhotos() {
        assertFalse(Decisions.parse(reply(0.02, List(5) { 4.0 }, """"take_it":1.0"""))!!.photo)
    }

    @Test fun garbageIsNull() = assertNull(Decisions.parse("""{"error":{}}"""))
}

class GeminiClientTest {
    @Test fun readsTextFromInteractionSteps() {
        val r = """{"steps":[{"type":"thought"},{"type":"model_output","content":[{"type":"text","text":"{\"a\":"},{"type":"text","text":"1}"}]}]}"""
        assertEquals("""{"a":1}""", GeminiClient.outputText(r))
    }

    @Test fun errorsSayWhatHappenedAndBackOff() {
        assertTrue(GeminiClient.error(429, "GenerateRequestsPerDayPerProject").retryMs > GeminiClient.error(429, "PerMinute").retryMs)
        assertTrue("key" in GeminiClient.error(400, "API key not valid").message!!)
        assertTrue("busy" in GeminiClient.error(503, "").message!!)
    }

    /** Hits the real API. Only runs with GEMINI_API_KEY and SHUTTERMATE_PHOTOS (a folder of .jpg) set. */
    @Test fun live() {
        val key = System.getenv("GEMINI_API_KEY").orEmpty()
        val dir = System.getenv("SHUTTERMATE_PHOTOS").orEmpty()
        assumeTrue(key.isNotBlank() && dir.isNotBlank())
        val client = GeminiClient(key)
        val photos = File(dir).listFiles { f -> f.extension == "jpg" }!!.sorted()
        fun show(tag: String, f: File, call: () -> Pair<Verdict?, String>) {
            val t = System.nanoTime()
            val (v, raw) = call()
            assertTrue("$tag ${f.name}: $raw", v != null)
            println("LIVE $tag ${f.nameWithoutExtension} ${(System.nanoTime() - t) / 1_000_000}ms photo=${v!!.photo} " +
                "${"%.1f".format(v.overall)} ${v.scores.values} good=${v.isGood(7)} take=${v.nothingToFix} | ${v.tip}")
        }
        val past = listOf(Verdict(true, mapOf("lighting" to 6, "framing" to 3), "Step back a little"))
        for (f in photos) show("decision", f) { client.decide(f.readBytes()) }
        for (f in photos.filter { it.nameWithoutExtension in setOf("vf_bad_facecut", "vf_bad_edgecut", "vf_p1011", "screen_app") }) {
            show("flash", f) { client.generate(f.readBytes(), past, 7) }
        }
    }
}
