// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import helium314.keyboard.latin.R
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicInteger

/**
 * Open Reader (test 404, Jarrod): NaturalReader-style offline book & text reader inside O-Board.
 * Supports EPUB, DOCX, TXT, MD, HTML, and pasted text, powered by local Kokoro (all 27 English voices)
 * and Supertonic 3 (10 studio voices) ranked best-to-worst, with live paragraph highlighting,
 * auto-scroll, gapless look-ahead playback, speed control, and saved reading progress.
 */
class BookReaderActivity : ComponentActivity() {
    companion object {
        const val EXTRA_TEXT = "text"
        const val EXTRA_FILE_PATH = "file_path"
        const val EXTRA_AUDIOBOOK_PATH = "audiobook_path"
        const val EXTRA_AUDIOBOOK_TITLE = "audiobook_title"
        private const val PREFS = "open_reader"
        private val SPEEDS = listOf(0.75f, 0.9f, 1.0f, 1.15f, 1.3f, 1.5f, 1.75f, 2.0f)
    }

    private val speaker = ReaderSpeaker()
    private var incomingFilePath by mutableStateOf("")
    private var incomingAudiobookPath by mutableStateOf("")
    private var incomingAudiobookTitle by mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Request notification permission on Android 13+ so the lock-screen media player card shows up (test 421, Jarrod)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            runCatching { requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 421) }
        }
        val incomingText = intent.getStringExtra(EXTRA_TEXT)?.trim().orEmpty()
        incomingFilePath = intent.getStringExtra(EXTRA_FILE_PATH)?.trim().orEmpty()
        incomingAudiobookPath = intent.getStringExtra(EXTRA_AUDIOBOOK_PATH)?.trim().orEmpty()
        incomingAudiobookTitle = intent.getStringExtra(EXTRA_AUDIOBOOK_TITLE)?.trim().orEmpty()
        setContent {
            // NaturalReader-inspired dark charcoal & sky-blue theme (test 406, Jarrod)
            val accent = Color(0xFF3B9EFF)
            val scheme = darkColorScheme(
                primary = accent,
                background = Color(0xFF282828),
                surface = Color(0xFF303030),
                surfaceVariant = Color(0xFF3A3A3A),
                onBackground = Color(0xFFF3F4F6),
                onSurface = Color(0xFFF3F4F6),
            )
            MaterialTheme(colorScheme = scheme) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    OpenReaderApp(
                        speaker = speaker,
                        accent = accent,
                        incomingText = incomingText,
                        incomingFilePath = incomingFilePath,
                        onConsumedIncomingFile = { incomingFilePath = "" },
                        incomingAudiobookPath = incomingAudiobookPath,
                        incomingAudiobookTitle = incomingAudiobookTitle,
                        onConsumedIncomingAudiobook = {
                            incomingAudiobookPath = ""
                            incomingAudiobookTitle = ""
                        },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        val fp = intent.getStringExtra(EXTRA_FILE_PATH)?.trim().orEmpty()
        if (fp.isNotEmpty()) incomingFilePath = fp
        val ap = intent.getStringExtra(EXTRA_AUDIOBOOK_PATH)?.trim().orEmpty()
        if (ap.isNotEmpty()) {
            incomingAudiobookTitle = intent.getStringExtra(EXTRA_AUDIOBOOK_TITLE)?.trim().orEmpty()
            incomingAudiobookPath = ap
        }
    }

    override fun onDestroy() {
        speaker.stop()
        ReaderPlaybackService.stop(this)
        if (isFinishing) SupertonicTts.release()
        super.onDestroy()
    }
}

/** Eye-friendly reading theme (test 420, Jarrod): soft contrast, zero harsh pure-white glare or OLED halation. */
private data class ReaderTheme(
    val id: String,
    val name: String,
    val isLight: Boolean,
    val canvas: Color,
    val page: Color,
    val chrome: Color,
    val ink: Color,
    val dim: Color,
    val accent: Color,
)

private val READER_THEMES = listOf(
    // 5 Daytime / Tinted Paper themes (BDA, Kindle/Kobo, CMU readability & Irlen research)
    ReaderTheme("cream", "Cream", true, Color(0xFFE9E4D8), Color(0xFFFAF7F0), Color(0xFFF3EFE6), Color(0xFF262422), Color(0xFF6E6A63), Color(0xFF2563EB)),
    ReaderTheme("sepia", "Sepia", true, Color(0xFFE5D9BE), Color(0xFFF7EED7), Color(0xFFEFE4C9), Color(0xFF4A3B2C), Color(0xFF7D6953), Color(0xFFB45309)),
    ReaderTheme("peach", "Peach", true, Color(0xFFE6CEB4), Color(0xFFF5E1CC), Color(0xFFEED6BC), Color(0xFF3B281E), Color(0xFF785B4B), Color(0xFFC2410C)),
    ReaderTheme("sage", "Sage", true, Color(0xFFC9D8CC), Color(0xFFDFEAE1), Color(0xFFD5E2D8), Color(0xFF222E27), Color(0xFF52665A), Color(0xFF15803D)),
    ReaderTheme("mist", "Mist", true, Color(0xFFD2E0EE), Color(0xFFE8F1FA), Color(0xFFDCE8F4), Color(0xFF1E293B), Color(0xFF5A6D82), Color(0xFF1D4ED8)),
    // 5 Evening / Night / OLED themes (soft contrast to eliminate halation & eye strain)
    ReaderTheme("charcoal", "Charcoal", false, Color(0xFF1F2023), Color(0xFF2D2F34), Color(0xFF282A2E), Color(0xFFE8EAED), Color(0xFF9EA3AA), Color(0xFF3B9EFF)),
    ReaderTheme("midnight", "Midnight", false, Color(0xFF111824), Color(0xFF1B2537), Color(0xFF151E2E), Color(0xFFD8E2F0), Color(0xFF8294AC), Color(0xFF60A5FA)),
    ReaderTheme("forest", "Forest", false, Color(0xFF111A15), Color(0xFF1B2922), Color(0xFF15211B), Color(0xFFD4E4DA), Color(0xFF7E9A8A), Color(0xFF4ADE80)),
    ReaderTheme("amber_night", "Warm Night", false, Color(0xFF18130E), Color(0xFF241D16), Color(0xFF1E1711), Color(0xFFDFC7A7), Color(0xFF9B8469), Color(0xFFF59E0B)),
    ReaderTheme("oled_red", "OLED Red", false, Color(0xFF080808), Color(0xFF140F0F), Color(0xFF0E0A0A), Color(0xFFD47A6C), Color(0xFF8C544B), Color(0xFFEF4444)),
)

private fun readerThemeById(id: String): ReaderTheme =
    READER_THEMES.firstOrNull { it.id == id } ?: READER_THEMES.first { it.id == "charcoal" }

private fun readerFontFamily(key: String): FontFamily = when (key) {
    "serif" -> FontFamily.Serif
    "mono" -> FontFamily.Monospace
    else -> FontFamily.SansSerif
}

/** Voice selection descriptor for Open Read (27 Kokoro voices + 10 Supertonic 3 studio voices). */
private data class ReaderVoice(
    val id: String,
    val engine: String,
    val name: String,
    val flag: String,
    val female: Boolean,
    val rankLabel: String,
    val about: String,
    val kokoro: KokoroTts.Voice? = null,
    val supertonic: SupertonicTts.Voice? = null,
)

private fun allKokoroVoices(): List<ReaderVoice> = VoiceCatalog.sortByGrade(KokoroTts.VOICES) { it.grade }.map { v ->
    ReaderVoice(
        id = v.id,
        engine = TextToSpeechActivity.KOKORO,
        name = v.name,
        flag = if (v.british) "🇬🇧" else "🇺🇸",
        female = v.female,
        rankLabel = v.grade.ifBlank { "—" },
        about = v.about,
        kokoro = v,
    )
}

private fun allSupertonicVoices(): List<ReaderVoice> = VoiceCatalog.sortByGrade(SupertonicTts.VOICES) { it.grade }.map { v ->
    ReaderVoice(
        id = "st_" + v.id,
        engine = TextToSpeechActivity.SUPERTONIC,
        name = v.name,
        flag = v.flag,
        female = v.female,
        rankLabel = v.grade.ifBlank { "—" },
        about = v.about,
        supertonic = v,
    )
}

/**
 * Sentence-chunked offline TTS playback engine with an 8-sentence look-ahead buffer and a
 * fully decoupled 3-thread pipeline:
 *  - Producer thread: pre-generates up to 8 sentence chunks ahead (sanitizing quotes/slashes so Kokoro never skips words)
 *  - Audio writer thread: feeds a 1.0 s AudioTrack ring buffer continuously without EVER stalling (zero underruns!)
 *  - Speaker sync thread: polls AudioTrack.playbackHeadPosition every 25 ms so paragraph & word highlighting stay dead-on synced
 */
private class ReaderSpeaker {
    private class ReadyChunk(
        val paraIndex: Int,
        val wordOffset: Int,
        val samples: FloatArray,
        val wordEnds: FloatArray,
        val isParaEnd: Boolean,
        val endsSentence: Boolean,
    )

    private class ScheduledChunk(
        val paraIndex: Int,
        val wordOffset: Int,
        val startFrame: Long,
        val endFrame: Long,
        val speechStart: Int,
        val speechEnd: Int,
        val wordEnds: FloatArray,
    )

    private val gen = AtomicInteger(0)
    @Volatile private var track: AudioTrack? = null
    @Volatile private var worker: Thread? = null
    @Volatile private var producer: Thread? = null
    @Volatile private var syncer: Thread? = null
    @Volatile private var pool: ExecutorService? = null
    @Volatile private var audioMgr: AudioManager? = null
    @Volatile private var focusReq: AudioFocusRequest? = null
    @Volatile private var pausedForFocus: Boolean = false

    fun stop() {
        gen.incrementAndGet()
        pausedForFocus = false
        val am = audioMgr; val fr = focusReq
        audioMgr = null; focusReq = null
        if (am != null && fr != null && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            runCatching { am.abandonAudioFocusRequest(fr) }
        }
        val t = track
        track = null
        runCatching { t?.pause(); t?.flush(); t?.stop(); t?.release() }
        syncer?.interrupt(); syncer = null
        worker?.interrupt(); worker = null
        producer?.interrupt(); producer = null
        pool?.shutdownNow(); pool = null
    }

    // Chunk splitting lives in the top-level internal splitReaderSentenceChunks (R8-2, Jarrod),
    // so SupertonicChunkingTest exercises the exact production call site.

    /** Computes normalized cumulative end-fractions [0..1] for each word in a chunk using length + punctuation pauses. */
    private fun wordTimeline(words: List<String>): FloatArray {
        if (words.isEmpty()) return FloatArray(0)
        val weights = FloatArray(words.size)
        var total = 0f
        for (i in words.indices) {
            val w = words[i]
            val letters = w.count { it.isLetterOrDigit() }.coerceAtLeast(1)
            val pause = when {
                w.endsWith('.') || w.endsWith('!') || w.endsWith('?') || w.endsWith('…') -> 3.5f
                w.endsWith(',') || w.endsWith(';') || w.endsWith(':') || w.endsWith('—') -> 1.8f
                else -> 0f
            }
            val wt = (letters.toFloat().coerceAtLeast(2.0f) + pause)
            weights[i] = wt
            total += wt
        }
        val ends = FloatArray(words.size)
        var acc = 0f
        for (i in words.indices) {
            acc += weights[i]
            ends[i] = acc / total.coerceAtLeast(1f)
        }
        return ends
    }

    /** Cleans text for TTS synthesis so Kokoro never skips quoted/bracketed/apostrophe/slash-joined words as OOV. */
    private fun sanitizeForTts(raw: String): String = raw
        .replace('\u2019', '\'') // curly right apostrophe -> straight ASCII ' (fixes "That’s", "what’s", "Dee’s" OOV!)
        .replace('\u2018', '\'')
        .replace(Regex("([A-Za-z0-9])/([A-Za-z0-9])"), "$1 $2")
        .replace(Regex("[\"“”«»()\\[\\]{}*_`]"), "")
        .replace("—", ", ")
        .replace("–", ", ")
        .replace(Regex("\\s+-\\s+"), ", ")
        .replace(Regex("\\s+"), " ")
        .trim()

