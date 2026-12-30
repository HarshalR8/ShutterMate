package dev.shuttermate.coach

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Rect
import android.media.projection.MediaProjectionManager
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import dev.shuttermate.MainActivity
import dev.shuttermate.R
import dev.shuttermate.capture.Frames
import dev.shuttermate.capture.ScreenGrabber
import dev.shuttermate.llm.Coach
import dev.shuttermate.llm.GeminiException
import dev.shuttermate.llm.LlmEngine
import dev.shuttermate.llm.Verdict
import dev.shuttermate.overlay.OverlayPill
import dev.shuttermate.overlay.PillState
import dev.shuttermate.overlay.Tone
import dev.shuttermate.settings.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "ShutterMate"

/**
 * Foreground service with one simple loop: grab the screen, send it to the model with the last few
 * replies, show the result in the pill. Every few seconds (set by the engine), or straight away if the reply took longer.
 */
class CoachService : LifecycleService() {

    companion object {
        private const val ACTION_START = "dev.shuttermate.START"
        private const val ACTION_TOGGLE = "dev.shuttermate.TOGGLE"
        private const val ACTION_STOP = "dev.shuttermate.STOP"
        private const val EXTRA_CODE = "code"
        private const val EXTRA_DATA = "data"
        private const val CHANNEL = "coach"
        private const val NOTIFICATION_ID = 1
        private const val HISTORY = 3

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running

        fun start(context: Context, resultCode: Int, data: Intent) {
            context.startForegroundService(
                Intent(context, CoachService::class.java)
                    .setAction(ACTION_START)
                    .putExtra(EXTRA_CODE, resultCode)
                    .putExtra(EXTRA_DATA, data)
            )
        }

        fun stop(context: Context) {
            context.startService(Intent(context, CoachService::class.java).setAction(ACTION_STOP))
        }
    }

    private lateinit var settings: Settings
    private lateinit var coach: Coach
    private var grabber: ScreenGrabber? = null
    private var pill: OverlayPill? = null
    private val history = ArrayDeque<Verdict>()
    /** Long-press on the pill: skip the rest of the wait. */
    private val wake = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var paused = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_START -> begin(intent)
            ACTION_TOGGLE -> togglePause()
            ACTION_STOP -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun begin(intent: Intent) {
        if (grabber != null) return
        settings = Settings(this)
        coach = Coach(settings, cacheDir.path)
        createChannel()
        startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)

        val code = intent.getIntExtra(EXTRA_CODE, 0)
        val data = intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        val projection = data?.let { getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, it) }
        if (projection == null) {
            Log.e(TAG, "No media projection")
            stopSelf()
            return
        }

        pill = OverlayPill(this, settings, onTap = ::togglePause, onLongPress = { wake.trySend(Unit) }).apply {
            show()
            update(PillState("Starting…", busy = true))
        }
        _running.value = true

        grabber = ScreenGrabber(this, projection, onStopped = {
            Log.i(TAG, "Screen capture ended by the system")
            lifecycleScope.launch { stopSelf() }
        }).also { it.start() }

        lifecycleScope.launch {
            try {
                coach.prepare()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.e(TAG, "Start failed", t)
                pill?.update(PillState(t.message ?: t.javaClass.simpleName, Tone.BAD))
                return@launch
            }
            pill?.update(PillState("Watching…"))
            coachLoop()
        }
    }

    private suspend fun coachLoop() {
        while (true) {
            val started = SystemClock.elapsedRealtime()
            val pace = if (paused) coach.engine.intervalMs else analyzeOnce()
            val wait = pace - (SystemClock.elapsedRealtime() - started)
            if (wait > 0) withTimeoutOrNull(wait) { wake.receive() }
        }
    }

    /** Judges the current frame. Returns how long after its start the next one may begin. */
    private suspend fun analyzeOnce(): Long {
        val pace = coach.engine.intervalMs
        val g = grabber ?: return pace
        val maskRect = pill?.screenRect?.scaled(g.scale)
        val jpeg = withContext(Dispatchers.Default) {
            val frame = g.capture() ?: return@withContext null
            Frames.mask(frame, maskRect)
            Frames.jpeg(frame, coach.engine.imageSide).also { frame.recycle() }
        } ?: return pace

        pill?.setBusy(true)
        try {
            val result = coach.analyze(jpeg, history.toList())
            val v = result.verdict
            when {
                v == null -> Log.w(TAG, "Unparseable output: ${result.raw}")
                paused -> Unit
                !v.photo -> {
                    history.clear()
                    pill?.update(PillState("", collapsed = true))
                }
                else -> {
                    history.addLast(v)
                    while (history.size > HISTORY) history.removeFirst()
                    pill?.update(toPill(v))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: GeminiException) {
            Log.w(TAG, "Gemini: ${e.message}")
            if (!paused) pill?.update(PillState(e.message.orEmpty(), Tone.BAD))
            return maxOf(pace, e.retryMs)
        } catch (t: Throwable) {
            Log.e(TAG, "Analysis failed", t)
            pill?.update(PillState("Analysis error: ${t.message ?: t.javaClass.simpleName}", Tone.BAD))
        } finally {
            pill?.setBusy(false)
        }
        return pace
    }

    private fun toPill(v: Verdict): PillState {
        val score = "%.1f".format(v.overall)
        if (v.overall >= settings.greatThreshold) return PillState("Great shot! Take it 📸  $score", Tone.GOOD)
        if (v.isGood(settings.greatThreshold)) return PillState("Looks good, take it 📸  $score", Tone.GOOD)
        val tip = v.tip.ifBlank { v.weakest?.let { "Work on the $it" } ?: "Almost there" }
        return PillState("$score · $tip", if (v.overall < 5) Tone.BAD else Tone.MEH)
    }

    private fun togglePause() {
        paused = !paused
        history.clear()
        if (paused) {
            pill?.update(PillState("Paused · tap to resume"))
        } else {
            pill?.update(PillState("Watching…"))
            wake.trySend(Unit)
        }
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
    }

    override fun onDestroy() {
        grabber?.stop()
        grabber = null
        pill?.remove()
        pill = null
        _running.value = false
        // Free the model's memory once coaching stops; the test screen reloads on demand.
        CoroutineScope(Dispatchers.IO).launch { LlmEngine.close() }
        super.onDestroy()
    }

    private fun createChannel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Coaching", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun notification(): Notification {
        fun action(action: String, req: Int) = PendingIntent.getService(
            this, req, Intent(this, CoachService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE,
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("ShutterMate is coaching")
            .setContentText(if (paused) "Paused" else "Watching your viewfinder")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, if (paused) "Resume" else "Pause", action(ACTION_TOGGLE, 1)).build())
            .addAction(Notification.Action.Builder(null, "Stop", action(ACTION_STOP, 2)).build())
            .build()
    }

    private fun Rect.scaled(f: Float) =
        Rect((left * f).toInt(), (top * f).toInt(), (right * f).toInt(), (bottom * f).toInt())
}
