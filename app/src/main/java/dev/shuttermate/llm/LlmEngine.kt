package dev.shuttermate.llm

import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.SpeculativeDecodingConfig
import com.google.ai.edge.litertlm.SpeculativeDecodingMode
import com.google.ai.edge.litertlm.ThinkingConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

private const val TAG = "ShutterMate"

/**
 * Process-wide LiteRT-LM engine. The activity's test screen and the coaching service share it,
 * so the model is only ever in memory once.
 */
object LlmEngine {
    data class Options(
        val modelPath: String,
        val gpu: Boolean,
        val visualTokenBudget: Int,
        val speculative: Boolean,
        val greatThreshold: Int,
    )

    private val mutex = Mutex()
    private var engine: Engine? = null
    private var loaded: Options? = null
    var lastLoadMs: Long = 0
        private set

    val isLoaded: Boolean get() = engine != null

    /** Loads (or reloads, if engine-level options changed) the model. Up to ~10 s. */
    @OptIn(ExperimentalApi::class)
    suspend fun load(options: Options, cacheDir: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = loaded
            if (engine != null && current != null && sameEngine(current, options)) {
                loaded = options
                return@withLock
            }
            engine?.close()
            engine = null
            loaded = null

            val file = File(options.modelPath)
            require(file.isFile) { "Model not found: ${options.modelPath}" }
            require(file.canRead()) { "Can't read model. Grant All files access." }

            ExperimentalFlags.enableBenchmark = true
            ExperimentalFlags.visualTokenBudget = options.visualTokenBudget.takeIf { it > 0 }

            val backend = if (options.gpu) Backend.GPU() else Backend.CPU()
            val config = EngineConfig(
                modelPath = options.modelPath,
                backend = backend,
                visionBackend = if (options.gpu) Backend.GPU() else Backend.CPU(),
                maxNumImages = 1,
                cacheDir = cacheDir,
                speculativeDecodingConfig = SpeculativeDecodingConfig(
                    if (options.speculative && options.gpu) SpeculativeDecodingMode.ON else SpeculativeDecodingMode.OFF
                ),
            )
            val t0 = SystemClock.elapsedRealtime()
            val e = Engine(config)
            e.initialize()
            engine = e
            loaded = options
            // The vision encoder initialises on first use (~6 s on an SD888); pay that here, not on the first tip.
            runCatching { analyzeLocked(warmupJpeg(), emptyList()) }
            lastLoadMs = SystemClock.elapsedRealtime() - t0
            Log.i(TAG, "Engine loaded + warmed up in ${lastLoadMs}ms ($options)")
        }
    }

    /** One fresh conversation per frame: system prompt + image + scene history text. */
    suspend fun analyze(jpeg: ByteArray, history: List<Verdict>): CoachResult =
        withContext(Dispatchers.IO) { mutex.withLock { analyzeLocked(jpeg, history) } }

    @OptIn(ExperimentalApi::class)
    private fun analyzeLocked(jpeg: ByteArray, history: List<Verdict>): CoachResult {
        val e = checkNotNull(engine) { "Model not loaded" }
        val o = checkNotNull(loaded)
        val t0 = SystemClock.elapsedRealtime()
        val config = ConversationConfig(
            systemInstruction = Contents.of(Prompts.system(o.greatThreshold)),
            samplerConfig = SamplerConfig(topK = 10, topP = 0.9, temperature = 0.2, seed = 0),
            maxOutputToken = 100,
            thinkingConfig = ThinkingConfig(enableThinking = false),
        )
        e.createConversation(config).use { conv ->
            val reply = conv.sendMessage(
                Contents.of(
                    Content.ImageBytes(jpeg),
                    Content.Text(Prompts.user(history)),
                ),
            )
            val raw = reply.text()
            val bench = runCatching { conv.getBenchmarkInfo() }.getOrNull()
            val parsed = VerdictParser.parse(raw)
            val result = CoachResult(
                verdict = parsed,
                raw = raw,
                totalMs = SystemClock.elapsedRealtime() - t0,
                ttftSec = bench?.timeToFirstTokenInSecond,
                prefillTokens = bench?.lastPrefillTokenCount,
                decodeTps = bench?.lastDecodeTokensPerSecond,
            )
            Log.i(TAG, "analyze ${result.totalMs}ms ttft=${result.ttftSec} prefill=${result.prefillTokens} " +
                "decode=${result.decodeTps}tok/s raw=${raw.replace('\n', ' ')}")
            return result
        }
    }

    suspend fun close() = mutex.withLock {
        engine?.close()
        engine = null
        loaded = null
    }

    private fun warmupJpeg(): ByteArray {
        val b = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GRAY) }
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 80, it); b.recycle() }.toByteArray()
    }

    private fun sameEngine(a: Options, b: Options) =
        a.modelPath == b.modelPath && a.gpu == b.gpu &&
            a.visualTokenBudget == b.visualTokenBudget && a.speculative == b.speculative

    private fun Message.text(): String =
        contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
}
