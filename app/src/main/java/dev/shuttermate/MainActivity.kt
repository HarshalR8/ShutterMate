package dev.shuttermate

import android.Manifest
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import dev.shuttermate.capture.Frames
import dev.shuttermate.coach.CoachService
import dev.shuttermate.llm.Coach
import dev.shuttermate.llm.CoachResult
import dev.shuttermate.llm.Engine
import dev.shuttermate.llm.LlmEngine
import dev.shuttermate.model.ModelStore
import dev.shuttermate.settings.Settings
import dev.shuttermate.ui.OledBlue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

private const val TAG = "ShutterMate"

class MainActivity : ComponentActivity() {
    private lateinit var settings: Settings

    /** Bumped on resume so permission rows re-check after returning from system settings. */
    private var resumeTick by mutableIntStateOf(0)
    private var test by mutableStateOf<TestState>(TestState.Idle)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        setContent {
            MaterialTheme(colorScheme = OledBlue) {
                Surface(Modifier.fillMaxSize()) { Screen() }
            }
        }
        handleTestIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleTestIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        resumeTick++
    }

    /** Debug builds only. adb hook: `am start -n dev.shuttermate/.MainActivity --es testImage /sdcard/x.jpg` logs a verdict. */
    private fun handleTestIntent(intent: Intent?) {
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        val path = intent?.getStringExtra("testImage") ?: return
        intent.removeExtra("testImage")
        // Optional tuning knobs: --es engine DECISION|FLASH_LITE|LOCAL --ei budget 70 --ez gpu true
        intent.getStringExtra("engine")?.let { name -> Engine.entries.firstOrNull { it.name == name }?.let { settings.engine = it } }
        if (intent.hasExtra("budget")) settings.visualTokenBudget = intent.getIntExtra("budget", 140)
        if (intent.hasExtra("gpu")) settings.useGpu = intent.getBooleanExtra("gpu", true)
        runTest(File(path).name) { decode(ImageDecoder.createSource(File(path))) }
    }

    private fun runTest(label: String = "picked", load: () -> Bitmap) {
        lifecycleScope.launch {
            try {
                test = TestState.Running("Decoding image…", null)
                val coach = Coach(settings, cacheDir.path)
                val local = coach.engine == Engine.LOCAL
                val (bitmap, jpeg) = withContext(Dispatchers.Default) {
                    val b = load()
                    b to Frames.jpeg(b, coach.engine.imageSide)
                }
                if (local && !LlmEngine.isLoaded) test = TestState.Running("Loading model…", bitmap)
                coach.prepare()
                test = TestState.Running("Analyzing…", bitmap)
                val r = coach.analyze(jpeg, emptyList())
                val loadMs = if (local) LlmEngine.lastLoadMs else 0
                Log.i(TAG, "TEST [$label] ${coach.engine} verdict=${r.verdict} total=${r.totalMs}ms ttft=${r.ttftSec} prefill=${r.prefillTokens} decode=${r.decodeTps} load=${loadMs}ms")
                test = TestState.Done(bitmap, r, loadMs)
            } catch (t: Throwable) {
                Log.e(TAG, "TEST failed", t)
                test = TestState.Failed(t.message ?: t.javaClass.simpleName)
            }
        }
    }

    private fun decode(source: ImageDecoder.Source): Bitmap =
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val longSide = maxOf(info.size.width, info.size.height)
            if (longSide > 1600) decoder.setTargetSampleSize(longSide / 1600)
        }

    @Composable
    private fun Screen() {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val running by CoachService.running.collectAsState()
        @Suppress("UNUSED_EXPRESSION") resumeTick // recompose on resume

        val hasFiles = ModelStore.hasAllFilesAccess()
        val hasOverlay = AndroidSettings.canDrawOverlays(context)
        var modelPath by remember { mutableStateOf(settings.modelPath) }
        var engine by remember { mutableStateOf(settings.engine) }
        var key by remember { mutableStateOf(settings.geminiKey) }
        val local = engine == Engine.LOCAL
        val ready = if (local) hasFiles && File(modelPath).canRead() else key.isNotBlank()

        val projectionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            val data = res.data
            if (res.resultCode == RESULT_OK && data != null) CoachService.start(context, res.resultCode, data)
        }
        val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
        LaunchedEffect(Unit) {
            if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        val pickModel = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri ?: return@rememberLauncherForActivityResult
            ModelStore.pathFromUri(uri)?.let { modelPath = it; settings.modelPath = it }
        }
        val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
            uri ?: return@rememberLauncherForActivityResult
            runTest { decode(ImageDecoder.createSource(contentResolver, uri)) }
        }

        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("ShutterMate", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
            Text(
                "Your live photo coach. Open your camera and tips appear in a pill.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (running) {
                Button(onClick = { CoachService.stop(context) }, Modifier.fillMaxWidth()) { Text("Stop coaching") }
            } else {
                Button(
                    onClick = {
                        val mpm = context.getSystemService(MediaProjectionManager::class.java)
                        projectionLauncher.launch(mpm.createScreenCaptureIntent())
                    },
                    enabled = ready && hasOverlay,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Start coaching") }
                Text(
                    if (local) "Tip: in the capture prompt choose “A single app” and pick your camera app."
                    else "In the capture prompt choose “A single app” and pick your camera app. Everything captured is sent to Google.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Section("AI") {
                Choice(listOf("Gemini", "On-device (WIP)"), if (local) 1 else 0) {
                    engine = if (it == 1) Engine.LOCAL else if (local) Engine.DECISION else engine
                    settings.engine = engine
                }
                if (local) {
                    Note("Work in progress. Private and works offline, but slow, runs hot, and its scores and tips are much weaker than Gemini's.")
                } else {
                    var showKey by remember { mutableStateOf(false) }
                    OutlinedTextField(
                        value = key,
                        onValueChange = { key = it.trim(); settings.geminiKey = key },
                        label = { Text("Gemini API key") },
                        singleLine = true,
                        visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        trailingIcon = { TextButton(onClick = { showKey = !showKey }) { Text(if (showKey) "Hide" else "Show") } },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(onClick = { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/api-keys"))) }) {
                        Text("Get a free key")
                    }
                    Label("Gemini model")
                    Choice(listOf("Decision 2", "Flash-Lite"), if (engine == Engine.FLASH_LITE) 1 else 0) {
                        engine = if (it == 1) Engine.FLASH_LITE else Engine.DECISION
                        settings.engine = engine
                    }
                    Note(
                        if (engine == Engine.FLASH_LITE) "Writes a tip about your exact shot. Checks every 4.5 s; free keys get about 500 checks a day (roughly 35 minutes)."
                        else "Recommended. Fastest, and picks the best fix from a set list. Checks every 3 s; free keys get about 10,000 checks a day (roughly 8 hours)."
                    )
                    Note("With a free key, Google may use your pictures to improve its products, and people may review them. Paid keys aren't used that way.")
                }
                if (running) Note("Restart coaching to apply changes.")
            }

            Section("Permissions") {
                if (local) PermissionRow("All files access (read the model in place)", hasFiles) {
                    startActivity(Intent(AndroidSettings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
                }
                PermissionRow("Display over other apps (the pill)", hasOverlay) {
                    startActivity(Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                }
            }

            if (local) Section("Model") {
                val found = remember(hasFiles, resumeTick) { if (hasFiles) ModelStore.scan() else emptyList() }
                if (found.isEmpty()) {
                    Text(
                        if (hasFiles) "No .litertlm files in Documents, Download or Models." else "Grant All files access to find models.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                found.forEach { f ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(selected = f.absolutePath == modelPath) {
                                modelPath = f.absolutePath
                                settings.modelPath = f.absolutePath
                            },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = f.absolutePath == modelPath, onClick = null)
                        Column(Modifier.padding(start = 8.dp)) {
                            Text(f.name, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "${f.parentFile?.name} · ${"%.2f".format(f.length() / 1e9)} GB",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = modelPath,
                    onValueChange = { modelPath = it; settings.modelPath = it },
                    label = { Text("Model path") },
                    singleLine = true,
                    isError = hasFiles && !File(modelPath).canRead(),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(onClick = { pickModel.launch(arrayOf("*/*")) }) { Text("Browse…") }
            }

            if (local) Section("Engine") {
                var gpu by remember { mutableStateOf(settings.useGpu) }
                Label("Backend")
                Choice(listOf("GPU", "CPU"), if (gpu) 0 else 1) { gpu = it == 0; settings.useGpu = gpu }

                var budget by remember { mutableIntStateOf(settings.visualTokenBudget) }
                val budgets = Settings.BUDGETS
                Label("Image detail (fewer tokens = faster)")
                Choice(listOf("Low", "Medium", "High"), budgets.indexOf(budget).coerceAtLeast(0)) {
                    budget = budgets[it]; settings.visualTokenBudget = budget
                }
                var spec by remember { mutableStateOf(settings.speculativeDecoding) }
                SwitchRow("Speculative decoding (GPU)", spec) { spec = it; settings.speculativeDecoding = it }
            }

            Section("Coaching") {
                var great by remember { mutableIntStateOf(settings.greatThreshold) }
                Label("“Great shot” at $great/10 or better")
                Slider(
                    value = great.toFloat(), onValueChange = { great = it.roundToInt(); settings.greatThreshold = great },
                    valueRange = 5f..9f, steps = 3,
                )
                var top by remember { mutableStateOf(settings.pillAtTop) }
                Label("Pill position (you can also drag it)")
                Choice(listOf("Top", "Bottom"), if (top) 0 else 1) {
                    top = it == 0
                    settings.pillAtTop = top
                    settings.pillOffset = -1
                }
                if (running) Text("Restart coaching to apply changes.", style = MaterialTheme.typography.bodySmall)
            }

            Section("Test with a photo") {
                FilledTonalButton(
                    onClick = { pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    enabled = ready && test !is TestState.Running,
                ) { Text("Pick a photo") }
                TestResult(test)
            }
            Spacer(Modifier.heightIn(min = 24.dp))
        }
    }

    @Composable
    private fun TestResult(state: TestState) {
        when (state) {
            TestState.Idle -> Text(
                "Runs the selected AI on one photo, and shows its scores and timing.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            is TestState.Running -> {
                state.bitmap?.let { Preview(it) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(state.label)
                }
            }
            is TestState.Failed -> Text("Failed: ${state.message}", color = MaterialTheme.colorScheme.error)
            is TestState.Done -> {
                Preview(state.bitmap)
                val v = state.result.verdict
                if (v == null) {
                    Text("Couldn't parse the model output.", color = MaterialTheme.colorScheme.error)
                } else {
                    if (!v.photo) {
                        Text("Not a camera view", style = MaterialTheme.typography.titleMedium)
                    } else {
                        val great = v.isGood(settings.greatThreshold)
                        Text(
                            "${"%.1f".format(v.overall)}/10" + if (great) " · Take it!" else "",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            v.scores.entries.joinToString(" · ") { (k, s) -> "$k $s" },
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (!great && v.tip.isNotBlank()) Text("Tip: ${v.tip}")
                    }
                }
                val r = state.result
                Text(
                    buildString {
                        append("total ${r.totalMs} ms")
                        r.ttftSec?.let { append(" · first token ${"%.2f".format(it)} s") }
                        r.prefillTokens?.let { append(" · prefill $it tok") }
                        r.decodeTps?.let { append(" · ${"%.1f".format(it)} tok/s") }
                        if (state.loadMs > 0) append(" · model load ${state.loadMs} ms")
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(r.raw, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            }
        }
    }

    @Composable
    private fun Preview(bitmap: Bitmap) {
        val img = remember(bitmap) { bitmap.asImageBitmap() }
        Image(
            img, contentDescription = null, contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp).clip(RoundedCornerShape(12.dp)),
        )
    }
}

private sealed interface TestState {
    data object Idle : TestState
    data class Running(val label: String, val bitmap: Bitmap?) : TestState
    data class Done(val bitmap: Bitmap, val result: CoachResult, val loadMs: Long) : TestState
    data class Failed(val message: String) : TestState
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
private fun Label(text: String) = Text(text, style = MaterialTheme.typography.labelLarge)

@Composable
private fun Note(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun PermissionRow(label: String, granted: Boolean, onGrant: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        if (granted) Text("✓ Granted", color = MaterialTheme.colorScheme.primary)
        else OutlinedButton(onClick = onGrant) { Text("Grant") }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun Choice(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { i, label ->
            SegmentedButton(
                selected = i == selected,
                onClick = { onSelect(i) },
                shape = SegmentedButtonDefaults.itemShape(i, options.size),
            ) { Text(label) }
        }
    }
}
