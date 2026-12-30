package dev.shuttermate.llm

import android.util.Log
import dev.shuttermate.settings.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val TAG = "ShutterMate"

/**
 * Which AI does the judging. [intervalMs] is the fastest pace that stays inside the free per-minute limits
 * (Decision 2: 50K tokens, Flash-Lite: 15 requests); [imageSide] is the long side of the picture it gets.
 */
enum class Engine(val intervalMs: Long, val imageSide: Int) {
    DECISION(3_000, 1280),
    FLASH_LITE(4_500, 1280),
    LOCAL(3_000, 768),
}

/** One analyzed frame. The token and timing details are only known for some engines. */
data class CoachResult(
    val verdict: Verdict?,
    val raw: String,
    val totalMs: Long,
    val ttftSec: Double? = null,
    val prefillTokens: Int? = null,
    val decodeTps: Double? = null,
)

/** Single entry point for the service and the test screen, whichever engine is selected. */
class Coach(private val settings: Settings, private val cacheDir: String) {
    val engine: Engine = settings.engine
    private val gemini = GeminiClient(settings.geminiKey)

    /** Loads the on-device model if that's the engine; Gemini only needs a key. */
    suspend fun prepare() {
        if (engine == Engine.LOCAL) {
            LlmEngine.load(
                LlmEngine.Options(
                    modelPath = settings.modelPath,
                    gpu = settings.useGpu,
                    visualTokenBudget = settings.visualTokenBudget,
                    speculative = settings.speculativeDecoding,
                    greatThreshold = settings.greatThreshold,
                ),
                cacheDir,
            )
        } else {
            require(settings.geminiKey.isNotBlank()) { "Add a Gemini API key first" }
        }
    }

    suspend fun analyze(jpeg: ByteArray, history: List<Verdict>): CoachResult {
        if (engine == Engine.LOCAL) return LlmEngine.analyze(jpeg, history)
        return withContext(Dispatchers.IO) {
            val t0 = System.nanoTime()
            // Decision 2 judges each frame on its own and can't repeat itself, so it doesn't take history.
            val (verdict, raw) =
                if (engine == Engine.DECISION) gemini.decide(jpeg)
                else gemini.generate(jpeg, history, settings.greatThreshold)
            val ms = (System.nanoTime() - t0) / 1_000_000
            Log.i(TAG, "$engine ${ms}ms verdict=$verdict")
            CoachResult(verdict, raw, ms)
        }
    }
}
