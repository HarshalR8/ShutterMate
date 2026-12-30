package dev.shuttermate.settings

import android.content.Context
import androidx.core.content.edit
import dev.shuttermate.llm.Engine

/** Thin SharedPreferences wrapper. Coaching reads these when it starts. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("shuttermate", Context.MODE_PRIVATE)

    var engine: Engine
        get() = Engine.entries.firstOrNull { it.name == prefs.getString("engine", null) } ?: Engine.DECISION
        set(v) = prefs.edit { putString("engine", v.name) }

    /** The user's own Gemini key. Stays in app-private storage, and the app opts out of backups. */
    var geminiKey: String
        get() = prefs.getString("geminiKey", "")!!
        set(v) = prefs.edit { putString("geminiKey", v.trim()) }

    var modelPath: String
        get() = prefs.getString("modelPath", DEFAULT_MODEL_PATH)!!
        set(v) = prefs.edit { putString("modelPath", v) }

    var useGpu: Boolean
        get() = prefs.getBoolean("useGpu", true)
        set(v) = prefs.edit { putBoolean("useGpu", v) }

    /** Image tokens per frame (Gemma 4 E2B accepts at most 280). Lower is faster but sees less. */
    var visualTokenBudget: Int
        get() = prefs.getInt("visualTokenBudget", 280).takeIf { it in BUDGETS } ?: 280
        set(v) = prefs.edit { putInt("visualTokenBudget", v) }

    var speculativeDecoding: Boolean
        get() = prefs.getBoolean("speculativeDecoding", true)
        set(v) = prefs.edit { putBoolean("speculativeDecoding", v) }

    var greatThreshold: Int
        get() = prefs.getInt("greatThreshold", 7)
        set(v) = prefs.edit { putInt("greatThreshold", v) }

    var pillAtTop: Boolean
        get() = prefs.getBoolean("pillAtTop", true)
        set(v) = prefs.edit { putBoolean("pillAtTop", v) }

    /** Distance of the pill from its edge in px; -1 = default. */
    var pillOffset: Int
        get() = prefs.getInt("pillOffset", -1)
        set(v) = prefs.edit { putInt("pillOffset", v) }

    companion object {
        val BUDGETS = listOf(70, 140, 280)
        const val DEFAULT_MODEL_PATH = "/storage/emulated/0/Download/gemma-4-E2B-it.litertlm"
    }
}
