// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Open Reader (test 404, Jarrod): NaturalReader-style offline book & text reader inside O-Board.
 * Supports EPUB, DOCX, TXT, MD, HTML, and pasted text, powered by local Kokoro (all 28 English voices)
 * and Zonos (all 10 English voices + cloned voices) ranked best-to-worst, with live paragraph highlighting,
 * auto-scroll, gapless look-ahead playback, speed control, and saved reading progress.
 */
class BookReaderActivity : ComponentActivity() {
    companion object {
        const val EXTRA_TEXT = "text"
        private const val PREFS = "open_reader"
        private val SPEEDS = listOf(0.75f, 0.9f, 1.0f, 1.15f, 1.3f, 1.5f, 1.75f, 2.0f)
    }

    private val speaker = ReaderSpeaker()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val incomingText = intent.getStringExtra(EXTRA_TEXT)?.trim().orEmpty()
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
                    OpenReaderApp(speaker, accent, incomingText)
                }
            }
        }
    }

    override fun onDestroy() {
        speaker.stop()
        if (isFinishing) ZonosTts.stop()
        super.onDestroy()
    }
}

/** Voice selection descriptor uniting Kokoro, Zonos, and user-cloned Zonos voices. */
private data class ReaderVoice(
    val engine: String, // "kokoro" or "zonos"
    val id: String,
    val name: String,
    val flag: String,
    val female: Boolean,
    val rankLabel: String,
    val about: String,
    val kokoro: KokoroTts.Voice? = null,
    val zonos: ZonosTts.Voice? = null,
)

private fun allKokoroVoices(): List<ReaderVoice> = KokoroTts.VOICES.map { v ->
    ReaderVoice(
        engine = TextToSpeechActivity.KOKORO,
        id = v.id,
        name = v.name,
        flag = if (v.british) "🇬🇧" else "🇺🇸",
        female = v.female,
        rankLabel = v.grade.ifBlank { "—" },
        about = v.about,
        kokoro = v,
    )
}

private fun allZonosVoices(ctx: Context): List<ReaderVoice> {
    val cloned = VoiceClones.list(ctx).map { v ->
        ReaderVoice(TextToSpeechActivity.ZONOS, "z_${v.id}", v.name, v.flag, v.female, "Yours", v.about, zonos = v)
    }
    val builtIn = ZonosTts.VOICES.mapIndexed { idx, v ->
        ReaderVoice(TextToSpeechActivity.ZONOS, "z_${v.id}", v.name, v.flag, v.female, "#${idx + 1}", v.about, zonos = v)
    }
    return cloned + builtIn
}

/**
 * Paragraph-by-paragraph offline TTS playback engine with Kokoro look-ahead prefetching
 * and Zonos real-time PCM streaming. Runs strictly off the UI thread.
 */
private class ReaderSpeaker {
    private val gen = AtomicInteger(0)
    @Volatile private var track: AudioTrack? = null
    @Volatile private var worker: Thread? = null

    fun stop() {
        gen.incrementAndGet()
        val t = track
        track = null
        runCatching { t?.pause(); t?.flush(); t?.stop(); t?.release() }
        worker?.interrupt()
        worker = null
    }