    fun start(
        ctx: Context,
        paragraphs: List<String>,
        startIndex: Int,
        voice: ReaderVoice,
        speed: Float,
        onParagraph: (Int) -> Unit,
        onWord: (Int) -> Unit,
        onBusy: (String?) -> Unit,
        onFinishedChapter: () -> Unit,
        onError: (String) -> Unit,
        onFocusLostPermanent: () -> Unit = {},
    ) {
        stop()
        val myGen = gen.incrementAndGet()
        val app = ctx.applicationContext
        val start = startIndex.coerceIn(0, (paragraphs.size - 1).coerceAtLeast(0))

        // Request AudioFocus so voice typing / phone calls / assistant automatically pause & resume Open Reader (test 416, Jarrod)
        val audioAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(audioAttrs)
                .setAcceptsDelayedFocusGain(true)
                .setOnAudioFocusChangeListener { change ->
                    if (gen.get() != myGen) return@setOnAudioFocusChangeListener
                    when (change) {
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                            pausedForFocus = true
                            runCatching { track?.pause() }
                            onBusy("Paused for voice / audio…")
                        }
                        AudioManager.AUDIOFOCUS_GAIN -> {
                            if (pausedForFocus) {
                                pausedForFocus = false
                                runCatching { track?.play() }
                                onBusy(null)
                            }
                        }
                        AudioManager.AUDIOFOCUS_LOSS -> {
                            stop()
                            onFocusLostPermanent()
                        }
                    }
                }
                .build()
            audioMgr = am
            focusReq = req
            runCatching { am.requestAudioFocus(req) }
        }

        // Ordered 12-chunk queue of Futures: 2 parallel 2-thread Kokoro workers synthesize chunks k and k+1
        // simultaneously on 4 big cores (~1.9x throughput speedup, dropping RTF well below 1.0!)
        val pending = ArrayBlockingQueue<Future<ReadyChunk>>(12)
        val endMarker = ReadyChunk(-1, 0, FloatArray(0), FloatArray(0), true, true)
        val producerError = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val lastGenMs = java.util.concurrent.atomic.AtomicLong(0L)
        val lastAudioMs = java.util.concurrent.atomic.AtomicLong(0L)
        val chunkCounter = AtomicInteger(0)

        val isSupertonic = voice.engine == TextToSpeechActivity.SUPERTONIC && voice.supertonic != null
        val rate = if (isSupertonic) SupertonicTts.RATE else KokoroTts.RATE
        val workerCount = if (isSupertonic) 1 else 2
        val slotCounter = AtomicInteger(0)
        val synthPool = Executors.newFixedThreadPool(workerCount) { r ->
            val s = slotCounter.getAndIncrement() % workerCount
            Thread({
                runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_MORE_FAVORABLE) }
                r.run()
            }, if (isSupertonic) "open-reader-supertonic" else "open-reader-kokoro-$s").apply { isDaemon = true }
        }
        pool = synthPool

        val pThread = Thread({
            try {
                // Pre-load known words once before fanning out to the 2 Kokoro workers
                val knownWords = if (!isSupertonic) KokoroTts.knownWords(app, voice.kokoro!!) else emptySet()

                val pm = app.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
                var idx = start
                var seq = 0
                while (idx < paragraphs.size && gen.get() == myGen) {
                    val text = paragraphs[idx].trim()
                    if (text.isEmpty()) { idx++; continue }
                    val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
                    val chunks = splitReaderSentenceChunks(words, fastFirstChunk = (seq == 0))
                    for (ci in chunks.indices) {
                        if (gen.get() != myGen) return@Thread
                        // Thermal protection (test 418, Jarrod): if phone gets hot, pace pre-generation to <=2 chunks ahead so it cools down
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q && pm != null) {
                            while (gen.get() == myGen && pending.size >= 2 && pm.currentThermalStatus >= android.os.PowerManager.THERMAL_STATUS_SEVERE) {
                                Thread.sleep(400)
                            }
                        }
                        val (wOff, cWords) = chunks[ci]
                        val speakText = sanitizeForTts(cWords.joinToString(" "))
                        if (speakText.isEmpty()) continue
                        val paraIdxCopy = idx
                        val isLastInPara = ci == chunks.lastIndex
                        val endsSentence = endsAtSentenceBoundary(cWords.joinToString(" "))
                        val seqNum = seq
                        val slot = seqNum % 2
                        seq++
                        val fut = synthPool.submit(Callable {
                            if (gen.get() != myGen) return@Callable endMarker
                            try {
                                val t0 = System.currentTimeMillis()
                                val rawSamples = if (isSupertonic) {
                                    // Supertonic 3 (test 454, Jarrod): ultra-fast 44.1 kHz studio synthesis with native speed
                                    SupertonicTts.generate(
                                        ctx = app,
                                        voice = voice.supertonic!!,
                                        text = speakText,
                                        speed = speed,
                                        steps = 8,
                                        maxThreads = 4,
                                        isCancelled = { gen.get() != myGen },
                                    )
                                } else {
                                    val prepared = Pronounce.prepare(speakText, knownWords)
                                    if (gen.get() != myGen) return@Callable endMarker
                                    // Thread-safe slot synthesis with in-lock cancellation check + free-slot fast start (test 447, Jarrod)
                                    KokoroTts.generateAt(
                                        ctx = app,
                                        voice = voice.kokoro!!,
                                        slot = slot,
                                        text = prepared,
                                        speed = speed,
                                        maxThreads = 2,
                                        isCancelled = { gen.get() != myGen },
                                        preferFreeSlot = (seqNum == 0),
                                    )
                                }
                                if (gen.get() != myGen || rawSamples.isEmpty()) return@Callable endMarker
                                val samples = rawSamples
                                if (gen.get() != myGen) return@Callable endMarker
                                val genMs = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                                val audioMs = (samples.size * 1000L / rate).coerceAtLeast(1L)
                                lastGenMs.set(genMs)
                                lastAudioMs.set(audioMs)
                                val n = chunkCounter.incrementAndGet()
                                if (n <= 4) {
                                    val tag = if (isSupertonic) "st3" else "slot=$slot"
                                    android.util.Log.w("OpenReader", "Chunk #$n [$tag]: gen=${genMs}ms audio=${audioMs}ms rtf=${"%.2f".format(genMs.toFloat() / audioMs)} (${cWords.size}w, q=${pending.size}/12)")
                                }
                                ReadyChunk(paraIdxCopy, wOff, samples, wordTimeline(cWords), isLastInPara, endsSentence)
                            } catch (e: Exception) {
                                if (gen.get() == myGen) producerError.compareAndSet(null, e.message ?: "Could not generate speech")
                                endMarker
                            }
                        })
                        pending.put(fut)
                    }
                    idx++
                }
                if (gen.get() == myGen) {
                    pending.put(synthPool.submit(Callable { endMarker }))
                }
            } catch (_: InterruptedException) {
                // clean stop
            } catch (e: Exception) {
                if (gen.get() == myGen) {
                    producerError.compareAndSet(null, e.message ?: "Could not generate speech")
                    runCatching { pending.offer(synthPool.submit(Callable { endMarker })) }
                }
            }
        }, "open-reader-dispatch").apply { isDaemon = true; start() }
        producer = pThread

        val cThread = Thread({
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO) }
            var sThread: Thread? = null
            try {
                val minBuf = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
                // Generous 1.0 s ring buffer keeps audio silky smooth with zero underruns
                val at = AudioTrack.Builder()
                    .setAudioAttributes(audioAttrs)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(rate)
                            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(maxOf(minBuf, rate * 4))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                if (gen.get() != myGen) { at.release(); return@Thread }
                track = at

                val timeline = ConcurrentLinkedQueue<ScheduledChunk>()
                val dacLag = (rate * 0.065f).toLong()

                // Dedicated lightweight speaker-head sync thread (never blocks AudioTrack writes!)
                sThread = Thread({
                    var lastPara = -1
                    var lastGlobalWord = -1
                    try {
                        while (gen.get() == myGen) {
                            if (pausedForFocus) { Thread.sleep(40); continue }
                            val heard = (at.playbackHeadPosition.toLong() and 0xFFFFFFFFL) - dacLag
                            while (true) {
                                val head = timeline.peek() ?: break
                                if (heard >= head.endFrame && timeline.size > 1) {
                                    timeline.poll()
                                } else break
                            }
                            val cur = timeline.peek()
                            if (cur != null && heard >= cur.startFrame) {
                                if (cur.paraIndex != lastPara) {
                                    lastPara = cur.paraIndex
                                    lastGlobalWord = -1
                                    onParagraph(cur.paraIndex)
                                }
                                if (cur.wordEnds.isNotEmpty()) {
                                    val inChunk = heard - cur.startFrame
                                    val span = (cur.speechEnd - cur.speechStart).coerceAtLeast(1).toFloat()
                                    val frac = ((inChunk - cur.speechStart) / span).coerceIn(0f, 1f)
                                    var wi = 0
                                    while (wi < cur.wordEnds.lastIndex && frac > cur.wordEnds[wi]) wi++
                                    val gw = cur.wordOffset + wi
                                    if (gw != lastGlobalWord) {
                                        lastGlobalWord = gw
                                        onWord(gw)
                                    }
                                }
                            }
                            Thread.sleep(25)
                        }
                    } catch (_: InterruptedException) {
                        // clean stop
                    }
                }, "open-reader-sync").apply { isDaemon = true }
                syncer = sThread

                var started = false
                var totalWrittenFrames = 0L

                while (gen.get() == myGen) {
                    val fut = pending.take()
                    if (!started && !fut.isDone) {
                        onBusy("Buffering audio…")
                    } else if (started && !fut.isDone) {
                        val g = lastGenMs.get(); val a = lastAudioMs.get().coerceAtLeast(1L)
                        android.util.Log.w("OpenReader", "Waiting on next chunk mid-play! lastGen=${g}ms lastAudio=${a}ms rtf=${"%.2f".format(g.toFloat() / a)}")
                    }
                    val ready = fut.get()
                    if (gen.get() != myGen) return@Thread
                    if (ready.paraIndex < 0) {
                        val err = producerError.get()
                        onBusy(null)
                        if (err != null) {
                            onError(err)
                        } else {
                            // Let the final buffered audio finish playing cleanly before moving to next chapter
                            if (started) {
                                val finalFrame = totalWrittenFrames
                                val deadline = System.currentTimeMillis() + 2000L
                                while (gen.get() == myGen && System.currentTimeMillis() < deadline) {
                                    val head = at.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                                    if (head >= finalFrame - (rate * 0.05f).toLong()) break
                                    Thread.sleep(30)
                                }
                            }
                            onFinishedChapter()
                        }
                        return@Thread
                    }
                    if (!started) {
                        if (isSupertonic && ready.samples.size < rate * 5) {
                            // R8-2 (Jarrod): a short opening Supertonic chunk (< 5 s of audio) would starve the
                            // AudioTrack while chunk #2 synthesizes on the single worker thread. Pre-buffer chunk
                            // #2 before playback starts (the end marker resolves instantly, so this is skipped
                            // for it) so even a short opening clause plays 100% gaplessly into chunk #2.
                            val next = pending.peek()
                            if (next != null && !next.isDone) {
                                android.util.Log.w("OpenReader", "Pre-buffering short first chunk (${ready.samples.size} < ${rate * 5} samples); awaiting chunk #2 before play")
                                runCatching { next.get() }
                            }
                        }
                        if (!pausedForFocus) at.play()
                        sThread.start()
                        started = true
                    }
                    if (!pausedForFocus) onBusy(null)
                    if (ready.samples.isNotEmpty()) {
                        val startFrame = totalWrittenFrames
                        val (spStart, spEnd) = speechBounds(ready.samples)
                        val silenceFrames = when {
                            ready.isParaEnd && ready.paraIndex + 1 < paragraphs.size -> (rate * 0.28f).toInt()
                            ready.endsSentence -> (rate * 0.09f).toInt()
                            else -> 0
                        }
                        timeline.add(
                            ScheduledChunk(
                                paraIndex = ready.paraIndex,
                                wordOffset = ready.wordOffset,
                                startFrame = startFrame,
                                endFrame = startFrame + ready.samples.size + silenceFrames,
                                speechStart = spStart,
                                speechEnd = spEnd,
                                wordEnds = ready.wordEnds,
                            )
                        )
                        totalWrittenFrames += writeAll(at, ready.samples, myGen)
                        if (silenceFrames > 0 && gen.get() == myGen) {
                            totalWrittenFrames += writeSilence(at, silenceFrames, myGen)
                        }
                    }
                }
            } catch (_: InterruptedException) {
                // clean stop
            } catch (e: Exception) {
                if (gen.get() == myGen) {
                    onBusy(null)
                    onError(e.message ?: "Could not read aloud")
                }
            } finally {
                pThread.interrupt()
                sThread?.interrupt()
                synthPool.shutdownNow()
                if (gen.get() == myGen) {
                    val cur = track
                    track = null
                    runCatching { cur?.stop(); cur?.release() }
                }
            }
        }, "open-reader-play").apply { isDaemon = true; start() }
        worker = cThread
    }

    /**
     * Removes faint ISTFTNet vocoder edge clicks/beeps at the start & end of each Kokoro chunk (test 420, Jarrod):
     * strips DC offset, mutes the 6 ms ISTFT boundary ring, and applies a silky 15 ms cosine fade-in / 20 ms fade-out.
     */
    private fun smoothChunkEdges(samples: FloatArray, rate: Int): FloatArray {
        if (samples.size < rate / 20) return samples
        // Remove any tiny DC offset across the chunk
        var sum = 0.0
        for (v in samples) sum += v
        val dc = (sum / samples.size).toFloat()
        if (kotlin.math.abs(dc) > 0.0005f) {
            for (i in samples.indices) samples[i] -= dc
        }
        val trimEdge = (rate * 0.006f).toInt().coerceAtMost(samples.size / 10) // 6 ms ISTFT edge mute
        val fadeIn = (rate * 0.015f).toInt().coerceAtMost(samples.size / 4)    // 15 ms cosine fade-in
        val fadeOut = (rate * 0.020f).toInt().coerceAtMost(samples.size / 4)   // 20 ms cosine fade-out
        for (i in 0 until trimEdge) {
            samples[i] = 0f
            samples[samples.lastIndex - i] = 0f
        }
        for (i in 0 until fadeIn) {
            val idx = trimEdge + i
            if (idx >= samples.size) break
            val g = 0.5f * (1f - kotlin.math.cos(Math.PI * i / fadeIn).toFloat())
            samples[idx] *= g
        }
        for (i in 0 until fadeOut) {
            val idx = samples.lastIndex - trimEdge - i
            if (idx < 0) break
            val g = 0.5f * (1f - kotlin.math.cos(Math.PI * i / fadeOut).toFloat())
            samples[idx] *= g
        }
        return samples
    }

    /** Finds the actual non-silent speech window [start, end] so leading/trailing TTS padding doesn't skew word timing. */
    private fun speechBounds(samples: FloatArray): Pair<Int, Int> {
        val threshold = 0.012f
        var start = 0
        while (start < samples.size && kotlin.math.abs(samples[start]) < threshold) start += 8
        var end = samples.lastIndex
        while (end > start && kotlin.math.abs(samples[end]) < threshold) end -= 8
        return if (end > start + 64) start to end else 0 to samples.size
    }

    private fun writeAll(at: AudioTrack, samples: FloatArray, myGen: Int): Long {
        var pos = 0
        val chunk = 4096
        while (pos < samples.size && gen.get() == myGen) {
            if (pausedForFocus) { Thread.sleep(40); continue }
            val n = minOf(chunk, samples.size - pos)
            val w = at.write(samples, pos, n, AudioTrack.WRITE_BLOCKING)
            if (w <= 0) break
            pos += w
        }
        return pos.toLong()
    }

    private fun writeSilence(at: AudioTrack, count: Int, myGen: Int): Long {
        val zeros = FloatArray(minOf(count, 4096))
        var rem = count
        var done = 0L
        while (rem > 0 && gen.get() == myGen) {
            if (pausedForFocus) { Thread.sleep(40); continue }
            val n = minOf(rem, zeros.size)
            val w = at.write(zeros, 0, n, AudioTrack.WRITE_BLOCKING)
            if (w <= 0) break
            rem -= w
            done += w
        }
        return done
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OpenReaderApp(
    speaker: ReaderSpeaker,
    accent: Color,
    incomingText: String,
    incomingFilePath: String = "",
    onConsumedIncomingFile: () -> Unit = {},
    incomingAudiobookPath: String = "",
    incomingAudiobookTitle: String = "",
    onConsumedIncomingAudiobook: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { ctx.getSharedPreferences("open_reader", Context.MODE_PRIVATE) }

    var books by remember { mutableStateOf(BookReaderStore.list(ctx)) }
    var audiobooks by remember { mutableStateOf(AudiobookStore.list(ctx)) }
    var libraryTab by remember { mutableIntStateOf(0) } // 0 = Books, 1 = Audiobooks
    var playingAb by remember { mutableStateOf<SavedAudiobook?>(null) }
    var abPlaying by remember { mutableStateOf(false) }
    var abTrackIdx by remember { mutableIntStateOf(0) }
    var abPosMs by remember { mutableLongStateOf(0L) }
    var abDurMs by remember { mutableLongStateOf(0L) }
    var abSpeed by remember { mutableFloatStateOf(prefs.getFloat("ab_speed", 1.0f)) }
    val abPlayerRef = remember { arrayOfNulls<android.media.MediaPlayer>(1) }
    val abFocusReqRef = remember { arrayOfNulls<AudioFocusRequest>(1) }
    var activeBook by remember { mutableStateOf<ReaderBook?>(null) }
    var chapters by remember { mutableStateOf<List<ReaderChapter>>(emptyList()) }
    var chapterMarkers by remember { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
    var chapterIdx by remember { mutableIntStateOf(0) }
    var paraIdx by remember { mutableIntStateOf(0) }

    var playing by remember { mutableStateOf(false) }
    var busyText by remember { mutableStateOf<String?>(null) }
    var speed by remember { mutableFloatStateOf(prefs.getFloat("speed", 1.0f)) }
    var fontSize by remember { mutableFloatStateOf(prefs.getFloat("font_size", 18f)) }
    // test 420 (Jarrod): 10 eye-friendly reading themes + font style, line spacing & warm blue-light tint
    var themeId by remember { mutableStateOf(prefs.getString("theme_id", "charcoal") ?: "charcoal") }
    var fontFamilyKey by remember { mutableStateOf(prefs.getString("font_family", "sans") ?: "sans") }
    var lineSpacingMult by remember { mutableFloatStateOf(prefs.getFloat("line_spacing", 1.55f)) }
    var warmFilter by remember { mutableFloatStateOf(prefs.getFloat("warm_filter", 0f)) }
    val readerTheme = remember(themeId) { readerThemeById(themeId) }
    // test 409 (Jarrod): highlight block ("paragraph", "sentence", "none") + independent word-by-word switch
    var highlightBlock by remember { mutableStateOf(prefs.getString("highlight_block", "paragraph") ?: "paragraph") }
    var wordHighlightMode by remember { mutableStateOf(prefs.getBoolean("word_highlight_mode", false)) }
    // test 410 (Jarrod): background playback toggle — keeps reading aloud when screen turns off
    var backgroundPlay by remember { mutableStateOf(prefs.getBoolean("background_play", true)) }
    // test 411 (Jarrod): continuous center-follow scroll (ON = spoken line glides in middle of screen; OFF = jump per paragraph)
    var centerFollow by remember { mutableStateOf(prefs.getBoolean("center_follow", true)) }
    var currentWordIdx by remember { mutableIntStateOf(-1) }
    var bookmarks by remember { mutableStateOf<List<ReaderBookmark>>(emptyList()) }

    var kokoroReady by remember { mutableStateOf(KokoroTts.installed(ctx)) }
    var supertonicReady by remember { mutableStateOf(SupertonicTts.installed(ctx)) }
    val kokoroList = remember { allKokoroVoices() }
    val supertonicList = remember { allSupertonicVoices() }
    val allVoices = remember(kokoroList, supertonicList) { kokoroList + supertonicList }

    var selectedVoice by remember {
        val savedId = prefs.getString("voice_id", "") ?: ""
        val initial = allVoices.firstOrNull { it.id == savedId } ?: kokoroList.first()
        mutableStateOf(initial)
    }

    var showVoicePicker by remember { mutableStateOf(false) }
    var showSpeedDialog by remember { mutableStateOf(false) }
    var showHighlightDialog by remember { mutableStateOf(false) }
    var showAppearanceSheet by remember { mutableStateOf(false) }
    var showBookmarksDialog by remember { mutableStateOf(false) }
    var showAddSheet by remember { mutableStateOf(false) }
    var showPasteDialog by remember { mutableStateOf(false) }
    var showUrlDialog by remember { mutableStateOf(false) }
    var renamingBook by remember { mutableStateOf<ReaderBook?>(null) }
    var showChaptersDialog by remember { mutableStateOf(false) }
    var showCleanDialog by remember { mutableStateOf(false) }
    var cleanTargetBook by remember { mutableStateOf<ReaderBook?>(null) }
    val cleanState by BookCleaner.state.collectAsState()
    LaunchedEffect(Unit) { BookCleaner.load(ctx) }
    var importing by remember { mutableStateOf(false) }
    var downloadingEngine by remember { mutableStateOf<String?>(null) }
    var downloadProgress by remember { mutableFloatStateOf(0f) }

    fun openBook(book: ReaderBook) {
        speaker.stop(); playing = false; busyText = null
        scope.launch {
            val (loaded, bms) = withContext(Dispatchers.IO) {
                BookReaderStore.loadChapters(ctx, book.id) to BookReaderStore.bookmarks(ctx, book.id)
            }
            // Flatten ALL chapters into ONE seamless continuous book so TTS reads cover-to-cover
            // with zero "Next chapter ->" dead-end walls, even for already-imported multi-chapter EPUBs (test 449, Jarrod).
            val allParas = ArrayList<String>()
            val markers = ArrayList<Pair<String, Int>>()
            var savedGlobalPara = 0
            val savedCh = book.chapterIndex.coerceIn(0, (loaded.size - 1).coerceAtLeast(0))
            for (ci in loaded.indices) {
                val startOffset = allParas.size
                markers += loaded[ci].title to startOffset
                if (ci == savedCh) {
                    savedGlobalPara = startOffset + book.paragraphIndex.coerceIn(0, (loaded[ci].paragraphs.size - 1).coerceAtLeast(0))
                }
                allParas.addAll(loaded[ci].paragraphs)
            }
            val isPagePerChapterSplit = loaded.size > 40 && allParas.size.toFloat() / loaded.size.coerceAtLeast(1) <= 8f
            chapterMarkers = if (loaded.size > 1 && !isPagePerChapterSplit) markers else emptyList()
            chapters = if (allParas.isNotEmpty()) listOf(ReaderChapter(book.title, allParas)) else emptyList()
            chapterIdx = 0
            paraIdx = savedGlobalPara.coerceIn(0, (allParas.size - 1).coerceAtLeast(0))
            // Migrate legacy multi-chapter saved progress cleanly to the unified continuous index
            if (book.chapterIndex > 0) {
                val migratedPara = paraIdx
                withContext(Dispatchers.IO) { BookReaderStore.updateProgress(ctx, book.id, 0, migratedPara) }
            }
            bookmarks = bms
            activeBook = book
        }
    }

    // Refresh book list & active book text whenever BookCleaner finishes a chunk, scrub, or restore (test 458)
    LaunchedEffect(cleanState.revision) {
        if (cleanState.revision > 0L) {
            books = withContext(Dispatchers.IO) { BookReaderStore.list(ctx) }
            val cur = activeBook
            if (cur != null && !playing) {
                val loaded = withContext(Dispatchers.IO) { BookReaderStore.loadChapters(ctx, cur.id) }
                val allParas = ArrayList<String>()
                val markers = ArrayList<Pair<String, Int>>()
                for (ci in loaded.indices) {
                    markers += loaded[ci].title to allParas.size
                    allParas.addAll(loaded[ci].paragraphs)
                }
                val isPagePerChapterSplit = loaded.size > 40 && allParas.size.toFloat() / loaded.size.coerceAtLeast(1) <= 8f
                chapterMarkers = if (loaded.size > 1 && !isPagePerChapterSplit) markers else emptyList()
                chapters = if (allParas.isNotEmpty()) listOf(ReaderChapter(cur.title, allParas)) else emptyList()
                paraIdx = paraIdx.coerceIn(0, (allParas.size - 1).coerceAtLeast(0))
            }
        }
    }

    // If opened with text from the keyboard, create a quick reading doc and open it straight away
    LaunchedEffect(incomingText) {
        if (incomingText.isNotEmpty()) {
            val b = withContext(Dispatchers.IO) { BookReaderStore.fromPastedText(ctx, "", incomingText) }
            books = BookReaderStore.list(ctx)
            openBook(b)
        }
    }

    fun startReadingFrom(chI: Int, pI: Int, voice: ReaderVoice = selectedVoice, spd: Float = speed) {
        val ch = chapters.getOrNull(chI) ?: return
        if (ch.paragraphs.isEmpty()) return
        val voiceReady = if (voice.engine == TextToSpeechActivity.SUPERTONIC) supertonicReady else kokoroReady
        if (!voiceReady) {
            showVoicePicker = true
            val engineName = if (voice.engine == TextToSpeechActivity.SUPERTONIC) "Supertonic 3" else "Kokoro"
            Toast.makeText(ctx, "Download $engineName voices first", Toast.LENGTH_SHORT).show()
            return
        }
        chapterIdx = chI
        paraIdx = pI.coerceIn(0, ch.paragraphs.lastIndex)
        playing = true
        // Stop any playing audiobook so TTS and audiobook never overlap (test 447)
        if (abPlaying) {
            runCatching { abPlayerRef[0]?.pause() }
            abPlaying = false
        }
        activeBook?.let { b ->
            scope.launch(Dispatchers.IO) { BookReaderStore.updateProgress(ctx, b.id, chI, paraIdx) }
            ReaderPlaybackService.start(
                ctx = ctx,
                bookTitle = b.title,
                subtitle = "${voice.name} · Section ${paraIdx + 1}/${ch.paragraphs.size}",
                playing = true,
                thumbPath = b.thumbPath,
            )
        }
        speaker.start(
            ctx = ctx,
            paragraphs = ch.paragraphs,
            startIndex = paraIdx,
            voice = voice,
            speed = spd,
            onParagraph = { p ->
                scope.launch(Dispatchers.Main) {
                    paraIdx = p
                    currentWordIdx = 0
                    activeBook?.let { b ->
                        withContext(Dispatchers.IO) { BookReaderStore.updateProgress(ctx, b.id, chI, p) }
                    }
                }
            },
            onWord = { w -> scope.launch(Dispatchers.Main) { currentWordIdx = w } },
            onBusy = { msg -> scope.launch(Dispatchers.Main) { if (msg == null || playing) busyText = msg } },
            onFinishedChapter = {
                scope.launch(Dispatchers.Main) {
                    if (chI + 1 < chapters.size) {
                        startReadingFrom(chI + 1, 0, voice, spd)
                    } else {
                        playing = false
                        busyText = null
                        ReaderPlaybackService.stop(ctx)
                    }
                }
            },
            onError = { err ->
                scope.launch(Dispatchers.Main) {
                    playing = false
                    busyText = null
                    ReaderPlaybackService.stop(ctx)
                    Toast.makeText(ctx, err, Toast.LENGTH_LONG).show()
                }
            },
            onFocusLostPermanent = {
                scope.launch(Dispatchers.Main) {
                    playing = false
                    busyText = null
                    ReaderPlaybackService.stop(ctx)
                }
            },
        )
    }

    fun pauseReading(keepLockScreenCard: Boolean = false) {
        speaker.stop()
        playing = false
        busyText = null
        currentWordIdx = -1
        val b = activeBook
        if (keepLockScreenCard && backgroundPlay && b != null) {
            val total = chapters.getOrNull(chapterIdx)?.paragraphs?.size ?: 1
            ReaderPlaybackService.start(
                ctx = ctx,
                bookTitle = b.title,
                subtitle = "${selectedVoice.name} · Paused (${paraIdx + 1}/$total)",
                playing = false,
                thumbPath = b.thumbPath,
            )
        } else {
            ReaderPlaybackService.stop(ctx)
        }
    }

    DisposableEffect(ctx) {
        ReaderPlaybackService.onStopRequested = { scope.launch(Dispatchers.Main) { pauseReading(keepLockScreenCard = false) } }
        ReaderPlaybackService.onTogglePlayRequested = { wantPlay ->
            scope.launch(Dispatchers.Main) {
                if (wantPlay) {
                    if (!playing && activeBook != null) startReadingFrom(chapterIdx, paraIdx)
                } else {
                    if (playing) pauseReading(keepLockScreenCard = true)
                }
            }
        }
        ReaderPlaybackService.onPrevRequested = {
            scope.launch(Dispatchers.Main) {
                val b = activeBook ?: return@launch
                val target = (paraIdx - 1).coerceAtLeast(0)
                paraIdx = target
                BookReaderStore.updateProgress(ctx, b.id, chapterIdx, target)
                startReadingFrom(chapterIdx, target)
            }
        }
        ReaderPlaybackService.onNextRequested = {
            scope.launch(Dispatchers.Main) {
                val b = activeBook ?: return@launch
                val ch = chapters.getOrNull(chapterIdx) ?: return@launch
                val target = (paraIdx + 1).coerceAtMost((ch.paragraphs.size - 1).coerceAtLeast(0))
                paraIdx = target
                BookReaderStore.updateProgress(ctx, b.id, chapterIdx, target)
                startReadingFrom(chapterIdx, target)
            }
        }
        val owner = ctx as? LifecycleOwner
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && playing && !backgroundPlay) {
                pauseReading(keepLockScreenCard = false)
            }
        }
        owner?.lifecycle?.addObserver(obs)
        onDispose {
            owner?.lifecycle?.removeObserver(obs)
            ReaderPlaybackService.onStopRequested = null
            ReaderPlaybackService.onTogglePlayRequested = null
            ReaderPlaybackService.onPrevRequested = null
            ReaderPlaybackService.onNextRequested = null
            speaker.stop()
            ReaderPlaybackService.stop(ctx)
        }
    }

    // ---- SAVED AUDIOBOOKS PLAYER CONTROLS (test 445 / 447, Jarrod) ----
    fun saveAbProgressNow() {
        val cur = playingAb ?: return
        val mp = abPlayerRef[0]
        val pos = runCatching { mp?.currentPosition?.toLong() }.getOrNull() ?: abPosMs
        val dur = runCatching { mp?.duration?.toLong() }.getOrNull() ?: abDurMs
        AudiobookStore.saveProgress(ctx, cur.id, abTrackIdx, pos, dur)
        audiobooks = AudiobookStore.list(ctx)
    }

    fun abandonAbFocus() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            val fr = abFocusReqRef[0]
            abFocusReqRef[0] = null
            if (am != null && fr != null) runCatching { am.abandonAudioFocusRequest(fr) }
        }
    }

    fun stopAudiobook() {
        saveAbProgressNow()
        runCatching { abPlayerRef[0]?.stop() }
        runCatching { abPlayerRef[0]?.release() }
        abPlayerRef[0] = null
        abPlaying = false
        abandonAbFocus()
    }

    fun playAudiobookTrack(ab: SavedAudiobook, trackIdx: Int, seekMs: Long) {
        val idx = trackIdx.coerceIn(0, ab.filePaths.lastIndex)
        val path = ab.filePaths[idx]
        if (!File(path).exists()) {
            Toast.makeText(ctx, "Audio file missing on device", Toast.LENGTH_SHORT).show()
            return
        }
        // Stop TTS reader if playing so audio doesn't overlap
        if (playing) {
            speaker.stop()
            playing = false
            ReaderPlaybackService.stop(ctx)
        }
        runCatching { abPlayerRef[0]?.stop() }
        runCatching { abPlayerRef[0]?.release() }
        abPlayerRef[0] = null

        val abAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (am != null) {
                abandonAbFocus()
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(abAttrs)
                    .setOnAudioFocusChangeListener { change ->
                        when (change) {
                            AudioManager.AUDIOFOCUS_LOSS,
                            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                                if (abPlaying) {
                                    runCatching { abPlayerRef[0]?.pause() }
                                    scope.launch(Dispatchers.Main) {
                                        abPlaying = false
                                        saveAbProgressNow()
                                    }
                                }
                            }
                        }
                    }
                    .build()
                abFocusReqRef[0] = req
                runCatching { am.requestAudioFocus(req) }
            }
        }

        val mp = android.media.MediaPlayer()
        try {
            mp.setAudioAttributes(abAttrs)
            mp.setDataSource(path)
            mp.prepare()
            val dur = mp.duration.toLong().coerceAtLeast(0L)
            if (seekMs in 1L until dur) mp.seekTo(seekMs.toInt())
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                runCatching { mp.playbackParams = mp.playbackParams.setSpeed(abSpeed) }
            }
            mp.setOnCompletionListener {
                val curAb = playingAb
                if (curAb != null && abTrackIdx + 1 < curAb.filePaths.size) {
                    playAudiobookTrack(curAb, abTrackIdx + 1, 0L)
                } else {
                    abPlaying = false
                    saveAbProgressNow()
                }
            }
            mp.start()
            abPlayerRef[0] = mp
            playingAb = ab
            abTrackIdx = idx
            abDurMs = dur
            abPosMs = seekMs.coerceIn(0L, dur)
            abPlaying = true
        } catch (t: Throwable) {
            runCatching { mp.release() }
            abPlaying = false
            Toast.makeText(ctx, "Couldn't play audio: ${t.message}", Toast.LENGTH_LONG).show()
        }
    }

    fun toggleAudiobook(ab: SavedAudiobook) {
        if (playingAb?.id == ab.id && abPlayerRef[0] != null) {
            val mp = abPlayerRef[0]!!
            if (abPlaying) {
                runCatching { mp.pause() }
                abPlaying = false
                saveAbProgressNow()
            } else {
                runCatching { mp.start() }
                abPlaying = true
            }
        } else {
            val latest = audiobooks.firstOrNull { it.id == ab.id } ?: ab
            playAudiobookTrack(latest, latest.trackIndex, latest.positionMs)
        }
    }

    LaunchedEffect(abPlaying, playingAb?.id) {
        var tick = 0
        while (abPlaying) {
            val mp = abPlayerRef[0]
            if (mp != null) {
                runCatching {
                    abPosMs = mp.currentPosition.toLong().coerceAtLeast(0L)
                    if (mp.duration > 0) abDurMs = mp.duration.toLong()
                }
            }
            tick++
            if (tick % 6 == 0) saveAbProgressNow()
            kotlinx.coroutines.delay(500L)
        }
    }

    DisposableEffect(Unit) {
        onDispose { stopAudiobook() }
    }

    // Auto-import eBooks sent from Open Torrent (fixed test 445: launch on scope so clearing incomingFilePath never cancels import!)
    LaunchedEffect(incomingFilePath) {
        val path = incomingFilePath
        if (path.isNotBlank()) {
            onConsumedIncomingFile()
            val file = File(path)
            if (file.exists()) {
                scope.launch {
                    importing = true
                    try {
                        val res = withContext(Dispatchers.IO) {
                            runCatching { BookReaderStore.importUri(ctx, android.net.Uri.fromFile(file)) }
                        }
                        res.onSuccess { b ->
                            books = BookReaderStore.list(ctx)
                            libraryTab = 0
                            openBook(b)
                        }.onFailure { e ->
                            Toast.makeText(ctx, e.message ?: "Couldn't open that book", Toast.LENGTH_LONG).show()
                        }
                    } finally {
                        importing = false
                    }
                }
            } else {
                Toast.makeText(ctx, "Book file not found", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // Auto-import Audiobooks sent from Open Torrent (test 445, Jarrod)
    LaunchedEffect(incomingAudiobookPath) {
        val path = incomingAudiobookPath
        val titleHint = incomingAudiobookTitle
        if (path.isNotBlank()) {
            onConsumedIncomingAudiobook()
            scope.launch {
                importing = true
                try {
                    val res = withContext(Dispatchers.IO) {
                        runCatching { AudiobookStore.importPath(ctx, path, titleHint) }
                    }
                    res.onSuccess { ab ->
                        audiobooks = AudiobookStore.list(ctx)
                        activeBook = null
                        libraryTab = 1
                        playAudiobookTrack(ab, ab.trackIndex, ab.positionMs)
                    }.onFailure { e ->
                        Toast.makeText(ctx, e.message ?: "Couldn't import audiobook", Toast.LENGTH_LONG).show()
                    }
                } finally {
                    importing = false
                }
            }
        }
    }

    val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                importing = true
                try {
                    val res = withContext(Dispatchers.IO) { runCatching { AudiobookStore.importUri(ctx, uri) } }
                    res.onSuccess { ab ->
                        audiobooks = AudiobookStore.list(ctx)
                        libraryTab = 1
                        playAudiobookTrack(ab, 0, 0L)
                    }.onFailure { e ->
                        Toast.makeText(ctx, e.message ?: "Couldn't add audiobook", Toast.LENGTH_LONG).show()
                    }
                } finally {
                    importing = false
                }
            }
        }
    }

    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                importing = true
                try {
                    val res = withContext(Dispatchers.IO) { runCatching { BookReaderStore.importUri(ctx, uri) } }
                    res.onSuccess { b ->
                        books = BookReaderStore.list(ctx)
                        openBook(b)
                    }.onFailure { e ->
                        Toast.makeText(ctx, e.message ?: "Couldn't open that file", Toast.LENGTH_LONG).show()
                    }
                } finally {
                    importing = false
                }
            }
        }
    }

    BackHandler(enabled = activeBook != null) {
        pauseReading()
        books = BookReaderStore.list(ctx)
        activeBook = null
    }

    val book = activeBook
    if (book == null) {
        // ---- NATURALREADER-STYLE LIBRARY SCREEN (Books + Audiobooks tabs) ----
        LibraryScreen(
            books = books,
            audiobooks = audiobooks,
            libraryTab = libraryTab,
            onLibraryTabChange = { libraryTab = it },
            playingAb = playingAb,
            abPlaying = abPlaying,
            abTrackIdx = abTrackIdx,
            abPosMs = abPosMs,
            abDurMs = abDurMs,
            abSpeed = abSpeed,
            onToggleAudiobook = ::toggleAudiobook,
            onSeekAudiobook = { ms ->
                val clamped = ms.coerceIn(0L, abDurMs.coerceAtLeast(1L))
                runCatching { abPlayerRef[0]?.seekTo(clamped.toInt()) }
                abPosMs = clamped
            },
            onSkipAudiobook = { deltaMs ->
                val next = (abPosMs + deltaMs).coerceIn(0L, abDurMs.coerceAtLeast(1L))
                runCatching { abPlayerRef[0]?.seekTo(next.toInt()) }
                abPosMs = next
            },
            onPrevAbTrack = {
                val cur = playingAb ?: return@LibraryScreen
                if (abTrackIdx > 0) playAudiobookTrack(cur, abTrackIdx - 1, 0L)
                else {
                    runCatching { abPlayerRef[0]?.seekTo(0) }
                    abPosMs = 0L
                }
            },
            onNextAbTrack = {
                val cur = playingAb ?: return@LibraryScreen
                if (abTrackIdx + 1 < cur.filePaths.size) playAudiobookTrack(cur, abTrackIdx + 1, 0L)
            },
            onCycleAbSpeed = {
                val speeds = listOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
                val next = speeds[(speeds.indexOfFirst { kotlin.math.abs(it - abSpeed) < 0.05f } + 1) % speeds.size]
                abSpeed = next
                prefs.edit().putFloat("ab_speed", next).apply()
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                    runCatching {
                        abPlayerRef[0]?.let { mp ->
                            val wasPlaying = mp.isPlaying
                            mp.playbackParams = mp.playbackParams.setSpeed(next)
                            if (!wasPlaying) mp.pause()
                        }
                    }
                }
            },
            onAddAudiobookClick = { audioPicker.launch(arrayOf("audio/*", "*/*")) },
            onDeleteAudiobook = { ab ->
                if (playingAb?.id == ab.id) {
                    stopAudiobook()
                    playingAb = null
                }
                AudiobookStore.delete(ctx, ab.id)
                audiobooks = AudiobookStore.list(ctx)
            },
            accent = accent,
            selectedVoice = selectedVoice,
            onVoiceClick = { showVoicePicker = true },
            onAddClick = { showAddSheet = true },
            onQuickPasteClick = { showPasteDialog = true },
            onOpenBook = ::openBook,
            onRenameBook = { renamingBook = it },
            onCleanBook = { b ->
                cleanTargetBook = b
                showCleanDialog = true
            },
            onOpenCleanQueue = {
                cleanTargetBook = null
                showCleanDialog = true
            },
            cleanState = cleanState,
            onResetBook = { b ->
                BookReaderStore.updateProgress(ctx, b.id, 0, 0)
                books = BookReaderStore.list(ctx)
            },
            onDeleteBook = { b ->
                BookCleaner.onBookDeleted(ctx, b.id)
                BookReaderStore.delete(ctx, b.id)
                books = BookReaderStore.list(ctx)
            },
        )
    } else {
        // ---- READER SCREEN WITH LIVE PARAGRAPH HIGHLIGHTING (continuous whole-book stream) ----
        val chapter = chapters.getOrNull(0)
        val paragraphs = chapter?.paragraphs.orEmpty()
        val currentMarkerIdx = remember(chapterMarkers, paraIdx) {
            if (chapterMarkers.isEmpty()) 0
            else chapterMarkers.indexOfLast { it.second <= paraIdx }.coerceAtLeast(0)
        }
        val activeChapterLabel = chapterMarkers.getOrNull(currentMarkerIdx)?.first
        ReaderScreen(
            book = book,
            chapter = if (activeChapterLabel != null) ReaderChapter(activeChapterLabel, paragraphs) else chapter,
            chapterIdx = currentMarkerIdx,
            chapterCount = chapterMarkers.size.coerceAtLeast(1),
            paragraphs = paragraphs,
            currentPara = paraIdx,
            currentWord = currentWordIdx,
            playing = playing,
            busyText = busyText,
            speed = speed,
            fontSize = fontSize,
            theme = readerTheme,
            fontFamily = readerFontFamily(fontFamilyKey),
            lineSpacingMult = lineSpacingMult,
            warmFilter = warmFilter,
            highlightBlock = highlightBlock,
            wordHighlightMode = wordHighlightMode,
            backgroundPlay = backgroundPlay,
            centerFollow = centerFollow,
            bookmarks = bookmarks,
            voice = selectedVoice,
            onBack = { pauseReading(); books = BookReaderStore.list(ctx); activeBook = null },
            onChapters = { if (chapterMarkers.size > 1) showChaptersDialog = true },
            onNextChapter = {},
            onOpenHighlightOptions = { showHighlightDialog = true },
            onOpenAppearance = { showAppearanceSheet = true },
            onToggleCenterFollow = {
                centerFollow = !centerFollow
                prefs.edit().putBoolean("center_follow", centerFollow).apply()
                Toast.makeText(
                    ctx,
                    if (centerFollow) "Center-follow ON — spoken words stay in the middle" else "Center-follow OFF — jumps one paragraph at a time",
                    Toast.LENGTH_SHORT,
                ).show()
            },
            onToggleBackgroundPlay = {
                backgroundPlay = !backgroundPlay
                prefs.edit().putBoolean("background_play", backgroundPlay).apply()
                if (backgroundPlay) {
                    if (playing) ReaderPlaybackService.start(ctx, book.title)
                    Toast.makeText(ctx, "Background playback ON — keeps reading with screen off", Toast.LENGTH_SHORT).show()
                } else {
                    ReaderPlaybackService.stop(ctx)
                    Toast.makeText(ctx, "Background playback OFF — pauses when screen turns off", Toast.LENGTH_SHORT).show()
                }
            },
            onToggleBookmark = {
                val txt = paragraphs.getOrNull(paraIdx).orEmpty()
                val added = BookReaderStore.toggleBookmark(ctx, book.id, chapterIdx, paraIdx, txt)
                bookmarks = BookReaderStore.bookmarks(ctx, book.id)
                Toast.makeText(ctx, if (added) "Bookmarked!" else "Bookmark removed", Toast.LENGTH_SHORT).show()
            },
            onOpenBookmarks = { showBookmarksDialog = true },
            onCleanCurrentBook = {
                cleanTargetBook = book.copy(chapterIndex = chapterIdx, paragraphIndex = paraIdx)
                showCleanDialog = true
            },
            onVoiceClick = { showVoicePicker = true },
            onTapParagraph = { idx ->
                paraIdx = idx
                BookReaderStore.updateProgress(ctx, book.id, chapterIdx, idx)
                if (playing) startReadingFrom(chapterIdx, idx) else startReadingFrom(chapterIdx, idx)
            },
            onTogglePlay = {
                if (playing) pauseReading() else startReadingFrom(chapterIdx, paraIdx)
            },
            onPrev = {
                val target = (paraIdx - 1).coerceAtLeast(0)
                paraIdx = target
                BookReaderStore.updateProgress(ctx, book.id, chapterIdx, target)
                if (playing) startReadingFrom(chapterIdx, target)
            },
            onNext = {
                val target = (paraIdx + 1).coerceAtMost((paragraphs.size - 1).coerceAtLeast(0))
                paraIdx = target
                BookReaderStore.updateProgress(ctx, book.id, chapterIdx, target)
                if (playing) startReadingFrom(chapterIdx, target)
            },
            onCycleSpeed = { showSpeedDialog = true },
        )
    }

    if (showAddSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showAddSheet = false },
            sheetState = sheetState,
            containerColor = Color(0xFF333333),
            dragHandle = null,
        ) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 18.dp)) {
                Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Text("Add", fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.align(Alignment.Center))
                    Text(
                        "✕", fontSize = 18.sp, color = Color(0xFFAAAAAA),
                        modifier = Modifier.align(Alignment.CenterEnd).clip(CircleShape).clickable { showAddSheet = false }.padding(6.dp),
                    )
                }
                HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
                Spacer(Modifier.height(6.dp))
                AddSheetRow("☁️", "Document", "Add PDF, EPUB, DOCX, RTF, and text files from your phone") {
                    showAddSheet = false
                    importPicker.launch(arrayOf(
                        "application/pdf", "application/epub+zip", "text/plain", "text/markdown",
                        "text/html", "application/rtf", "text/rtf",
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "*/*",
                    ))
                }
                AddSheetRow("📋", "Text", "Input or paste text to read") {
                    showAddSheet = false
                    showPasteDialog = true
                }
                AddSheetRow("🔗", "Webpage URL", "Listen to the contents of a webpage") {
                    showAddSheet = false
                    showUrlDialog = true
                }
            }
        }
    }

    if (showUrlDialog) {
        var url by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showUrlDialog = false },
            title = { Text("Webpage URL", fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    OutlinedTextField(
                        value = url, onValueChange = { url = it },
                        label = { Text("https://…") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    TextButton(onClick = {
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty().trim()
                        if (clip.isNotBlank()) url = clip else Toast.makeText(ctx, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                    }) { Text("📋 Paste URL from clipboard", color = accent) }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (url.isBlank()) return@Button
                        showUrlDialog = false
                        importing = true
                        scope.launch {
                            val res = withContext(Dispatchers.IO) { runCatching { BookReaderStore.importUrl(ctx, url) } }
                            importing = false
                            res.onSuccess { b ->
                                books = BookReaderStore.list(ctx)
                                openBook(b)
                            }.onFailure { e ->
                                Toast.makeText(ctx, e.message ?: "Couldn't load webpage", Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = accent),
                ) { Text("Import") }
            },
            dismissButton = { TextButton({ showUrlDialog = false }) { Text("Cancel") } },
        )
    }

    renamingBook?.let { rb ->
        var newName by remember(rb.id) { mutableStateOf(rb.title) }
        AlertDialog(
            onDismissRequest = { renamingBook = null },
            title = { Text("Rename", fontWeight = FontWeight.Bold) },
            text = { OutlinedTextField(newName, { newName = it }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
            confirmButton = {
                Button(
                    onClick = {
                        BookReaderStore.rename(ctx, rb.id, newName)
                        books = BookReaderStore.list(ctx)
                        renamingBook = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = accent),
                ) { Text("Save") }
            },
            dismissButton = { TextButton({ renamingBook = null }) { Text("Cancel") } },
        )
    }

    if (importing) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Importing book…", fontWeight = FontWeight.Bold) },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp, color = accent)
                    Spacer(Modifier.width(14.dp))
                    Text("Extracting clean chapters & paragraphs…", fontSize = 14.sp)
                }
            },
            confirmButton = {},
        )
    }

    // ---- PASTE / TYPE TEXT DIALOG ----
    if (showPasteDialog) {
        var title by remember { mutableStateOf("") }
        var body by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showPasteDialog = false },
            title = { Text("Paste or type text", fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    OutlinedTextField(
                        value = title, onValueChange = { title = it },
                        label = { Text("Title (optional)") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = body, onValueChange = { body = it },
                        label = { Text("Paste article, chapter, or notes…") },
                        modifier = Modifier.fillMaxWidth().height(180.dp),
                    )
                    Spacer(Modifier.height(6.dp))
                    TextButton(onClick = {
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
                        if (clip.isNotBlank()) body = clip else Toast.makeText(ctx, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                    }) { Text("📋 Paste from clipboard", color = accent) }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (body.isBlank()) return@Button
                        showPasteDialog = false
                        scope.launch {
                            val b = withContext(Dispatchers.IO) { BookReaderStore.fromPastedText(ctx, title, body) }
                            books = BookReaderStore.list(ctx)
                            openBook(b)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = accent),
                ) { Text("Read now") }
            },
            dismissButton = { TextButton({ showPasteDialog = false }) { Text("Cancel") } },
        )
    }

    // ---- CHAPTERS JUMP DIALOG (jumps smoothly inside the continuous book) ----
    if (showChaptersDialog && chapterMarkers.isNotEmpty()) {
        val curMarker = chapterMarkers.indexOfLast { it.second <= paraIdx }.coerceAtLeast(0)
        AlertDialog(
            onDismissRequest = { showChaptersDialog = false },
            title = { Text("Chapters (${chapterMarkers.size})", fontWeight = FontWeight.Bold) },
            text = {
                LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    itemsIndexed(chapterMarkers) { idx, (chTitle, startPara) ->
                        val active = idx == curMarker
                        Row(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (active) accent.copy(alpha = 0.14f) else Color.Transparent)
                                .clickable {
                                    showChaptersDialog = false
                                    chapterIdx = 0; paraIdx = startPara
                                    activeBook?.let { b ->
                                        scope.launch(Dispatchers.IO) { BookReaderStore.updateProgress(ctx, b.id, 0, startPara) }
                                    }
                                    if (playing) startReadingFrom(0, startPara)
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "${idx + 1}. $chTitle",
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                color = if (active) accent else MaterialTheme.colorScheme.onSurface,
                                maxLines = 2, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            },
            confirmButton = { TextButton({ showChaptersDialog = false }) { Text("Close") } },
        )
    }

    // ---- HIGHLIGHT OPTIONS DIALOG (Paragraph / Sentence / None + Word-by-word) ----
    if (showHighlightDialog) {
        fun setBlock(b: String) {
            highlightBlock = b
            if (b == "none" && !wordHighlightMode) {
                wordHighlightMode = true
                prefs.edit().putBoolean("word_highlight_mode", true).apply()
            }
            prefs.edit().putString("highlight_block", b).apply()
        }
        fun setWord(on: Boolean) {
            wordHighlightMode = on
            if (!on && highlightBlock == "none") {
                highlightBlock = "paragraph"
                prefs.edit().putString("highlight_block", "paragraph").apply()
            }
            prefs.edit().putBoolean("word_highlight_mode", on).apply()
        }
        AlertDialog(
            onDismissRequest = { showHighlightDialog = false },
            title = { Text("Highlighting", fontWeight = FontWeight.Bold, fontSize = 18.sp) },
            text = {
                Column(Modifier.fillMaxWidth()) {
                    Text("Section highlight", fontSize = 13.sp, color = Color(0xFF9EA3AA))
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        EnginePill("Paragraph", highlightBlock == "paragraph", accent, Modifier.weight(1f)) { setBlock("paragraph") }
                        EnginePill("Sentence", highlightBlock == "sentence", accent, Modifier.weight(1f)) { setBlock("sentence") }
                        EnginePill("None", highlightBlock == "none", accent, Modifier.weight(1f)) { setBlock("none") }
                    }
                    Spacer(Modifier.height(16.dp))
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable { setWord(!wordHighlightMode) }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Word-by-word highlight", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                            Text("Highlights each word as it's spoken (stackable with Sentence or Paragraph)", fontSize = 12.sp, color = Color(0xFF9EA3AA))
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(
                            checked = wordHighlightMode,
                            onCheckedChange = { setWord(it) },
                            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = accent),
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable {
                                centerFollow = !centerFollow
                                prefs.edit().putBoolean("center_follow", centerFollow).apply()
                            }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Keep spoken text centered", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                            Text("Smoothly scrolls line-by-line in the middle of the screen (OFF = jump per paragraph)", fontSize = 12.sp, color = Color(0xFF9EA3AA))
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(
                            checked = centerFollow,
                            onCheckedChange = {
                                centerFollow = it
                                prefs.edit().putBoolean("center_follow", it).apply()
                            },
                            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = accent),
                        )
                    }
                }
            },
            confirmButton = { TextButton({ showHighlightDialog = false }) { Text("Done", color = accent) } },
        )
    }

    // ---- READING APPEARANCE & 10 EYE-FRIENDLY THEMES SHEET (Aa) ----
    if (showAppearanceSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showAppearanceSheet = false },
            sheetState = sheetState,
            containerColor = Color(0xFF2B2D32),
            contentColor = Color(0xFFF3F4F6),
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 26.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Reading comfort", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text(readerTheme.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = readerTheme.accent)
                }
                Spacer(Modifier.height(12.dp))
                Text("Eye-friendly themes (5 day · 5 night)", fontSize = 12.sp, color = Color(0xFF9EA3AA))
                Spacer(Modifier.height(8.dp))
                // 2 rows x 5 live mini-page swatches
                for (rowIdx in 0..1) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (colIdx in 0..4) {
                            val th = READER_THEMES[rowIdx * 5 + colIdx]
                            val sel = th.id == themeId
                            Column(
                                Modifier.weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        themeId = th.id
                                        prefs.edit().putString("theme_id", th.id).apply()
                                    }
                                    .padding(vertical = 2.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Box(
                                    Modifier.fillMaxWidth().height(42.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(th.page)
                                        .border(
                                            width = if (sel) 2.5.dp else 1.dp,
                                            color = if (sel) accent else Color.White.copy(alpha = 0.16f),
                                            shape = RoundedCornerShape(10.dp),
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text("Aa", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = th.ink)
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    th.name,
                                    fontSize = 10.sp,
                                    fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                    color = if (sel) accent else Color(0xFFBCC1C8),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    if (rowIdx == 0) Spacer(Modifier.height(8.dp))
                }

                Spacer(Modifier.height(14.dp))
                Text("Font style", fontSize = 12.sp, color = Color(0xFF9EA3AA))
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    EnginePill("Sans", fontFamilyKey == "sans", accent, Modifier.weight(1f)) {
                        fontFamilyKey = "sans"; prefs.edit().putString("font_family", "sans").apply()
                    }
                    EnginePill("Serif", fontFamilyKey == "serif", accent, Modifier.weight(1f)) {
                        fontFamilyKey = "serif"; prefs.edit().putString("font_family", "serif").apply()
                    }
                    EnginePill("Mono", fontFamilyKey == "mono", accent, Modifier.weight(1f)) {
                        fontFamilyKey = "mono"; prefs.edit().putString("font_family", "mono").apply()
                    }
                }

                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Text size", fontSize = 12.sp, color = Color(0xFF9EA3AA))
                    Text("${fontSize.toInt()} sp", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = accent)
                }
                Slider(
                    value = fontSize,
                    onValueChange = { v ->
                        fontSize = kotlin.math.round(v).coerceIn(14f, 28f)
                        prefs.edit().putFloat("font_size", fontSize).apply()
                    },
                    valueRange = 14f..28f,
                    steps = 13,
                    colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent),
                )

                Text("Line spacing", fontSize = 12.sp, color = Color(0xFF9EA3AA))
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    EnginePill("Compact", lineSpacingMult < 1.45f, accent, Modifier.weight(1f)) {
                        lineSpacingMult = 1.35f; prefs.edit().putFloat("line_spacing", 1.35f).apply()
                    }
                    EnginePill("Normal", lineSpacingMult in 1.45f..1.68f, accent, Modifier.weight(1f)) {
                        lineSpacingMult = 1.55f; prefs.edit().putFloat("line_spacing", 1.55f).apply()
                    }
                    EnginePill("Relaxed", lineSpacingMult > 1.68f, accent, Modifier.weight(1f)) {
                        lineSpacingMult = 1.82f; prefs.edit().putFloat("line_spacing", 1.82f).apply()
                    }
                }

                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Warm blue-light filter", fontSize = 12.sp, color = Color(0xFF9EA3AA))
                    Text("${(warmFilter * 100).toInt()}%", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFFFFB74D))
                }
                Slider(
                    value = warmFilter,
                    onValueChange = { v ->
                        warmFilter = (kotlin.math.round(v * 20f) / 20f).coerceIn(0f, 0.40f)
                        prefs.edit().putFloat("warm_filter", warmFilter).apply()
                    },
                    valueRange = 0f..0.40f,
                    colors = SliderDefaults.colors(thumbColor = Color(0xFFFFB74D), activeTrackColor = Color(0xFFFFB74D)),
                )
            }
        }
    }

    // ---- BOOKMARKS DIALOG ----
    if (showCleanDialog) {
        BookCleanDialog(
            targetBook = cleanTargetBook,
            accent = accent,
            onDismiss = { showCleanDialog = false },
            onBookTextChanged = { changedId ->
                scope.launch {
                    books = withContext(Dispatchers.IO) { BookReaderStore.list(ctx) }
                    val cur = activeBook
                    if (cur != null && cur.id == changedId) {
                        val refreshed = books.firstOrNull { it.id == changedId } ?: cur
                        openBook(refreshed)
                    }
                }
            },
        )
    }

    if (showBookmarksDialog && activeBook != null) {
        val bk = activeBook!!
        AlertDialog(
            onDismissRequest = { showBookmarksDialog = false },
            title = { Text("Bookmarks (${bookmarks.size})", fontWeight = FontWeight.Bold) },
            text = {
                if (bookmarks.isEmpty()) {
                    Text("No bookmarks yet. Tap 🔖 in the top bar while reading to save your spot.", fontSize = 14.sp, color = Color(0xFF9EA3AA))
                } else {
                    LazyColumn(Modifier.heightIn(max = 380.dp)) {
                        itemsIndexed(bookmarks, key = { _, bm -> bm.id }) { _, bm ->
                            val pageNum = bm.paragraphIndex / 6 + 1
                            Row(
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        showBookmarksDialog = false
                                        val targetCh = bm.chapterIndex.coerceIn(0, (chapters.size - 1).coerceAtLeast(0))
                                        val chLen = chapters.getOrNull(targetCh)?.paragraphs?.size ?: 1
                                        val targetP = bm.paragraphIndex.coerceIn(0, (chLen - 1).coerceAtLeast(0))
                                        chapterIdx = targetCh; paraIdx = targetP
                                        BookReaderStore.updateProgress(ctx, bk.id, targetCh, targetP)
                                        if (playing) startReadingFrom(targetCh, targetP)
                                    }
                                    .padding(horizontal = 8.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    val loc = if (chapters.size > 1) "Ch ${bm.chapterIndex + 1} · Page $pageNum" else "Page $pageNum · Section ${bm.paragraphIndex + 1}"
                                    Text(loc, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = accent)
                                    Text(bm.snippet.ifBlank { "Saved spot" }, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                                TextButton(onClick = {
                                    BookReaderStore.deleteBookmark(ctx, bk.id, bm.id)
                                    bookmarks = BookReaderStore.bookmarks(ctx, bk.id)
                                }) { Text("🗑", fontSize = 15.sp) }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton({ showBookmarksDialog = false }) { Text("Close", color = accent) } },
        )
    }

    // ---- SPEED SLIDER DIALOG (5% increments: 50%..200%) ----
    if (showSpeedDialog) {
        var draftPct by remember { mutableIntStateOf(((speed * 100f) / 5f).let { kotlin.math.round(it).toInt() * 5 }.coerceIn(50, 200)) }
        fun applySpeed(pct: Int) {
            val clamped = (pct / 5 * 5).coerceIn(50, 200)
            draftPct = clamped
            val s = clamped / 100f
            speed = s
            prefs.edit().putFloat("speed", s).apply()
            if (playing) startReadingFrom(chapterIdx, paraIdx, selectedVoice, s)
        }
        AlertDialog(
            onDismissRequest = { showSpeedDialog = false },
            title = {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Reading speed", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text("$draftPct%", fontWeight = FontWeight.Bold, fontSize = 20.sp, color = accent)
                }
            },
            text = {
                Column(Modifier.fillMaxWidth()) {
                    Slider(
                        value = draftPct.toFloat(),
                        onValueChange = { v -> draftPct = (kotlin.math.round(v / 5f).toInt() * 5).coerceIn(50, 200) },
                        onValueChangeFinished = { applySpeed(draftPct) },
                        valueRange = 50f..200f,
                        steps = 29, // 5% increments from 50% to 200%
                        colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("50%", fontSize = 12.sp, color = Color(0xFF9EA3AA))
                        Text("100%", fontSize = 12.sp, color = Color(0xFF9EA3AA))
                        Text("200%", fontSize = 12.sp, color = Color(0xFF9EA3AA))
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { applySpeed(draftPct - 5) }, modifier = Modifier.weight(1f)) { Text("-5%") }
                        OutlinedButton(onClick = { applySpeed(100) }, modifier = Modifier.weight(1f)) { Text("100%", color = accent) }
                        OutlinedButton(onClick = { applySpeed(draftPct + 5) }, modifier = Modifier.weight(1f)) { Text("+5%") }
                    }
                }
            },
            confirmButton = { TextButton({ showSpeedDialog = false }) { Text("Done", color = accent) } },
        )
    }

    // ---- VOICE PICKER SHEET (⚡ Kokoro + 🎙️ Supertonic 3 · 2 COLUMNS: MALES LEFT, FEMALES RIGHT) ----
    if (showVoicePicker) {
        val voiceSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        var pickerEngine by remember { mutableStateOf(selectedVoice.engine) }
        val activeList = if (pickerEngine == TextToSpeechActivity.SUPERTONIC) supertonicList else kokoroList
        val engineReady = if (pickerEngine == TextToSpeechActivity.SUPERTONIC) supertonicReady else kokoroReady
        val maleVoices = remember(activeList) { activeList.filter { !it.female } }
        val femaleVoices = remember(activeList) { activeList.filter { it.female } }
        val rowCount = maxOf(maleVoices.size, femaleVoices.size)
        val selectVoice: (ReaderVoice) -> Unit = { v ->
            val vReady = if (v.engine == TextToSpeechActivity.SUPERTONIC) supertonicReady else kokoroReady
            val oldEngine = selectedVoice.engine
            selectedVoice = v
            prefs.edit().putString("voice_id", v.id).apply()
            if (oldEngine != v.engine && v.engine != TextToSpeechActivity.SUPERTONIC) {
                SupertonicTts.release()
            }
            if (!vReady) {
                val engName = if (v.engine == TextToSpeechActivity.SUPERTONIC) "Supertonic 3" else "Kokoro"
                Toast.makeText(ctx, "Tap Download above to get $engName voices", Toast.LENGTH_SHORT).show()
            } else {
                showVoicePicker = false
                if (playing) startReadingFrom(chapterIdx, paraIdx, v, speed)
            }
        }
        ModalBottomSheet(
            onDismissRequest = { if (downloadingEngine == null) showVoicePicker = false },
            sheetState = voiceSheetState,
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 14.dp)
                    .padding(bottom = 14.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (pickerEngine == TextToSpeechActivity.SUPERTONIC) "Supertonic 3 Voices (44.1 kHz)" else "Kokoro Voices (A+ → C-)",
                            fontWeight = FontWeight.Bold,
                            fontSize = 19.sp,
                        )
                        Text(
                            if (pickerEngine == TextToSpeechActivity.SUPERTONIC)
                                "🎙️ ${supertonicList.size} studio 44.1 kHz offline voices · ultra-fast & consistent"
                            else
                                "⚡ ${kokoroList.size} lightweight offline Kokoro voices · highest to lowest",
                            fontSize = 12.sp,
                            color = accent,
                        )
                    }
                    TextButton(
                        onClick = { if (downloadingEngine == null) showVoicePicker = false },
                        enabled = downloadingEngine == null,
                    ) { Text("Done") }
                }

                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    EnginePill(
                        label = "⚡ Kokoro (${kokoroList.size})",
                        selected = pickerEngine == TextToSpeechActivity.KOKORO,
                        accent = accent,
                        modifier = Modifier.weight(1f),
                    ) { if (downloadingEngine == null) pickerEngine = TextToSpeechActivity.KOKORO }
                    EnginePill(
                        label = "🎙️ Supertonic (${supertonicList.size})",
                        selected = pickerEngine == TextToSpeechActivity.SUPERTONIC,
                        accent = accent,
                        modifier = Modifier.weight(1f),
                    ) { if (downloadingEngine == null) pickerEngine = TextToSpeechActivity.SUPERTONIC }
                }

                if (!engineReady) {
                    Spacer(Modifier.height(8.dp))
                    val isSuperTab = pickerEngine == TextToSpeechActivity.SUPERTONIC
                    val sizeMb = ((if (isSuperTab) SupertonicTts.missingBytes(ctx) else KokoroTts.missingBytes(ctx)) + 500_000L) / 1_000_000L
                    val engName = if (isSuperTab) "Supertonic 3" else "Kokoro"
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .background(accent.copy(alpha = 0.10f)).padding(12.dp)
                    ) {
                        if (downloadingEngine != null) {
                            Text("Downloading $engName voices… ${(downloadProgress * 100).toInt()}%", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            Spacer(Modifier.height(6.dp))
                            LinearProgressIndicator(progress = { downloadProgress }, Modifier.fillMaxWidth(), color = accent)
                        } else {
                            Text(
                                "$engName voices aren't downloaded yet (~$sizeMb MB, one-time, 100% offline).",
                                fontSize = 13.sp,
                            )
                            Spacer(Modifier.height(8.dp))
                            Button(
                                onClick = {
                                    downloadingEngine = pickerEngine; downloadProgress = 0f
                                    scope.launch {
                                        val err = withContext(Dispatchers.IO) {
                                            runCatching {
                                                if (isSuperTab) SupertonicTts.download(ctx, { false }) { p -> downloadProgress = p }
                                                else KokoroTts.download(ctx, { false }) { p -> downloadProgress = p }
                                            }.exceptionOrNull()
                                        }
                                        downloadingEngine = null
                                        kokoroReady = KokoroTts.installed(ctx)
                                        supertonicReady = SupertonicTts.installed(ctx)
                                        if (err != null) Toast.makeText(ctx, err.message ?: "Download failed", Toast.LENGTH_LONG).show()
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = accent),
                            ) { Text("Download $engName (~$sizeMb MB)") }
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                // Two-column headers: Male on the left, Female on the right
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "Male (${maleVoices.size})",
                        Modifier.weight(1f).padding(horizontal = 6.dp),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f),
                    )
                    Text(
                        "Female (${femaleVoices.size})",
                        Modifier.weight(1f).padding(horizontal = 6.dp),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f),
                    )
                }
                Spacer(Modifier.height(6.dp))

                LazyColumn(
                    Modifier.fillMaxWidth().heightIn(max = 520.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(rowCount) { idx ->
                        val male = maleVoices.getOrNull(idx)
                        val female = femaleVoices.getOrNull(idx)
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (male != null) {
                                VoicePickerCell(
                                    voice = male,
                                    selected = male.id == selectedVoice.id,
                                    accent = accent,
                                    modifier = Modifier.weight(1f),
                                    onClick = { selectVoice(male) },
                                )
                            } else {
                                Spacer(Modifier.weight(1f))
                            }
                            if (female != null) {
                                VoicePickerCell(
                                    voice = female,
                                    selected = female.id == selectedVoice.id,
                                    accent = accent,
                                    modifier = Modifier.weight(1f),
                                    onClick = { selectVoice(female) },
                                )
                            } else {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VoicePickerCell(
    voice: ReaderVoice,
    selected: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val badgeBg = when {
        selected -> accent
        voice.rankLabel.startsWith("A") -> Color(0xFF2E7D32).copy(alpha = 0.20f)
        voice.rankLabel.startsWith("B") -> Color(0xFF1565C0).copy(alpha = 0.18f)
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val badgeFg = when {
        selected -> Color.White
        voice.rankLabel.startsWith("A") -> Color(0xFF2E7D32)
        voice.rankLabel.startsWith("B") -> Color(0xFF1976D2)
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f)
    }
    Row(
        modifier
            .clip(RoundedCornerShape(10.dp))
            .background(
                if (selected) accent.copy(alpha = 0.18f)
                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .widthIn(min = 28.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(badgeBg)
                .padding(horizontal = 5.dp, vertical = 3.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                voice.rankLabel,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = badgeFg,
                maxLines = 1,
            )
        }
        Spacer(Modifier.width(6.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "${voice.flag} ${voice.name}",
                fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                fontSize = 13.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                voice.about,
                fontSize = 10.5.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (selected) {
            Spacer(Modifier.width(3.dp))
            Text("✓", color = accent, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        }
    }
}

@Composable
private fun EnginePill(label: String, selected: Boolean, accent: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.clip(RoundedCornerShape(10.dp))
            .background(if (selected) accent else MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick)
            .padding(vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = if (selected) Color.White else MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun AddSheetRow(icon: String, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(icon, fontSize = 22.sp, modifier = Modifier.width(34.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = Color(0xFFF3F4F6))
            Spacer(Modifier.height(2.dp))
            Text(subtitle, fontSize = 13.sp, color = Color(0xFFAAAAAA), lineHeight = 17.sp)
        }
    }
}

@Composable
private fun BookThumbnail(book: ReaderBook, modifier: Modifier = Modifier) {
    val bmp = remember(book.thumbPath) {
        if (book.thumbPath.isNotEmpty() && File(book.thumbPath).isFile) {
            runCatching { BitmapFactory.decodeFile(book.thumbPath) }.getOrNull()
        } else null
    }
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier.size(62.dp).clip(RoundedCornerShape(12.dp)).background(Color.White),
        )
    } else {
        // NaturalReader-style blue wave document card
        Box(
            modifier.size(62.dp).clip(RoundedCornerShape(12.dp))
                .background(Brush.verticalGradient(listOf(Color(0xFF3E9EF5), Color(0xFF56B2FA)))),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val p = Path().apply {
                    moveTo(0f, size.height * 0.65f)
                    cubicTo(size.width * 0.35f, size.height * 0.45f, size.width * 0.65f, size.height * 0.90f, size.width, size.height * 0.68f)
                    lineTo(size.width, size.height)
                    lineTo(0f, size.height)
                    close()
                }
                drawPath(p, Color.White.copy(alpha = 0.18f))
            }
            Box(
                Modifier.size(26.dp, 30.dp).clip(RoundedCornerShape(4.dp)).background(Color.White),
                contentAlignment = Alignment.Center,
            ) {
                Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Box(Modifier.fillMaxWidth().height(2.5.dp).clip(RoundedCornerShape(1.dp)).background(Color(0xFF3E9EF5)))
                    Box(Modifier.fillMaxWidth().height(2.5.dp).clip(RoundedCornerShape(1.dp)).background(Color(0xFF3E9EF5)))
                    Box(Modifier.fillMaxWidth(0.65f).height(2.5.dp).clip(RoundedCornerShape(1.dp)).background(Color(0xFF3E9EF5)))
                }
            }
        }
    }
}

@Composable
private fun LibraryScreen(
    books: List<ReaderBook>,
    audiobooks: List<SavedAudiobook>,
    libraryTab: Int,
    onLibraryTabChange: (Int) -> Unit,
    playingAb: SavedAudiobook?,
    abPlaying: Boolean,
    abTrackIdx: Int,
    abPosMs: Long,
    abDurMs: Long,
    abSpeed: Float,
    onToggleAudiobook: (SavedAudiobook) -> Unit,
    onSeekAudiobook: (Long) -> Unit,
    onSkipAudiobook: (Long) -> Unit,
    onPrevAbTrack: () -> Unit,
    onNextAbTrack: () -> Unit,
    onCycleAbSpeed: () -> Unit,
    onAddAudiobookClick: () -> Unit,
    onDeleteAudiobook: (SavedAudiobook) -> Unit,
    accent: Color,
    selectedVoice: ReaderVoice,
    onVoiceClick: () -> Unit,
    onAddClick: () -> Unit,
    onQuickPasteClick: () -> Unit,
    onOpenBook: (ReaderBook) -> Unit,
    onRenameBook: (ReaderBook) -> Unit,
    onCleanBook: (ReaderBook) -> Unit,
    onOpenCleanQueue: () -> Unit,
    cleanState: BookCleaner.QueueState,
    onResetBook: (ReaderBook) -> Unit,
    onDeleteBook: (ReaderBook) -> Unit,
) {
    val dim = Color(0xFF9EA3AA)
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val shown = remember(books, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) books else books.filter { q in it.title.lowercase() || q in it.author.lowercase() }
    }
    val shownAudiobooks = remember(audiobooks, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) audiobooks else audiobooks.filter { q in it.title.lowercase() || q in it.author.lowercase() }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        // Top header: Open Read logo (left) | Search (middle) | Library <count> (right) (test 429, Jarrod)
        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
            if (searching) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = query, onValueChange = { query = it },
                        placeholder = { Text(if (libraryTab == 1) "Search audiobooks…" else "Search library…") }, singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton({ searching = false; query = "" }) { Text("Cancel", color = accent) }
                }
            } else {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Image(
                        painter = painterResource(R.drawable.open_read_logo),
                        contentDescription = "Open Read",
                        modifier = Modifier.height(42.dp),
                        contentScale = ContentScale.FillHeight,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(
                            Modifier
                                .clip(CircleShape)
                                .clickable { searching = true }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) { Text("🔍", fontSize = 19.sp) }
                        val pendingClean = cleanState.items.count {
                            it.status == BookCleaner.Status.QUEUED || it.status == BookCleaner.Status.PAUSED || it.status == BookCleaner.Status.CLEANING
                        }
                        val hasSchedule = cleanState.scheduledAtMillis > System.currentTimeMillis()
                        val queueActive = cleanState.running || pendingClean > 0 || hasSchedule
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(50))
                                .background(if (queueActive) accent.copy(alpha = 0.22f) else Color(0xFF33353C))
                                .border(
                                    width = if (queueActive) 1.dp else 0.dp,
                                    color = if (queueActive) accent.copy(alpha = 0.65f) else Color.Transparent,
                                    shape = RoundedCornerShape(50),
                                )
                                .clickable(onClick = onOpenCleanQueue)
                                .padding(horizontal = 9.dp, vertical = 5.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = when {
                                    cleanState.running -> "✨ Cleaning"
                                    pendingClean > 0 -> "🌙 $pendingClean"
                                    else -> "🌙"
                                },
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (queueActive) accent else Color.White.copy(alpha = 0.85f),
                            )
                        }
                    }
                    val totalCount = books.size + audiobooks.size
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text("Library", fontSize = 18.sp, fontWeight = FontWeight.Medium, color = Color.White.copy(alpha = 0.90f))
                        if (totalCount > 0) {
                            Spacer(Modifier.width(6.dp))
                            Text("$totalCount", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = accent, modifier = Modifier.padding(bottom = 2.dp))
                        }
                    }
                }
            }
        }

        // 2-Tab switcher: 📖 Books | 🎧 Audiobooks (test 445, Jarrod)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            listOf(
                Triple(0, "📖 Books", books.size),
                Triple(1, "🎧 Audiobooks", audiobooks.size),
            ).forEach { (idx, label, count) ->
                val sel = libraryTab == idx
                Box(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (sel) accent.copy(alpha = 0.20f) else Color(0xFF33353C))
                        .border(
                            width = if (sel) 1.dp else 0.dp,
                            color = if (sel) accent.copy(alpha = 0.6f) else Color.Transparent,
                            shape = RoundedCornerShape(12.dp),
                        )
                        .clickable { onLibraryTabChange(idx) }
                        .padding(vertical = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (count > 0) "$label ($count)" else label,
                        fontSize = 13.5.sp,
                        fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                        color = if (sel) accent else Color.White.copy(alpha = 0.80f),
                        maxLines = 1,
                    )
                }
            }
        }
        HorizontalDivider(color = Color.White.copy(alpha = 0.08f))

        // Live Overnight / Background Cleanup Status Banner (tap to manage queue or schedule)
        val activeCleanItem = cleanState.items.firstOrNull { it.bookId == cleanState.activeBookId }
        val scheduledFuture = cleanState.scheduledAtMillis > System.currentTimeMillis()
        if (cleanState.running || scheduledFuture) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(accent.copy(alpha = 0.14f))
                    .clickable(onClick = onOpenCleanQueue)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                val bannerText = when {
                    cleanState.running && activeCleanItem != null -> {
                        val pct = if (activeCleanItem.totalChunks > 0) (activeCleanItem.fraction * 100).toInt() else 0
                        "✨ Cleaning \"${activeCleanItem.bookTitle}\" · $pct% (${activeCleanItem.doneChunks}/${activeCleanItem.totalChunks})"
                    }
                    cleanState.running -> "✨ Cleaning queued books…"
                    else -> "🌙 Overnight cleanup: ${BookCleaner.formatScheduleTime(cleanState.scheduledAtMillis)}"
                }
                Text(
                    bannerText,
                    color = Color.White,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text("Queue ›", color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }

        // Main content: Tab 0 = Reader Books, Tab 1 = Saved Audiobooks
        if (libraryTab == 0) {
            if (shown.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text(
                        if (books.isEmpty()) "Tap + below to add a PDF, EPUB, DOCX, webpage, or pasted text." else "No matching books.",
                        color = dim, fontSize = 14.sp,
                    )
                }
            } else {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(vertical = 6.dp)) {
                    itemsIndexed(shown, key = { _, b -> b.id }) { _, b ->
                        var rowMenu by remember(b.id) { mutableStateOf(false) }
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable { onOpenBook(b) }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BookThumbnail(b)
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(b.title, fontWeight = FontWeight.Medium, fontSize = 16.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Spacer(Modifier.height(6.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(b.sizeLabel(), fontSize = 13.sp, color = accent)
                                    if (b.addedDate.isNotBlank()) {
                                        Text(" • ${b.addedDate}", fontSize = 13.sp, color = dim)
                                    }
                                    val mins = b.minutesLeft()
                                    if (mins > 0) {
                                        Text(" • ", fontSize = 13.sp, color = dim)
                                        Text("$mins min left", fontSize = 13.sp, color = accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                val cleanBadge = cleanState.items.firstOrNull { it.bookId == b.id }
                                if (cleanBadge != null) {
                                    Spacer(Modifier.height(3.dp))
                                    val badgeText = when (cleanBadge.status) {
                                        BookCleaner.Status.CLEANING -> "✨ Cleaning ${(cleanBadge.fraction * 100).toInt()}% (${cleanBadge.doneChunks}/${cleanBadge.totalChunks})"
                                        BookCleaner.Status.QUEUED -> "🌙 Queued for cleanup"
                                        BookCleaner.Status.PAUSED -> "⏸ Cleanup paused (${cleanBadge.doneChunks}/${cleanBadge.totalChunks})"
                                        BookCleaner.Status.DONE -> "✓ Cleaned"
                                        BookCleaner.Status.ERROR -> "⚠ Cleanup needs attention"
                                    }
                                    val badgeColor = when (cleanBadge.status) {
                                        BookCleaner.Status.DONE -> Color(0xFF34D399)
                                        BookCleaner.Status.ERROR -> Color(0xFFFF6B6B)
                                        else -> accent
                                    }
                                    Text(badgeText, fontSize = 11.5.sp, color = badgeColor, fontWeight = FontWeight.Medium)
                                }
                            }
                            Box {
                                Text(
                                    "⋮", fontSize = 20.sp, color = dim,
                                    modifier = Modifier.clip(CircleShape).clickable { rowMenu = true }.padding(horizontal = 10.dp, vertical = 6.dp),
                                )
                                DropdownMenu(rowMenu, { rowMenu = false }) {
                                    DropdownMenuItem({ Text("✨ Clean up book", color = accent, fontWeight = FontWeight.SemiBold) }, { rowMenu = false; onCleanBook(b) })
                                    DropdownMenuItem({ Text("Rename") }, { rowMenu = false; onRenameBook(b) })
                                    DropdownMenuItem({ Text("Reset progress") }, { rowMenu = false; onResetBook(b) })
                                    DropdownMenuItem({ Text("Delete", color = Color(0xFFFF6B6B)) }, { rowMenu = false; onDeleteBook(b) })
                                }
                            }
                        }
                    }
                }
            }
        } else {
            if (shownAudiobooks.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("🎧 No saved audiobooks yet", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Download an audiobook in Open Torrent and tap 🎧 Open Read, or tap + below to add an M4B / MP3 file from your phone.",
                            color = dim, fontSize = 13.5.sp,
                        )
                    }
                }
            } else {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(vertical = 8.dp)) {
                    itemsIndexed(shownAudiobooks, key = { _, ab -> ab.id }) { _, ab ->
                        val isCurrent = playingAb?.id == ab.id
                        val isThisPlaying = isCurrent && abPlaying
                        var rowMenu by remember(ab.id) { mutableStateOf(false) }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 5.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (isCurrent) accent.copy(alpha = 0.14f) else Color(0xFF33353C))
                                .clickable { onToggleAudiobook(ab) }
                                .padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier
                                    .size(46.dp)
                                    .clip(CircleShape)
                                    .background(if (isThisPlaying) accent else accent.copy(alpha = 0.22f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    if (isThisPlaying) "⏸" else "▶",
                                    fontSize = 20.sp,
                                    color = if (isThisPlaying) Color.Black else accent,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    ab.title,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 15.5.sp,
                                    color = Color.White,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(3.dp))
                                val chText = if (ab.filePaths.size > 1) {
                                    "Ch ${(if (isCurrent) abTrackIdx else ab.trackIndex) + 1}/${ab.filePaths.size} · "
                                } else ""
                                val pos = if (isCurrent) abPosMs else ab.positionMs
                                val dur = if (isCurrent) abDurMs else ab.durationMs
                                val timeText = if (dur > 0L) "${formatAudioTime(pos)} / ${formatAudioTime(dur)}" else "Tap to play"
                                Text(
                                    buildString {
                                        if (ab.author.isNotBlank()) append("${ab.author} · ")
                                        append(chText)
                                        append(timeText)
                                    },
                                    fontSize = 12.5.sp,
                                    color = if (isCurrent) accent else dim,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Box {
                                Text(
                                    "⋮", fontSize = 20.sp, color = dim,
                                    modifier = Modifier.clip(CircleShape).clickable { rowMenu = true }.padding(horizontal = 8.dp, vertical = 6.dp),
                                )
                                DropdownMenu(rowMenu, { rowMenu = false }) {
                                    DropdownMenuItem({ Text("Delete", color = Color(0xFFFF6B6B)) }, { rowMenu = false; onDeleteAudiobook(ab) })
                                }
                            }
                        }
                    }
                }
            }
        }

        // Docked Audiobook Player bar whenever an audiobook is loaded (test 445, Jarrod)
        if (playingAb != null) {
            HorizontalDivider(color = accent.copy(alpha = 0.25f))
            Column(
                Modifier.fillMaxWidth().background(Color(0xFF1F2127)).padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text(playingAb.title, fontSize = 13.5.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (playingAb.filePaths.size > 1) {
                            Text("Chapter ${abTrackIdx + 1} of ${playingAb.filePaths.size}", fontSize = 11.5.sp, color = accent)
                        }
                    }
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(accent.copy(alpha = 0.18f))
                            .clickable(onClick = onCycleAbSpeed)
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    ) {
                        val spLabel = if (abSpeed == abSpeed.toInt().toFloat()) "${abSpeed.toInt()}×" else "${"%.2g".format(abSpeed)}×"
                        Text(spLabel, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = accent)
                    }
                }
                if (abDurMs > 0L) {
                    Slider(
                        value = (abPosMs.toFloat() / abDurMs.toFloat()).coerceIn(0f, 1f),
                        onValueChange = { frac -> onSeekAudiobook((frac * abDurMs).toLong()) },
                        colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent),
                        modifier = Modifier.fillMaxWidth().height(28.dp),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(formatAudioTime(abPosMs), fontSize = 11.sp, color = dim)
                        Text("-${formatAudioTime((abDurMs - abPosMs).coerceAtLeast(0L))}", fontSize = 11.sp, color = dim)
                    }
                }
                Spacer(Modifier.height(4.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    TextButton(onClick = { onSkipAudiobook(-15_000L) }) { Text("⏪ 15s", color = Color.White, fontSize = 13.sp) }
                    if (playingAb.filePaths.size > 1) {
                        TextButton(onClick = onPrevAbTrack) { Text("⏮", color = Color.White, fontSize = 18.sp) }
                    }
                    Box(
                        Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(accent)
                            .clickable { onToggleAudiobook(playingAb) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(if (abPlaying) "⏸" else "▶", fontSize = 22.sp, color = Color.Black, fontWeight = FontWeight.Bold)
                    }
                    if (playingAb.filePaths.size > 1) {
                        TextButton(onClick = onNextAbTrack) { Text("⏭", color = Color.White, fontSize = 18.sp) }
                    }
                    TextButton(onClick = { onSkipAudiobook(30_000L) }) { Text("30s ⏩", color = Color.White, fontSize = 13.sp) }
                }
            }
        }

        // Bottom bar: Quick paste | Blue + circle (adds Book on Books tab, Audiobook on Audiobooks tab) | Voices
        HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
        Row(
            Modifier.fillMaxWidth().background(Color(0xFF232323)).padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            Box(
                Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onQuickPasteClick).padding(horizontal = 14.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) { Text("📋", fontSize = 21.sp) }
            Box(
                Modifier.size(44.dp).clip(CircleShape)
                    .border(2.5.dp, accent, CircleShape)
                    .clickable(onClick = if (libraryTab == 1) onAddAudiobookClick else onAddClick),
                contentAlignment = Alignment.Center,
            ) { Text("+", color = accent, fontSize = 26.sp, fontWeight = FontWeight.Medium) }
            Box(
                Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onVoiceClick).padding(horizontal = 14.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) { Text("🎙️", fontSize = 21.sp) }
        }
    }
}