    fun start(
        ctx: Context,
        paragraphs: List<String>,
        startIndex: Int,
        voice: ReaderVoice,
        speed: Float,
        onParagraph: (Int) -> Unit,
        onBusy: (String?) -> Unit,
        onFinishedChapter: () -> Unit,
        onError: (String) -> Unit,
    ) {
        stop()
        val myGen = gen.incrementAndGet()
        val app = ctx.applicationContext
        val t = Thread({
            var nextCacheIdx = -1
            var nextCacheSamples: FloatArray? = null
            var prefetchThread: Thread? = null
            try {
                val rate = if (voice.engine == TextToSpeechActivity.ZONOS) ZonosTts.RATE else KokoroTts.RATE
                val minBuf = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
                val at = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(rate)
                            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(maxOf(minBuf, rate * 4 / 2))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                if (gen.get() != myGen) { at.release(); return@Thread }
                track = at
                at.play()

                var idx = startIndex.coerceIn(0, (paragraphs.size - 1).coerceAtLeast(0))
                while (idx < paragraphs.size && gen.get() == myGen) {
                    val text = paragraphs[idx].trim()
                    if (text.isEmpty()) { idx++; continue }
                    onParagraph(idx)

                    if (voice.engine == TextToSpeechActivity.KOKORO) {
                        val kv = voice.kokoro ?: throw IllegalStateException("Voice not found")
                        var samples: FloatArray? = null
                        if (nextCacheIdx == idx && nextCacheSamples != null) {
                            samples = nextCacheSamples
                            nextCacheIdx = -1; nextCacheSamples = null
                        } else {
                            prefetchThread?.join(5000)
                            if (nextCacheIdx == idx && nextCacheSamples != null) {
                                samples = nextCacheSamples
                                nextCacheIdx = -1; nextCacheSamples = null
                            }
                        }
                        if (samples == null) {
                            onBusy("Generating audio…")
                            val eng = KokoroTts.engine(app, kv)
                            val prepared = Pronounce.prepare(text, KokoroTts.knownWords(app, kv))
                            if (gen.get() != myGen) return@Thread
                            samples = eng.generate(prepared, sid = kv.sid, speed = speed).samples
                        }
                        onBusy(null)

                        // Prefetch next paragraph in the background while current one plays!
                        val nextIdx = idx + 1
                        if (nextIdx < paragraphs.size && gen.get() == myGen) {
                            val nextText = paragraphs[nextIdx].trim()
                            if (nextText.isNotEmpty()) {
                                nextCacheIdx = -1; nextCacheSamples = null
                                prefetchThread = Thread({
                                    runCatching {
                                        if (gen.get() != myGen) return@runCatching
                                        val eng = KokoroTts.engine(app, kv)
                                        val prep = Pronounce.prepare(nextText, KokoroTts.knownWords(app, kv))
                                        if (gen.get() != myGen) return@runCatching
                                        val s = eng.generate(prep, sid = kv.sid, speed = speed).samples
                                        if (gen.get() == myGen) { nextCacheSamples = s; nextCacheIdx = nextIdx }
                                    }
                                }, "reader-prefetch").apply { isDaemon = true; start() }
                            }
                        }

                        if (samples != null && samples.isNotEmpty()) {
                            writeSamples(at, samples, myGen)
                            // Short natural pause between paragraphs (~280 ms)
                            if (gen.get() == myGen && idx + 1 < paragraphs.size) {
                                writeSamples(at, FloatArray((rate * 0.28f).toInt()), myGen)
                            }
                        }
                    } else {
                        val zv = voice.zonos ?: throw IllegalStateException("Voice not found")
                        onBusy("Starting Zonos…")
                        // Continuous 5%-step speaking_rate mapping (natural pace ~15.0 bytes/s at 100%)
                        val zRate = if (kotlin.math.abs(speed - 1.0f) < 0.01f) null else (15.0 * speed).coerceIn(7.5, 30.0)
                        var gotFirst = false
                        ZonosTts.speak(app, text, zv, zRate, { gen.get() != myGen }) { chunk ->
                            if (!gotFirst) { gotFirst = true; onBusy(null) }
                            writeSamples(at, chunk, myGen)
                        }
                        onBusy(null)
                        if (gen.get() == myGen && idx + 1 < paragraphs.size) {
                            writeSamples(at, FloatArray((rate * 0.28f).toInt()), myGen)
                        }
                    }
                    idx++
                }
                if (gen.get() == myGen) {
                    onBusy(null)
                    onFinishedChapter()
                }
            } catch (_: InterruptedException) {
                // clean stop
            } catch (e: Exception) {
                if (gen.get() == myGen) {
                    onBusy(null)
                    onError(e.message ?: "Could not read aloud")
                }
            } finally {
                prefetchThread?.interrupt()
                if (gen.get() == myGen) {
                    val cur = track
                    track = null
                    runCatching { cur?.stop(); cur?.release() }
                }
            }
        }, "open-reader-tts").apply { isDaemon = true; start() }
        worker = t
    }

    private fun writeSamples(at: AudioTrack, samples: FloatArray, myGen: Int) {
        var pos = 0
        val chunk = 4096
        while (pos < samples.size && gen.get() == myGen) {
            val n = minOf(chunk, samples.size - pos)
            val w = at.write(samples, pos, n, AudioTrack.WRITE_BLOCKING)
            if (w <= 0) break
            pos += w
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OpenReaderApp(speaker: ReaderSpeaker, accent: Color, incomingText: String) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { ctx.getSharedPreferences("open_reader", Context.MODE_PRIVATE) }

    var books by remember { mutableStateOf(BookReaderStore.list(ctx)) }
    var activeBook by remember { mutableStateOf<ReaderBook?>(null) }
    var chapters by remember { mutableStateOf<List<ReaderChapter>>(emptyList()) }
    var chapterIdx by remember { mutableIntStateOf(0) }
    var paraIdx by remember { mutableIntStateOf(0) }

    var playing by remember { mutableStateOf(false) }
    var busyText by remember { mutableStateOf<String?>(null) }
    var speed by remember { mutableFloatStateOf(prefs.getFloat("speed", 1.0f)) }
    var fontSize by remember { mutableFloatStateOf(prefs.getFloat("font_size", 18f)) }

    var kokoroReady by remember { mutableStateOf(KokoroTts.installed(ctx)) }
    var zonosReady by remember { mutableStateOf(ZonosTts.installed(ctx) && ZonosTts.supported(ctx)) }
    val zonosSupported = remember { ZonosTts.supported(ctx) }
    var kokoroList by remember { mutableStateOf(allKokoroVoices()) }
    var zonosList by remember { mutableStateOf(allZonosVoices(ctx)) }

    var selectedVoice by remember {
        val savedId = prefs.getString("voice_id", "") ?: ""
        val all = allKokoroVoices() + allZonosVoices(ctx)
        val initial = all.firstOrNull { it.id == savedId }
            ?: if (ZonosTts.installed(ctx) && ZonosTts.supported(ctx) && !KokoroTts.installed(ctx)) allZonosVoices(ctx).first()
            else allKokoroVoices().first()
        mutableStateOf(initial)
    }

    var showVoicePicker by remember { mutableStateOf(false) }
    var showSpeedDialog by remember { mutableStateOf(false) }
    var showAddSheet by remember { mutableStateOf(false) }
    var showPasteDialog by remember { mutableStateOf(false) }
    var showUrlDialog by remember { mutableStateOf(false) }
    var renamingBook by remember { mutableStateOf<ReaderBook?>(null) }
    var showChaptersDialog by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var downloadingEngine by remember { mutableStateOf<String?>(null) }
    var downloadProgress by remember { mutableFloatStateOf(0f) }

    fun openBook(book: ReaderBook) {
        speaker.stop(); playing = false; busyText = null
        val loaded = BookReaderStore.loadChapters(ctx, book.id)
        chapters = loaded
        chapterIdx = book.chapterIndex.coerceIn(0, (loaded.size - 1).coerceAtLeast(0))
        val chParas = loaded.getOrNull(chapterIdx)?.paragraphs.orEmpty()
        paraIdx = book.paragraphIndex.coerceIn(0, (chParas.size - 1).coerceAtLeast(0))
        activeBook = book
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
        val ready = if (voice.engine == TextToSpeechActivity.ZONOS) zonosReady else kokoroReady
        if (!ready) {
            showVoicePicker = true
            Toast.makeText(ctx, "Download ${if (voice.engine == TextToSpeechActivity.ZONOS) "Zonos" else "Kokoro"} voices first", Toast.LENGTH_SHORT).show()
            return
        }
        chapterIdx = chI
        paraIdx = pI.coerceIn(0, ch.paragraphs.lastIndex)
        playing = true
        activeBook?.let { BookReaderStore.updateProgress(ctx, it.id, chI, paraIdx) }
        speaker.start(
            ctx = ctx,
            paragraphs = ch.paragraphs,
            startIndex = paraIdx,
            voice = voice,
            speed = spd,
            onParagraph = { p ->
                scope.launch(Dispatchers.Main) {
                    paraIdx = p
                    activeBook?.let { b ->
                        withContext(Dispatchers.IO) { BookReaderStore.updateProgress(ctx, b.id, chI, p) }
                    }
                }
            },
            onBusy = { msg -> scope.launch(Dispatchers.Main) { busyText = msg } },
            onFinishedChapter = {
                scope.launch(Dispatchers.Main) {
                    if (chI + 1 < chapters.size) {
                        startReadingFrom(chI + 1, 0, voice, spd)
                    } else {
                        playing = false
                        busyText = null
                    }
                }
            },
            onError = { err ->
                scope.launch(Dispatchers.Main) {
                    playing = false
                    busyText = null
                    Toast.makeText(ctx, err, Toast.LENGTH_LONG).show()
                }
            },
        )
    }

    fun pauseReading() {
        speaker.stop()
        playing = false
        busyText = null
    }

    DisposableEffect(Unit) { onDispose { speaker.stop() } }

    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            importing = true
            scope.launch {
                val res = withContext(Dispatchers.IO) { runCatching { BookReaderStore.importUri(ctx, uri) } }
                importing = false
                res.onSuccess { b ->
                    books = BookReaderStore.list(ctx)
                    openBook(b)
                }.onFailure { e ->
                    Toast.makeText(ctx, e.message ?: "Couldn't open that file", Toast.LENGTH_LONG).show()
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
        // ---- NATURALREADER-STYLE LIBRARY SCREEN ----
        LibraryScreen(
            books = books,
            accent = accent,
            selectedVoice = selectedVoice,
            onVoiceClick = { showVoicePicker = true },
            onAddClick = { showAddSheet = true },
            onQuickPasteClick = { showPasteDialog = true },
            onOpenBook = ::openBook,
            onRenameBook = { renamingBook = it },
            onResetBook = { b ->
                BookReaderStore.updateProgress(ctx, b.id, 0, 0)
                books = BookReaderStore.list(ctx)
            },
            onDeleteBook = { b ->
                BookReaderStore.delete(ctx, b.id)
                books = BookReaderStore.list(ctx)
            },
        )
    } else {
        // ---- READER SCREEN WITH LIVE PARAGRAPH HIGHLIGHTING ----
        val chapter = chapters.getOrNull(chapterIdx)
        val paragraphs = chapter?.paragraphs.orEmpty()
        ReaderScreen(
            book = book,
            chapter = chapter,
            chapterIdx = chapterIdx,
            chapterCount = chapters.size,
            paragraphs = paragraphs,
            currentPara = paraIdx,
            playing = playing,
            busyText = busyText,
            speed = speed,
            fontSize = fontSize,
            accent = accent,
            voice = selectedVoice,
            onBack = { pauseReading(); books = BookReaderStore.list(ctx); activeBook = null },
            onChapters = { if (chapters.size > 1) showChaptersDialog = true },
            onFontDelta = { d ->
                fontSize = (fontSize + d).coerceIn(14f, 28f)
                prefs.edit().putFloat("font_size", fontSize).apply()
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

    // ---- CHAPTERS DIALOG (EPUB) ----
    if (showChaptersDialog) {
        AlertDialog(
            onDismissRequest = { showChaptersDialog = false },
            title = { Text("Chapters (${chapters.size})", fontWeight = FontWeight.Bold) },
            text = {
                LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    itemsIndexed(chapters) { idx, ch ->
                        val active = idx == chapterIdx
                        Row(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (active) accent.copy(alpha = 0.14f) else Color.Transparent)
                                .clickable {
                                    showChaptersDialog = false
                                    chapterIdx = idx; paraIdx = 0
                                    activeBook?.let { BookReaderStore.updateProgress(ctx, it.id, idx, 0) }
                                    if (playing) startReadingFrom(idx, 0)
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "${idx + 1}. ${ch.title}",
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

    // ---- VOICE PICKER DIALOG (ALL KOKORO + ALL ZONOS, BEST -> WORST) ----
    if (showVoicePicker) {
        var tab by remember { mutableStateOf(selectedVoice.engine) }
        val list = if (tab == TextToSpeechActivity.ZONOS) zonosList else kokoroList
        val installed = if (tab == TextToSpeechActivity.ZONOS) zonosReady else kokoroReady
        AlertDialog(
            onDismissRequest = { if (downloadingEngine == null) showVoicePicker = false },
            title = {
                Column {
                    Text("Voices (best → worst)", fontWeight = FontWeight.Bold, fontSize = 19.sp)
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        EnginePill(
                            label = "⚡ Kokoro (${kokoroList.size})",
                            selected = tab == TextToSpeechActivity.KOKORO,
                            accent = accent,
                            modifier = Modifier.weight(1f),
                        ) { tab = TextToSpeechActivity.KOKORO }
                        EnginePill(
                            label = "✨ Zonos (${zonosList.size})",
                            selected = tab == TextToSpeechActivity.ZONOS,
                            accent = accent,
                            modifier = Modifier.weight(1f),
                        ) { tab = TextToSpeechActivity.ZONOS }
                    }
                }
            },
            text = {
                Column(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                    if (!installed) {
                        val sizeMb = ((if (tab == TextToSpeechActivity.ZONOS) ZonosTts.TOTAL_BYTES else KokoroTts.TOTAL_BYTES) / 1_048_576L)
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                .background(accent.copy(alpha = 0.10f)).padding(12.dp)
                        ) {
                            if (tab == TextToSpeechActivity.ZONOS && !zonosSupported) {
                                Text("Zonos needs a newer phone chip (ARMv8.6). Use Kokoro on this device.", fontSize = 13.sp)
                            } else if (downloadingEngine == tab) {
                                Text("Downloading ${if (tab == TextToSpeechActivity.ZONOS) "Zonos" else "Kokoro"}… ${(downloadProgress * 100).toInt()}%", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                Spacer(Modifier.height(6.dp))
                                LinearProgressIndicator(progress = { downloadProgress }, Modifier.fillMaxWidth(), color = accent)
                            } else {
                                Text("${if (tab == TextToSpeechActivity.ZONOS) "Zonos" else "Kokoro"} voices aren't downloaded yet (~$sizeMb MB, one-time, 100% offline).", fontSize = 13.sp)
                                Spacer(Modifier.height(8.dp))
                                Button(
                                    onClick = {
                                        val eng = tab
                                        downloadingEngine = eng; downloadProgress = 0f
                                        scope.launch {
                                            val err = withContext(Dispatchers.IO) {
                                                runCatching {
                                                    if (eng == TextToSpeechActivity.ZONOS) ZonosTts.download(ctx, { false }) { p -> downloadProgress = p }
                                                    else KokoroTts.download(ctx, { false }) { p -> downloadProgress = p }
                                                }.exceptionOrNull()
                                            }
                                            downloadingEngine = null
                                            kokoroReady = KokoroTts.installed(ctx)
                                            zonosReady = ZonosTts.installed(ctx) && ZonosTts.supported(ctx)
                                            zonosList = allZonosVoices(ctx)
                                            if (err != null) Toast.makeText(ctx, err.message ?: "Download failed", Toast.LENGTH_LONG).show()
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = accent),
                                ) { Text("Download (~$sizeMb MB)") }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    LazyColumn(Modifier.weight(1f, fill = false)) {
                        itemsIndexed(list) { _, v ->
                            val isSel = v.id == selectedVoice.id
                            Row(
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (isSel) accent.copy(alpha = 0.16f) else Color.Transparent)
                                    .clickable {
                                        selectedVoice = v
                                        prefs.edit().putString("voice_id", v.id).apply()
                                        showVoicePicker = false
                                        if (playing) startReadingFrom(chapterIdx, paraIdx, v, speed)
                                    }
                                    .padding(horizontal = 10.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    Modifier.clip(RoundedCornerShape(6.dp))
                                        .background(if (isSel) accent else MaterialTheme.colorScheme.surfaceVariant)
                                        .padding(horizontal = 7.dp, vertical = 3.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        v.rankLabel,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (isSel) Color.White else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
                                    )
                                }
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "${v.flag} ${v.name} ${if (v.female) "♀" else "♂"}",
                                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.SemiBold,
                                        fontSize = 15.sp,
                                    )
                                    Text(
                                        v.about,
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (isSel) Text("✓", color = accent, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton({ if (downloadingEngine == null) showVoicePicker = false }) { Text("Done") } },
        )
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
    accent: Color,
    selectedVoice: ReaderVoice,
    onVoiceClick: () -> Unit,
    onAddClick: () -> Unit,
    onQuickPasteClick: () -> Unit,
    onOpenBook: (ReaderBook) -> Unit,
    onRenameBook: (ReaderBook) -> Unit,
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

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        // Top header: centered "Library <count>", right search + voice icon
        Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
            if (searching) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = query, onValueChange = { query = it },
                        placeholder = { Text("Search library…") }, singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton({ searching = false; query = "" }) { Text("Cancel", color = accent) }
                }
            } else {
                Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.Bottom) {
                    Text("Library", fontSize = 24.sp, fontWeight = FontWeight.Normal, color = Color.White)
                    if (books.isNotEmpty()) {
                        Spacer(Modifier.width(7.dp))
                        Text("${books.size}", fontSize = 13.sp, color = dim, modifier = Modifier.padding(bottom = 3.dp))
                    }
                }
                Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        Modifier.size(34.dp).clip(CircleShape)
                            .border(1.dp, Color.White.copy(alpha = 0.25f), CircleShape)
                            .clickable { searching = true },
                        contentAlignment = Alignment.Center,
                    ) { Text("🔍", fontSize = 14.sp) }
                    Box(
                        Modifier.clip(RoundedCornerShape(8.dp))
                            .background(accent.copy(alpha = 0.16f))
                            .clickable(onClick = onVoiceClick)
                            .padding(horizontal = 9.dp, vertical = 6.dp),
                    ) { Text(selectedVoice.flag, fontSize = 15.sp) }
                }
            }
        }
        HorizontalDivider(color = Color.White.copy(alpha = 0.08f))

        // Library rows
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
                        }
                        Box {
                            Text(
                                "⋮", fontSize = 20.sp, color = dim,
                                modifier = Modifier.clip(CircleShape).clickable { rowMenu = true }.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                            DropdownMenu(rowMenu, { rowMenu = false }) {
                                DropdownMenuItem({ Text("Rename") }, { rowMenu = false; onRenameBook(b) })
                                DropdownMenuItem({ Text("Reset progress") }, { rowMenu = false; onResetBook(b) })
                                DropdownMenuItem({ Text("Delete", color = Color(0xFFFF6B6B)) }, { rowMenu = false; onDeleteBook(b) })
                            }
                        }
                    }
                }
            }
        }

        // Bottom bar (NaturalReader style: Quick paste | Blue + circle | Voices)
        HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
        Row(
            Modifier.fillMaxWidth().background(Color(0xFF232323)).padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            Box(
                Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onQuickPasteClick).padding(horizontal = 18.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) { Text("📋", fontSize = 22.sp) }
            Box(
                Modifier.size(44.dp).clip(CircleShape)
                    .border(2.5.dp, accent, CircleShape)
                    .clickable(onClick = onAddClick),
                contentAlignment = Alignment.Center,
            ) { Text("+", color = accent, fontSize = 26.sp, fontWeight = FontWeight.Medium) }
            Box(
                Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onVoiceClick).padding(horizontal = 14.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) { Text("🎙️", fontSize = 21.sp) }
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
    playing: Boolean,
    busyText: String?,
    speed: Float,
    fontSize: Float,
    accent: Color,
    voice: ReaderVoice,
    onBack: () -> Unit,
    onChapters: () -> Unit,
    onFontDelta: (Float) -> Unit,
    onVoiceClick: () -> Unit,
    onTapParagraph: (Int) -> Unit,
    onTogglePlay: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onCycleSpeed: () -> Unit,
) {
    val dim = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
    val listState = rememberLazyListState()

    // Auto-scroll smoothly whenever the active paragraph advances
    LaunchedEffect(currentPara, chapterIdx) {
        if (paragraphs.isNotEmpty() && currentPara in paragraphs.indices) {
            listState.animateScrollToItem((currentPara - 1).coerceAtLeast(0))
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        // Top bar
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onBack) { Text("←", fontSize = 22.sp, fontWeight = FontWeight.Bold) }
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = chapterCount > 1, onClick = onChapters)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            ) {
                Text(book.title, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (chapterCount > 1 && chapter != null) {
                    Text("Ch ${chapterIdx + 1}/$chapterCount · ${chapter.title} ▾", fontSize = 12.sp, color = accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            TextButton(onClick = { onFontDelta(-2f) }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("A-", fontSize = 14.sp, fontWeight = FontWeight.Bold) }
            TextButton(onClick = { onFontDelta(2f) }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("A+", fontSize = 16.sp, fontWeight = FontWeight.Bold) }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))

        // Highlighted paragraph stream
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            itemsIndexed(paragraphs) { idx, text ->
                val active = idx == currentPara
                val bg = if (active) accent.copy(alpha = 0.16f) else Color.Transparent
                val textColor = when {
                    active -> MaterialTheme.colorScheme.onBackground
                    playing -> MaterialTheme.colorScheme.onBackground.copy(alpha = 0.58f)
                    else -> MaterialTheme.colorScheme.onBackground.copy(alpha = 0.88f)
                }
                Row(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(bg)
                        .clickable { onTapParagraph(idx) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    if (active) {
                        Box(
                            Modifier.width(3.5.dp).height(24.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(accent)
                        )
                        Spacer(Modifier.width(10.dp))
                    }
                    Text(
                        text = text,
                        fontSize = fontSize.sp,
                        lineHeight = (fontSize * 1.52f).sp,
                        fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                        color = textColor,
                    )
                }
            }
        }

        // Bottom player dock
        Column(
            Modifier.fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            val progress = if (paragraphs.isEmpty()) 0f else (currentPara + 1).toFloat() / paragraphs.size
            LinearProgressIndicator(progress = { progress }, Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)), color = accent)
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    busyText ?: "Section ${currentPara + 1} of ${paragraphs.size.coerceAtLeast(1)} · Tap any paragraph to jump",
                    fontSize = 11.sp, color = if (busyText != null) accent else dim,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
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
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable(onClick = onCycleSpeed)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    val pct = (kotlin.math.round(speed * 100f / 5f).toInt() * 5).coerceIn(50, 200)
                    Text("$pct%", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }

                // Prev / Play-Pause / Next
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = onPrev, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp), shape = CircleShape) {
                        Text("⏮", fontSize = 18.sp)
                    }
                    Box(
                        Modifier.size(54.dp).clip(CircleShape).background(accent).clickable(onClick = onTogglePlay),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(if (playing) "⏸" else "▶", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(onClick = onNext, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp), shape = CircleShape) {
                        Text("⏭", fontSize = 18.sp)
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
}