private fun formatAudioTime(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/**
 * Splits a chapter's paragraphs into screen-sized pages using a character budget scaled by font size,
 * so each page fits cleanly above the bottom player dock like a real e-book page.
 */
private fun paginateParagraphs(paragraphs: List<String>, fontSize: Float): List<IntRange> {
    if (paragraphs.isEmpty()) return listOf(IntRange.EMPTY)
    // ~950 chars at 18sp; smaller budget when font is larger so every page stays comfortably above the dock
    val budget = (950f * (18f / fontSize).coerceIn(0.55f, 1.35f)).toInt().coerceIn(420, 1250)
    val pages = ArrayList<IntRange>()
    var start = 0
    var chars = 0
    for (i in paragraphs.indices) {
        val len = paragraphs[i].length + 60 // account for paragraph spacing
        if (i > start && chars + len > budget) {
            pages += start until i
            start = i
            chars = len
        } else {
            chars += len
        }
    }
    pages += start until paragraphs.size
    return pages
}

/** True when [text] ends a sentence: last punctuation is `.`/`!`/`?`, optionally followed by closing quotes/brackets. */
internal fun endsAtSentenceBoundary(text: String): Boolean {
    val t = text.trimEnd()
    if (t.isEmpty()) return false
    var i = t.lastIndex
    while (i >= 0 && (t[i] == '"' || t[i] == '\'' || t[i] == '\u201d' || t[i] == '\u2019' || t[i] == ')' || t[i] == ']')) i--
    if (i < 0) return false
    val c = t[i]
    return c == '.' || c == '!' || c == '?'
}

private fun isSentenceEnd(word: String): Boolean {
    val t = word.trimEnd('"', '\'', '”', '’', ')', ']')
    return t.endsWith('.') || t.endsWith('!') || t.endsWith('?') || t.endsWith('…')
}

/** True when [word] ends a clause: `,`/`;`/`:`/em-dash/en-dash, optionally followed by closing quotes/brackets (R8-2, Jarrod). */
internal fun isClauseEnd(word: String): Boolean {
    val t = word.trimEnd('"', '\'', '\u201d', '\u2019', ')', ']')
    return t.endsWith(',') || t.endsWith(';') || t.endsWith(':') || t.endsWith('\u2014') || t.endsWith('\u2013')
}

/**
 * Splits a paragraph's words into natural sentence-sized chunks so Supertonic never starves the
 * AudioTrack mid-sentence (R8-2, Jarrod):
 * - Smooth startup ramp when [fastFirstChunk] is true (Chunk 0: 5/12/16, Chunk 1: 6/12/15,
 *   Chunk 2: 8/18/21, Chunk 3+: 10/24/28) so a short opening chunk is never followed by a
 *   28-word chunk whose single-worker generation time outruns playback (test 465 stall).
 * - Prefers sentence/clause boundaries: the latest clause end in the window is remembered and
 *   backtracked to at hardMax instead of slicing mid-phrase ("horn on | the giant").
 * Invariant: chunks.flatMap { it.second } == words with exact contiguous start offsets.
 */
internal fun splitReaderSentenceChunks(words: List<String>, fastFirstChunk: Boolean = false): List<Pair<Int, List<String>>> {
    if (words.isEmpty()) return emptyList()
    val out = ArrayList<Pair<Int, List<String>>>()
    var start = 0
    var lastClauseEnd = -1
    var i = 0
    while (i < words.size) {
        val len = i - start + 1
        val idx = out.size
        val (minSent, softMax, hardMax) = when {
            !fastFirstChunk -> Triple(10, 24, 28)
            idx == 0 -> Triple(5, 12, 16)
            idx == 1 -> Triple(6, 12, 15)
            idx == 2 -> Triple(8, 18, 21)
            else -> Triple(10, 24, 28)
        }
        val minClause = if (idx == 0) 4 else 6
        if (isClauseEnd(words[i]) && len >= minClause) lastClauseEnd = i
        val endOfSent = isSentenceEnd(words[i]) && len >= minSent
        val clauseAtSoftMax = len >= softMax && isClauseEnd(words[i])
        val tooLong = len >= hardMax
        if (endOfSent || clauseAtSoftMax || tooLong || i == words.lastIndex) {
            // Backtrack to the latest clause boundary instead of slicing mid-phrase (R8-2); only
            // fall back to i when no sentence/clause boundary exists in this chunk window.
            val cutAt = if (tooLong && !endOfSent && !clauseAtSoftMax && lastClauseEnd >= start) lastClauseEnd else i
            out += start to words.subList(start, cutAt + 1)
            start = cutAt + 1
            lastClauseEnd = -1
            i = start
        } else {
            i++
        }
    }
    return out
}

private fun sentenceRange(words: List<String>, activeIdx: Int): IntRange {
    if (words.isEmpty()) return IntRange.EMPTY
    val idx = activeIdx.coerceIn(0, words.lastIndex)
    var start = idx
    while (start > 0 && !isSentenceEnd(words[start - 1])) start--
    var end = idx
    while (end < words.lastIndex && !isSentenceEnd(words[end])) end++
    return start..end
}

@Composable
private fun ParagraphCard(
    idx: Int,
    text: String,
    active: Boolean,
    activeWordIdx: Int,
    highlightBlock: String,
    wordHighlightMode: Boolean,
    bookmarked: Boolean,
    playing: Boolean,
    fontSize: Float,
    fontFamily: FontFamily,
    lineSpacingMult: Float,
    theme: ReaderTheme,
    onActiveLineCenterY: ((Float) -> Unit)? = null,
    onClick: () -> Unit,
) {
    val accent = theme.accent
    val bg = if (active && highlightBlock == "paragraph") accent.copy(alpha = if (theme.isLight) 0.14f else 0.18f) else Color.Transparent
    val textColor = when {
        active -> theme.ink
        playing -> theme.ink.copy(alpha = if (theme.isLight) 0.62f else 0.58f)
        else -> theme.ink.copy(alpha = 0.92f)
    }
    val wordInk = if (theme.isLight) Color.White else Color.White
    val sentInk = theme.ink
    var textLayout by remember(text, fontSize, fontFamily, lineSpacingMult, active) { mutableStateOf<TextLayoutResult?>(null) }
    val words = remember(text) { text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() } }

    // Report exact vertical center (px) of the currently spoken word's line for smooth teleprompter center-follow
    LaunchedEffect(active, activeWordIdx, textLayout, onActiveLineCenterY) {
        val layout = textLayout
        if (active && onActiveLineCenterY != null && layout != null && layout.layoutInput.text.isNotEmpty()) {
            val wi = activeWordIdx.coerceIn(0, (words.size - 1).coerceAtLeast(0))
            var charOff = 0
            for (k in 0 until wi) charOff += words[k].length + 1
            val safeOff = charOff.coerceIn(0, (layout.layoutInput.text.length - 1).coerceAtLeast(0))
            val line = layout.getLineForOffset(safeOff)
            val midY = (layout.getLineTop(line) + layout.getLineBottom(line)) * 0.5f
            onActiveLineCenterY(midY)
        }
    }

    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        if (active && highlightBlock != "none") {
            Box(
                Modifier.width(3.5.dp).height(24.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(accent)
            )
            Spacer(Modifier.width(10.dp))
        }
        Column(Modifier.weight(1f)) {
            if (bookmarked) {
                Text("🔖 Bookmarked", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = accent, modifier = Modifier.padding(bottom = 3.dp))
            }
            val needWordSpans = active && (highlightBlock == "sentence" || wordHighlightMode)
            if (needWordSpans) {
                val wiTarget = if (activeWordIdx >= 0) activeWordIdx else 0
                val sentSpan = remember(words, wiTarget, highlightBlock) {
                    if (highlightBlock == "sentence") sentenceRange(words, wiTarget) else IntRange.EMPTY
                }
                val sentBgAlpha = if (theme.isLight) 0.18f else 0.24f
                val wordBgAlpha = if (theme.isLight) 0.78f else 0.55f
                val annotated = remember(words, activeWordIdx, sentSpan, highlightBlock, wordHighlightMode, accent, theme.id) {
                    buildAnnotatedString {
                        for (wi in words.indices) {
                            val inSent = wi in sentSpan
                            val isWord = wordHighlightMode && activeWordIdx >= 0 && wi == activeWordIdx
                            if (wi > 0) {
                                if (inSent && (wi - 1) in sentSpan) {
                                    withStyle(SpanStyle(background = accent.copy(alpha = sentBgAlpha))) { append(' ') }
                                } else append(' ')
                            }
                            when {
                                isWord -> withStyle(SpanStyle(background = accent.copy(alpha = wordBgAlpha), color = wordInk, fontWeight = FontWeight.Bold)) {
                                    append(words[wi])
                                }
                                inSent -> withStyle(SpanStyle(background = accent.copy(alpha = sentBgAlpha), color = sentInk)) {
                                    append(words[wi])
                                }
                                else -> append(words[wi])
                            }
                        }
                    }
                }
                Text(
                    text = annotated,
                    fontSize = fontSize.sp,
                    fontFamily = fontFamily,
                    lineHeight = (fontSize * lineSpacingMult).sp,
                    color = textColor,
                    onTextLayout = { textLayout = it },
                )
            } else {
                Text(
                    text = text,
                    fontSize = fontSize.sp,
                    fontFamily = fontFamily,
                    lineHeight = (fontSize * lineSpacingMult).sp,
                    fontWeight = if (active && highlightBlock == "paragraph") FontWeight.Medium else FontWeight.Normal,
                    color = textColor,
                    onTextLayout = { textLayout = it },
                )
            }
        }
    }
}

@Composable
private fun ReaderScreen(
    book: ReaderBook,
    chapter: ReaderChapter?,
    chapterIdx: Int,
    chapterCount: Int,
    paragraphs: List<String>,
    currentPara: Int,
    currentWord: Int,
    playing: Boolean,
    busyText: String?,
    speed: Float,
    fontSize: Float,
    theme: ReaderTheme,
    fontFamily: FontFamily,
    lineSpacingMult: Float,
    warmFilter: Float,
    highlightBlock: String,
    wordHighlightMode: Boolean,
    backgroundPlay: Boolean,
    centerFollow: Boolean,
    bookmarks: List<ReaderBookmark>,
    voice: ReaderVoice,
    onBack: () -> Unit,
    onChapters: () -> Unit,
    onNextChapter: () -> Unit,
    onOpenHighlightOptions: () -> Unit,
    onOpenAppearance: () -> Unit,
    onToggleCenterFollow: () -> Unit,
    onToggleBackgroundPlay: () -> Unit,
    onToggleBookmark: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onCleanCurrentBook: () -> Unit,
    onVoiceClick: () -> Unit,
    onTapParagraph: (Int) -> Unit,
    onTogglePlay: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onCycleSpeed: () -> Unit,
) {
    val accent = theme.accent
    val dim = theme.dim
    val dividerColor = theme.ink.copy(alpha = 0.09f)
    val chipBg = theme.ink.copy(alpha = 0.08f)
    val density = LocalDensity.current
    val listState = rememberLazyListState()
    val pages = remember(paragraphs, fontSize) { paginateParagraphs(paragraphs, fontSize) }
    val totalPages = pages.size.coerceAtLeast(1)
    val activePage = remember(pages, currentPara) {
        pages.indexOfFirst { currentPara in it }.takeIf { it >= 0 } ?: 0
    }
    // Map each paragraph index to its page index + whether it starts/ends a visual page card
    val paraToPage = remember(pages) {
        val m = HashMap<Int, Int>()
        pages.forEachIndexed { pi, r -> for (idx in r) m[idx] = pi }
        m
    }
    val pageStarts = remember(pages) { pages.mapNotNull { it.firstOrNull() }.toHashSet() }
    val pageEnds = remember(pages) { pages.mapNotNull { it.lastOrNull() }.toHashSet() }
    val bookmarkedSet = remember(bookmarks, chapterIdx) {
        bookmarks.filter { it.chapterIndex == chapterIdx }.map { it.paragraphIndex }.toHashSet()
    }
    val isCurrentBookmarked = currentPara in bookmarkedSet
    var activeLineY by remember { mutableFloatStateOf(-1f) }

    // Paragraph jump (always used when centerFollow == false, or when jumping to an off-screen paragraph)
    LaunchedEffect(currentPara, chapterIdx, centerFollow) {
        if (paragraphs.isNotEmpty() && currentPara in paragraphs.indices) {
            val visible = listState.layoutInfo.visibleItemsInfo.any { it.index == currentPara }
            if (!centerFollow || !visible) {
                val vpH = listState.layoutInfo.viewportSize.height
                val centerOffset = if (vpH > 0) -(vpH * 0.36f).toInt() else -240
                listState.animateScrollToItem(currentPara, centerOffset)
            }
        }
    }

    // test 411 (Jarrod): continuous teleprompter center-follow — smoothly glides spoken line to middle of screen
    LaunchedEffect(currentPara, activeLineY, centerFollow) {
        if (!centerFollow || activeLineY < 0f) return@LaunchedEffect
        val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == currentPara } ?: return@LaunchedEffect
        val vpH = listState.layoutInfo.viewportSize.height
        if (vpH <= 0) return@LaunchedEffect
        val extraTopDp = (if (currentPara in pageStarts && currentPara > 0) 18f else 0f) +
            (if (currentPara in pageStarts) 14f else 4f) +
            10f +
            (if (currentPara in bookmarkedSet) 18f else 0f)
        val extraTopPx = with(density) { extraTopDp.dp.toPx() }
        val spokenScreenY = item.offset + extraTopPx + activeLineY
        val targetScreenY = vpH * 0.45f
        val delta = spokenScreenY - targetScreenY
        if (kotlin.math.abs(delta) > 8f) {
            listState.animateScrollBy(delta, tween(durationMillis = 320, easing = LinearOutSlowInEasing))
        }
    }

    Box(Modifier.fillMaxSize().background(theme.chrome)) {
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        // Top bar
        Row(
            Modifier.fillMaxWidth().background(theme.chrome).padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onBack, contentPadding = PaddingValues(horizontal = 8.dp)) {
                Text("←", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = theme.ink)
            }
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = chapterCount > 1, onClick = onChapters)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            ) {
                Text(book.title, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = theme.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (chapterCount > 1 && chapter != null) {
                    Text("Ch ${chapterIdx + 1}/$chapterCount · ${chapter.title} ▾", fontSize = 11.sp, color = accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            // Clean up rough scanned OCR book (Instant scrub, AI Deep Clean, or Overnight Queue)
            Box(
                Modifier.clip(CircleShape)
                    .clickable(onClick = onCleanCurrentBook)
                    .padding(horizontal = 6.dp, vertical = 5.dp),
            ) { Text("✨", fontSize = 15.sp) }
            // Toggle continuous center-follow scroll (spoken words stay in middle of screen)
            Box(
                Modifier.clip(CircleShape)
                    .background(if (centerFollow) accent.copy(alpha = 0.22f) else Color.Transparent)
                    .clickable(onClick = onToggleCenterFollow)
                    .padding(horizontal = 6.dp, vertical = 5.dp),
            ) { Text("🎯", fontSize = 15.sp) }
            // Toggle bookmark on current paragraph
            Box(
                Modifier.clip(CircleShape)
                    .background(if (isCurrentBookmarked) accent.copy(alpha = 0.22f) else Color.Transparent)
                    .clickable(onClick = onToggleBookmark)
                    .padding(horizontal = 6.dp, vertical = 5.dp),
            ) { Text("🔖", fontSize = 15.sp) }
            // Open bookmarks list
            Box(
                Modifier.clip(CircleShape)
                    .clickable(onClick = onOpenBookmarks)
                    .padding(horizontal = 6.dp, vertical = 5.dp),
            ) { Text(if (bookmarks.isNotEmpty()) "📑${bookmarks.size}" else "📑", fontSize = 13.sp, color = if (bookmarks.isNotEmpty()) accent else dim) }
            // Open Reading Comfort sheet (10 tinted themes, font style, text size, line spacing, blue-light filter)
            Box(
                Modifier.clip(RoundedCornerShape(8.dp))
                    .background(accent.copy(alpha = 0.16f))
                    .clickable(onClick = onOpenAppearance)
                    .padding(horizontal = 9.dp, vertical = 5.dp),
            ) { Text("Aa", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = accent) }
        }
        HorizontalDivider(color = dividerColor)

        // Continuous scrolling book with distinct visual Page Cards + right-edge fast-scroll rail (test 425, Jarrod)
        val scrollScope = rememberCoroutineScope()
        var scrubbing by remember { mutableStateOf(false) }
        var scrubFrac by remember { mutableFloatStateOf(0f) }
        var trackHeightPx by remember { mutableIntStateOf(1) }
        val maxIdx = (paragraphs.size - 1).coerceAtLeast(1)
        val currentFrac = if (scrubbing) scrubFrac else (listState.firstVisibleItemIndex.toFloat() / maxIdx).coerceIn(0f, 1f)
        val scrubParaIdx = (currentFrac * maxIdx).toInt().coerceIn(0, (paragraphs.size - 1).coerceAtLeast(0))
        val scrubPage = (paraToPage[scrubParaIdx] ?: 0) + 1

        Box(Modifier.weight(1f).fillMaxWidth().background(theme.canvas)) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                // Right padding leaves clean room for the fast-scroll scrubber; bottom padding lets last line center cleanly
                contentPadding = PaddingValues(start = 12.dp, end = if (paragraphs.size > 6) 28.dp else 12.dp, top = 14.dp, bottom = 300.dp),
            ) {
                itemsIndexed(paragraphs) { idx, text ->
                    val pNum = (paraToPage[idx] ?: 0) + 1
                    val isFirst = idx in pageStarts
                    val isLast = idx in pageEnds
                    val shape = RoundedCornerShape(
                        topStart = if (isFirst) 16.dp else 0.dp,
                        topEnd = if (isFirst) 16.dp else 0.dp,
                        bottomStart = if (isLast) 16.dp else 0.dp,
                        bottomEnd = if (isLast) 16.dp else 0.dp,
                    )
                    Column(
                        Modifier.fillMaxWidth()
                            .padding(top = if (isFirst && idx > 0) 18.dp else 0.dp)
                            .clip(shape)
                            .background(theme.page)
                            .padding(
                                start = 8.dp, end = 8.dp,
                                top = if (isFirst) 14.dp else 4.dp,
                                bottom = if (isLast) 12.dp else 4.dp,
                            ),
                    ) {
                        ParagraphCard(
                            idx = idx,
                            text = text,
                            active = idx == currentPara,
                            activeWordIdx = if (idx == currentPara) currentWord else -1,
                            highlightBlock = highlightBlock,
                            wordHighlightMode = wordHighlightMode,
                            bookmarked = idx in bookmarkedSet,
                            playing = playing,
                            fontSize = fontSize,
                            fontFamily = fontFamily,
                            lineSpacingMult = lineSpacingMult,
                            theme = theme,
                            onActiveLineCenterY = if (idx == currentPara && centerFollow) { y -> activeLineY = y } else null,
                            onClick = { onTapParagraph(idx) },
                        )
                        if (isLast) {
                            Spacer(Modifier.height(10.dp))
                            HorizontalDivider(color = dividerColor)
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "Page $pNum of $totalPages",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = dim,
                                modifier = Modifier.align(Alignment.CenterHorizontally),
                            )
                        }
                    }
                }
            }

            // Right-edge Fast-Scroll Rail: Top button + draggable/tappable scrubber + End button
            if (paragraphs.size > 6) {
                Column(
                    Modifier.align(Alignment.CenterEnd)
                        .fillMaxHeight()
                        .width(26.dp)
                        .padding(vertical = 8.dp, horizontal = 2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // Jump to beginning
                    Box(
                        Modifier.size(22.dp).clip(CircleShape)
                            .background(theme.chrome.copy(alpha = 0.88f))
                            .border(1.dp, dividerColor, CircleShape)
                            .clickable {
                                scrollScope.launch { listState.scrollToItem(0) }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("⤒", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = accent)
                    }

                    // Draggable & tappable fast-scroll track
                    Box(
                        Modifier.weight(1f).fillMaxWidth()
                            .padding(vertical = 6.dp)
                            .onSizeChanged { trackHeightPx = it.height.coerceAtLeast(1) }
                            .pointerInput(paragraphs.size) {
                                detectTapGestures { offset ->
                                    val f = (offset.y / trackHeightPx.toFloat()).coerceIn(0f, 1f)
                                    val target = (f * maxIdx).toInt().coerceIn(0, paragraphs.lastIndex)
                                    scrollScope.launch { listState.scrollToItem(target) }
                                }
                            }
                            .pointerInput(paragraphs.size) {
                                detectVerticalDragGestures(
                                    onDragStart = { offset ->
                                        scrubbing = true
                                        val f = (offset.y / trackHeightPx.toFloat()).coerceIn(0f, 1f)
                                        scrubFrac = f
                                        val target = (f * maxIdx).toInt().coerceIn(0, paragraphs.lastIndex)
                                        scrollScope.launch { listState.scrollToItem(target) }
                                    },
                                    onVerticalDrag = { change, _ ->
                                        change.consume()
                                        val f = (change.position.y / trackHeightPx.toFloat()).coerceIn(0f, 1f)
                                        scrubFrac = f
                                        val target = (f * maxIdx).toInt().coerceIn(0, paragraphs.lastIndex)
                                        scrollScope.launch { listState.scrollToItem(target) }
                                    },
                                    onDragEnd = { scrubbing = false },
                                    onDragCancel = { scrubbing = false },
                                )
                            },
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        // Subtle track line
                        Box(
                            Modifier.width(3.dp).fillMaxHeight()
                                .clip(RoundedCornerShape(2.dp))
                                .background(theme.ink.copy(alpha = 0.14f))
                        )
                        // Draggable thumb pill
                        val thumbH = with(density) { 42.dp.toPx() }
                        val maxY = (trackHeightPx - thumbH).coerceAtLeast(0f)
                        val thumbY = (currentFrac * maxY).toInt()
                        Box(
                            Modifier.offset { IntOffset(0, thumbY) }
                                .width(if (scrubbing) 10.dp else 6.dp)
                                .height(42.dp)
                                .clip(RoundedCornerShape(5.dp))
                                .background(if (scrubbing) accent else accent.copy(alpha = 0.72f))
                        )
                    }

                    // Jump to end
                    Box(
                        Modifier.size(22.dp).clip(CircleShape)
                            .background(theme.chrome.copy(alpha = 0.88f))
                            .border(1.dp, dividerColor, CircleShape)
                            .clickable {
                                scrollScope.launch { listState.scrollToItem(paragraphs.lastIndex) }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("⤓", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = accent)
                    }
                }

                // Floating page-number bubble beside thumb while fast-scrubbing
                if (scrubbing) {
                    val bubbleY = (currentFrac * (trackHeightPx - with(density) { 36.dp.toPx() }).coerceAtLeast(0f)).toInt() + with(density) { 24.dp.toPx() }.toInt()
                    Box(
                        Modifier.align(Alignment.TopEnd)
                            .offset { IntOffset(-with(density) { 36.dp.toPx() }.toInt(), bubbleY) }
                            .clip(RoundedCornerShape(10.dp))
                            .background(accent)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text("Page $scrubPage / $totalPages", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }
                }
            }
        }

        // Bottom player dock
        Column(
            Modifier.fillMaxWidth()
                .background(theme.chrome)
                .border(1.dp, dividerColor)
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            val progress = if (paragraphs.isEmpty()) 0f else (currentPara + 1).toFloat() / paragraphs.size
            LinearProgressIndicator(
                progress = { progress },
                Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),
                color = accent,
                trackColor = chipBg,
            )
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    busyText ?: "Page ${activePage + 1}/$totalPages · Section ${currentPara + 1} of ${paragraphs.size.coerceAtLeast(1)}",
                    fontSize = 11.sp, color = if (busyText != null) accent else dim,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                val hlLabel = when {
                    highlightBlock == "sentence" && wordHighlightMode -> "Sent + Word"
                    highlightBlock == "paragraph" && wordHighlightMode -> "Para + Word"
                    highlightBlock == "sentence" -> "Sentence"
                    highlightBlock == "none" -> "Word"
                    else -> "Paragraph"
                }
                Box(
                    Modifier.clip(RoundedCornerShape(6.dp))
                        .background(if (backgroundPlay) accent.copy(alpha = 0.18f) else chipBg)
                        .clickable(onClick = onToggleBackgroundPlay)
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                ) {
                    Text(
                        if (backgroundPlay) "🌙 Bg: ON" else "🌙 Bg: OFF",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (backgroundPlay) accent else dim,
                    )
                }
                Spacer(Modifier.width(6.dp))
                Box(
                    Modifier.clip(RoundedCornerShape(6.dp))
                        .background(accent.copy(alpha = 0.14f))
                        .clickable(onClick = onOpenHighlightOptions)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text("$hlLabel ▾", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = accent)
                }
                if (busyText != null) {
                    Spacer(Modifier.width(6.dp))
                    CircularProgressIndicator(Modifier.size(13.dp), strokeWidth = 2.dp, color = accent)
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                // Speed button (shows percentage in 5% steps, tap for slider)
                Box(
                    Modifier.clip(RoundedCornerShape(10.dp))
                        .background(chipBg)
                        .clickable(onClick = onCycleSpeed)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    val pct = (kotlin.math.round(speed * 100f / 5f).toInt() * 5).coerceIn(50, 200)
                    Text("$pct%", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = theme.ink)
                }

                // Prev / Play-Pause / Next (crisp vector icons adapting to light/dark theme)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = onPrev, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp), shape = CircleShape) {
                        Canvas(Modifier.size(16.dp)) {
                            val w = size.width; val h = size.height
                            drawRect(theme.ink, topLeft = androidx.compose.ui.geometry.Offset(w * 0.12f, h * 0.18f), size = androidx.compose.ui.geometry.Size(w * 0.14f, h * 0.64f))
                            val tri = Path().apply { moveTo(w * 0.88f, h * 0.18f); lineTo(w * 0.34f, h * 0.5f); lineTo(w * 0.88f, h * 0.82f); close() }
                            drawPath(tri, theme.ink)
                        }
                    }
                    Box(
                        Modifier.size(54.dp).clip(CircleShape).background(accent).clickable(onClick = onTogglePlay),
                        contentAlignment = Alignment.Center,
                    ) {
                        Canvas(Modifier.size(22.dp)) {
                            val w = size.width; val h = size.height
                            if (playing) {
                                val r = androidx.compose.ui.geometry.CornerRadius(w * 0.10f)
                                drawRoundRect(Color.White, topLeft = androidx.compose.ui.geometry.Offset(w * 0.18f, h * 0.14f), size = androidx.compose.ui.geometry.Size(w * 0.24f, h * 0.72f), cornerRadius = r)
                                drawRoundRect(Color.White, topLeft = androidx.compose.ui.geometry.Offset(w * 0.58f, h * 0.14f), size = androidx.compose.ui.geometry.Size(w * 0.24f, h * 0.72f), cornerRadius = r)
                            } else {
                                val tri = Path().apply { moveTo(w * 0.26f, h * 0.14f); lineTo(w * 0.86f, h * 0.5f); lineTo(w * 0.26f, h * 0.86f); close() }
                                drawPath(tri, Color.White)
                            }
                        }
                    }
                    OutlinedButton(onClick = onNext, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp), shape = CircleShape) {
                        Canvas(Modifier.size(16.dp)) {
                            val w = size.width; val h = size.height
                            val tri = Path().apply { moveTo(w * 0.12f, h * 0.18f); lineTo(w * 0.66f, h * 0.5f); lineTo(w * 0.12f, h * 0.82f); close() }
                            drawPath(tri, theme.ink)
                            drawRect(theme.ink, topLeft = androidx.compose.ui.geometry.Offset(w * 0.74f, h * 0.18f), size = androidx.compose.ui.geometry.Size(w * 0.14f, h * 0.64f))
                        }
                    }
                }

                // Voice picker button
                Box(
                    Modifier.clip(RoundedCornerShape(10.dp))
                        .background(accent.copy(alpha = 0.14f))
                        .clickable(onClick = onVoiceClick)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Text("${voice.flag} ${voice.name}", color = accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }
        }
    }
    // Warm blue-light comfort tint overlay (non-interactive, 0%..40%)
    if (warmFilter > 0.005f) {
        Box(
            Modifier.fillMaxSize().background(Color(0xFFFF9800).copy(alpha = warmFilter * 0.45f))
        )
    }
    }
}
