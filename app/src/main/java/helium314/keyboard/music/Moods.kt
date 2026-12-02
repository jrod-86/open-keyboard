// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.music

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.sqrt

/** How a song sounds, measured on the phone (test 299). */
data class Feel(
    val bpm: Float,      // tempo
    val lufs: Float,     // how loud it was made (loud = usually energetic)
    val density: Float,  // beats a second
    val steady: Float,   // 0..1, how regular the beat is (dance-ability)
    val bright: Float,   // share of treble: sharp/bright vs mellow
    val bass: Float,     // share of bass
    val dyn: Float,      // how much the loudness moves around
)

/** A song placed on the mood map: every value 0..1, compared with the rest of your library. */
class Placed(val song: Song, val energy: Float, val dance: Float, val bright: Float, val tempo: Float, val happy: Float, val group: String,
    /** test 305: how well the AI listener thinks the song fits each mood (0..1 within your library, by mood id), null if not listened yet */
    val ai: Map<String, Float>? = null,
    /** test 305: genre and mood words from MusicBrainz (artist and song) */
    val tags: String = "")

/** One mood tile. Targets are 0..1 on the mood map; a negative number means "don't care". */
class Mood(
    val id: String, val emoji: String, val name: String, val color: Long,
    val energy: Float, val dance: Float = -1f, val happy: Float = -1f, val tempo: Float = -1f, val bright: Float = -1f,
    val likes: Set<String> = emptySet(), val avoids: Set<String> = emptySet(),
    /** test 305: when not empty, only songs of these genres (songs with no known genre still count) */
    val only: Set<String> = emptySet(),
    /** test 305: tag words that mean a song suits this mood */
    val words: Set<String> = emptySet(),
)

/**
 * Open Waves test 299 (Jarrod): Moods. Every song is listened to once on the phone (tempo, energy, brightness, how steady
 * the beat is), genres come from the music files and from MusicBrainz, and each mood picks the songs that fit,
 * in an order that flows. Nothing is made up: the 4B writing model only turns "how are you feeling" into mood settings.
 */
object Moods {
    val all = listOf(
        Mood("relax", "😌", "Relax", 0xFF5B8DEF, energy = 0.2f, dance = 0.35f, bright = 0.35f, likes = setOf("Ambient", "Folk", "Jazz", "Indie", "R&B"),
            avoids = setOf("Metal", "Punk", "Dance"), words = setOf("chill", "mellow", "relax", "calm", "soft", "chillout", "easy listening", "laid-back", "acoustic")),
        Mood("sleep", "🌙", "Sleep", 0xFF3B3F8F, energy = 0.05f, dance = 0.15f, tempo = 0.15f, bright = 0.2f, likes = setOf("Ambient", "Classical"),
            avoids = setOf("Metal", "Punk", "Dance", "Hip-hop", "Rock", "Latin", "Reggae"), words = setOf("sleep", "ambient", "lullaby", "calm", "peaceful", "meditation", "piano", "drone")),
        Mood("focus", "🎯", "Focus", 0xFF2E9E8F, energy = 0.35f, dance = 0.45f, likes = setOf("Classical", "Ambient", "Electronic", "Jazz", "Soundtrack"),
            avoids = setOf("Metal", "Punk"), words = setOf("instrumental", "study", "lo-fi", "lofi", "downtempo", "post-rock", "minimal", "ambient", "soundtrack")),
        Mood("happy", "☀️", "Happy", 0xFFF2A93B, energy = 0.65f, happy = 0.9f, dance = 0.65f, likes = setOf("Pop", "Reggae", "Funk & Soul", "Country", "Latin"),
            avoids = setOf("Metal", "Blues"), words = setOf("happy", "uplifting", "feel good", "cheerful", "fun", "summer", "sunshine", "upbeat")),
        Mood("workout", "💪", "Workout", 0xFFE0533D, energy = 0.92f, dance = 0.8f, tempo = 0.85f, likes = setOf("Hip-hop", "Dance", "Rock", "Electronic", "Metal"),
            avoids = setOf("Classical", "Ambient", "Folk", "Jazz", "Blues"), words = setOf("energetic", "workout", "aggressive", "hard", "edm", "trap", "pump")),
        Mood("party", "🎉", "Party", 0xFFD9459B, energy = 0.82f, dance = 0.95f, happy = 0.75f, likes = setOf("Dance", "Pop", "Hip-hop", "Latin", "Electronic"),
            avoids = setOf("Classical", "Ambient", "Folk", "Metal", "Blues", "Soundtrack"), words = setOf("party", "dance", "club", "disco", "house", "edm", "danceable")),
        Mood("rainy", "🌧️", "Rainy day", 0xFF5E7390, energy = 0.3f, happy = 0.2f, bright = 0.3f, likes = setOf("Indie", "Folk", "Jazz", "Blues", "R&B"),
            avoids = setOf("Dance", "Metal", "Latin", "Reggae"), words = setOf("sad", "melancholic", "melancholy", "depressing", "emotional", "heartbreak", "moody", "dark", "lonely")),
        Mood("romance", "❤️", "Romance", 0xFFC2416B, energy = 0.32f, dance = 0.45f, happy = 0.5f, likes = setOf("R&B", "Funk & Soul", "Jazz", "Pop"),
            avoids = setOf("Metal", "Punk", "Hip-hop"), words = setOf("romantic", "love", "sensual", "sexy", "ballad", "slow jam", "soul")),
        Mood("driving", "🚗", "Driving", 0xFF3A8F4E, energy = 0.7f, dance = 0.6f, tempo = 0.6f, likes = setOf("Rock", "Pop", "Country", "Electronic", "Indie"),
            avoids = setOf("Classical", "Ambient"), words = setOf("driving", "road", "classic rock", "upbeat", "anthem", "arena rock")),
        Mood("heavy", "🤘", "Heavy", 0xFF4A4A4A, energy = 0.97f, bright = 0.85f, likes = setOf("Metal", "Rock", "Punk"), only = setOf("Metal", "Rock", "Punk"),
            words = setOf("metal", "heavy", "hard rock", "aggressive", "thrash", "hardcore", "grunge", "screamo")),
    )
    fun byId(id: String) = all.firstOrNull { it.id == id }

    /** The mood to suggest right now (time of day). */
    fun suggestion(hour: Int): Pair<String, Mood> = when (hour) {
        in 5..9 -> "☀️ Wake up" to byId("happy")!!
        in 10..16 -> "🎯 Get things done" to byId("focus")!!
        in 17..20 -> "😌 Unwind" to byId("relax")!!
        else -> "🌙 Wind down" to byId("sleep")!!
    }

    // ---- genres: messy tags tidied into clean, high-precision groups (test 396 overhaul) ----
    val groups = listOf("Rock", "Metal", "Punk", "Pop", "Hip-hop", "Dance", "Electronic", "R&B", "Funk & Soul", "Jazz", "Blues",
        "Country", "Folk", "Indie", "Classical", "Ambient", "Soundtrack", "Reggae", "Latin", "World")

    /**
     * Exact & multi-word genre rules. Ordered so compound genres (e.g. "rap rock", "garage rock", "rock opera",
     * "acoustic rock", "jazz rap", "country pop") always win over loose single-word fallbacks.
     */
    private val rules = listOf(
        "Metal" to listOf(
            "metal", "heavy metal", "metalcore", "deathcore", "djent", "grindcore", "thrash", "thrash metal",
            "doom metal", "nu metal", "nu-metal", "rap metal", "funk metal", "folk metal", "glam metal", "hair metal",
            "power metal", "progressive metal", "prog metal", "symphonic metal", "melodic death metal",
            "death metal", "black metal", "sludge metal", "groove metal", "speed metal", "industrial metal",
            "gothic metal", "alternative metal", "alt metal", "stoner metal", "viking metal", "post-metal", "post metal",
            "melodic metalcore", "christian metal", "crossover thrash"
        ),
        "Punk" to listOf(
            "punk", "punk rock", "hardcore punk", "pop punk", "post-punk", "post punk", "emo", "skate punk",
            "melodic hardcore", "crust punk", "anarcho-punk", "ska punk", "horror punk", "street punk",
            "celtic punk", "folk punk", "dance-punk", "dance punk", "screamo", "midwest emo", "garage punk"
        ),
        "Hip-hop" to listOf(
            "hip hop", "hip-hop", "hiphop", "rap", "gangsta rap", "boom bap", "g-funk", "g funk",
            "trap", "trap music", "drill", "uk drill", "grime", "east coast hip hop", "west coast hip hop",
            "southern hip hop", "conscious hip hop", "hardcore hip hop", "pop rap", "jazz rap", "cloud rap",
            "emo rap", "mumble rap", "dirty south", "crunk", "hyphy", "chopped and screwed",
            "old school hip hop", "golden age hip hop", "alternative hip hop", "underground hip hop",
            "experimental hip hop", "political hip hop", "uk hip hop", "australian hip hop", "aussie hip hop",
            "french hip hop", "latin hip hop", "lo-fi hip hop", "lofi hip hop", "southern rap",
            "east coast rap", "west coast rap", "hardcore rap", "melodic rap"
        ),
        "Dance" to listOf(
            "dance", "dance music", "electronic dance music", "electronic dance", "club music", "club dance",
            "house", "vocal house", "deep house", "electro house", "progressive house", "tropical house",
            "tech house", "melodic house", "acid house", "chicago house", "french house", "funky house",
            "hip house", "slap house", "future house", "bass house", "edm", "future bass", "big room",
            "techno", "minimal techno", "detroit techno", "acid techno", "dub techno",
            "trance", "psytrance", "progressive trance", "uplifting trance", "vocal trance",
            "disco", "nu-disco", "nu disco", "italo-disco", "italo disco",
            "drum and bass", "drum & bass", "dnb",
            "liquid dnb", "liquid funk", "jungle", "uk garage", "speed garage", "2-step", "2 step",
            "eurodance", "hardstyle", "hardcore techno", "happy hardcore", "gabber",
            "breakbeat", "big beat", "hands up", "melbourne bounce"
        ),
        "Electronic" to listOf(
            "electronic", "electro", "synthwave", "retrowave", "vaporwave", "idm", "downtempo",
            "trip hop", "trip-hop", "chillout", "chillwave", "lo-fi", "lofi", "electronica",
            "indietronica", "indie electronic", "ambient techno", "future garage", "darkwave", "coldwave",
            "ebm", "industrial", "electro-industrial", "glitch", "glitch hop", "electro swing",
            "uk bass", "leftfield", "folktronica", "experimental electronic", "chiptune", "bitpop",
            "dubstep", "brostep", "melodic dubstep", "electronic rock"
        ),
        "R&B" to listOf(
            "r&b", "rnb", "r and b", "rhythm and blues", "contemporary r&b", "alternative r&b",
            "alt r&b", "alt-r&b", "neo soul", "neo-soul", "new jack swing", "quiet storm",
            "hip hop soul", "trap soul", "pbr&b", "urban contemporary", "slow jam", "slow jams"
        ),
        "Funk & Soul" to listOf(
            "soul", "funk", "motown", "gospel", "northern soul", "disco funk", "classic soul",
            "southern soul", "blue-eyed soul", "blue eyed soul", "psychedelic soul", "p-funk", "p funk",
            "boogie", "funk soul", "soul funk", "funk rock", "deep funk", "latin soul", "philadelphia soul",
            "philly soul", "memphis soul"
        ),
        "Jazz" to listOf(
            "jazz", "swing", "bebop", "hard bop", "cool jazz", "modal jazz", "free jazz",
            "bossa nova", "smooth jazz", "big band", "jazz fusion", "acid jazz", "nu jazz",
            "vocal jazz", "gypsy jazz", "soul jazz", "contemporary jazz", "dixieland", "ragtime",
            "jazz funk", "latin jazz"
        ),
        "Blues" to listOf(
            "blues", "delta blues", "chicago blues", "electric blues", "acoustic blues",
            "country blues", "texas blues", "piedmont blues", "jump blues", "soul blues",
            "modern blues", "british blues"
        ),
        "Country" to listOf(
            "country", "country pop", "country rock", "bluegrass", "americana", "honky tonk",
            "outlaw country", "nashville", "nashville sound", "alt-country", "alt country",
            "alternative country", "contemporary country", "bro-country", "bro country",
            "country rap", "country folk", "neotraditional country", "red dirt", "western swing",
            "classic country"
        ),
        "Folk" to listOf(
            "folk", "singer-songwriter", "singer songwriter", "acoustic", "indie folk",
            "contemporary folk", "traditional folk", "american folk", "british folk", "celtic folk",
            "irish folk", "chamber folk", "freak folk", "psychedelic folk", "neofolk", "acoustic folk",
            "anti-folk"
        ),
        "Indie" to listOf(
            "indie", "indie rock", "indie pop", "alternative rock", "alternative", "alt rock",
            "shoegaze", "dream pop", "britpop", "chamber pop", "jangle pop", "twee pop",
            "lo-fi indie", "baroque pop", "art pop", "post-britpop", "slacker rock", "bedroom pop"
        ),
        "Classical" to listOf(
            "classical", "classical crossover", "orchestra", "orchestral", "symphony", "symphonic", "baroque", "opera",
            "chamber music", "modern classical", "contemporary classical", "neoclassical", "neo-classical",
            "romantic classical", "choral", "gregorian chant", "piano solo", "solo piano",
            "string quartet", "concerto", "sonata"
        ),
        "Ambient" to listOf(
            "ambient", "new age", "meditation", "drone", "dark ambient", "space ambient",
            "soundscape", "sleep music", "nature sounds"
        ),
        "Soundtrack" to listOf(
            "soundtrack", "film score", "movie soundtrack", "musical", "video game music",
            "ost", "original soundtrack", "television music", "tv soundtrack", "anime soundtrack",
            "broadway", "show tunes", "stage & screen"
        ),
        "Reggae" to listOf(
            "reggae", "ska", "dancehall", "dub", "roots reggae", "lovers rock", "reggae fusion",
            "rocksteady", "ragga", "reggae rock", "dub poetry", "mento", "calypso", "soca"
        ),
        "Latin" to listOf(
            "latin", "reggaeton", "salsa", "bachata", "cumbia", "samba", "latin pop",
            "merengue", "mariachi", "ranchera", "norteno", "corrido", "banda", "tejano",
            "bolero", "tango", "flamenco", "latin rock", "latin trap", "urbano latino",
            "mpb", "forro", "sertanejo", "pagode", "baile funk", "funk carioca"
        ),
        "Rock" to listOf(
            "rock", "classic rock", "hard rock", "heartland rock", "arena rock", "southern rock",
            "new wave", "glam rock", "prog rock", "progressive rock", "psychedelic rock",
            "grunge", "post-grunge", "post grunge", "garage rock", "rap rock", "rock opera",
            "acoustic rock", "blues rock", "folk rock",
            "stoner rock", "surf rock", "rock and roll", "rock n roll", "rockabilly", "pub rock",
            "art rock", "space rock", "math rock", "noise rock", "post-rock", "post rock",
            "yacht rock", "album rock", "aor", "krautrock", "christian rock",
            "dance rock", "industrial rock", "gothic rock"
        ),
        "Pop" to listOf(
            "pop", "dance pop", "dance-pop", "electropop", "electro-pop", "synthpop", "synth-pop",
            "synth pop", "pop rock", "soft rock", "piano rock", "piano pop", "teen pop", "boy band", "girl group", "bubblegum pop",
            "adult contemporary", "europop", "k-pop", "kpop", "j-pop", "jpop", "c-pop", "cpop",
            "cantopop", "mandopop", "city pop", "hyperpop", "alt-pop", "alt pop", "power pop",
            "sunshine pop", "acoustic pop", "pop soul", "mainstream pop", "uk pop", "australian pop",
            "swedish pop", "nordic pop", "french pop", "schlager", "easy listening"
        ),
        "World" to listOf(
            "world", "world music", "afrobeat", "afrobeats", "afropop", "amapiano", "highlife",
            "celtic", "khmer", "bollywood", "filmi", "bhangra", "arabic", "middle eastern",
            "indian classical", "qawwali", "fado", "chanson", "klezmer", "gamelan", "polka",
            "zydeco", "cajun", "worldbeat"
        ),
    )

    /** Standard ID3v1 numeric genre codes (e.g. "(7)" or "7" -> "hip hop") so old MP3 tags decode cleanly. */
    private val id3v1Genres = mapOf(
        0 to "blues", 1 to "classic rock", 2 to "country", 3 to "dance", 4 to "disco", 5 to "funk",
        6 to "grunge", 7 to "hip hop", 8 to "jazz", 9 to "metal", 10 to "new age", 13 to "pop",
        14 to "r&b", 15 to "rap", 16 to "reggae", 17 to "rock", 18 to "techno", 19 to "industrial",
        20 to "alternative", 21 to "ska", 22 to "death metal", 24 to "soundtrack", 25 to "euro-techno",
        26 to "ambient", 27 to "trip hop", 31 to "trance", 32 to "classical", 35 to "house",
        38 to "gospel", 40 to "alternative rock", 42 to "soul", 43 to "punk", 47 to "hard rock",
        52 to "electronic", 53 to "folk", 54 to "eurodance", 55 to "dream pop", 56 to "southern rock",
        79 to "hard rock", 80 to "folk", 81 to "folk rock", 86 to "latin", 92 to "progressive rock",
        93 to "psychedelic rock", 94 to "symphonic rock", 98 to "easy listening", 121 to "punk rock",
        125 to "dancehall", 127 to "drum and bass", 128 to "club dance", 131 to "indie", 132 to "britpop",
        137 to "heavy metal", 138 to "black metal", 144 to "thrash metal",
    )

    /** Words that are ambiguous inside multi-word tags ("garage rock", "rock opera", "acoustic rock", "full house", "dub techno") and must ONLY match as exact tags or explicit phrases. */
    private val ambiguousWords = setOf(
        "garage", "opera", "club", "house", "world", "acoustic", "dub", "swing", "drill",
        "score", "musical", "drone", "nashville", "alternative", "electro", "electronic",
        "dance", "banda", "boogie", "jungle", "industrial", "meditation", "orchestra",
        "orchestral", "symphony", "symphonic", "choral", "tango", "bolero", "corrido"
    )

    // test 367/396 (Jarrod): O(1) HashMap phrase-first matcher (zero Regexes -> ~15 ms for 2,000+ songs!)
    private fun normTag(s: String): String {
        val trimmed = s.trim()
        // Decode ID3v1 numeric genre tags like "(17)" or "7"
        val numStr = if (trimmed.startsWith("(") && trimmed.endsWith(")")) trimmed.substring(1, trimmed.length - 1) else trimmed
        numStr.toIntOrNull()?.let { code -> return id3v1Genres[code].orEmpty() }
        val sb = StringBuilder(s.length)
        var prevSpace = true
        for (ch in s) {
            val c = ch.lowercaseChar()
            if (c in 'a'..'z' || c in '0'..'9' || c == '&') {
                sb.append(c); prevSpace = false
            } else if (!prevSpace) {
                sb.append(' '); prevSpace = true
            }
        }
        return sb.toString().trimEnd()
    }
    private val exactGenreMap: Map<String, String> = HashMap<String, String>(512).apply {
        for ((g, words) in rules) for (w in words) putIfAbsent(normTag(w), g)
    }
    private val trigramGenreMap: Map<String, String> = HashMap<String, String>(64).apply {
        for ((g, words) in rules) for (w in words) {
            val n = normTag(w)
            if (n.count { it == ' ' } == 2) putIfAbsent(n, g)
        }
    }
    private val bigramGenreMap: Map<String, String> = HashMap<String, String>(256).apply {
        for ((g, words) in rules) for (w in words) {
            val n = normTag(w)
            if (n.count { it == ' ' } == 1) putIfAbsent(n, g)
        }
    }
    private val safeWordGenreMap: Map<String, String> = HashMap<String, String>(128).apply {
        for ((g, words) in rules) for (w in words) {
            val n = normTag(w)
            if (' ' !in n && n !in ambiguousWords) putIfAbsent(n, g)
        }
    }
    private val broadGenres = setOf("Pop", "Rock")
    /** Categories that must never be polluted by borderline/crossover songs (e.g. a Pop song with 1 Hip-hop tag). */
    private val strictGenres = setOf("Hip-hop", "Metal", "Punk", "Classical", "Jazz", "Country", "Reggae", "Latin")
    /** Broader genres a borderline strict-genre crossover can safely fall back to if it has a strong signal there. */
    private val fallbackParentGenres = setOf("Pop", "Rock", "Indie", "Electronic", "R&B")
    private val ignoredArtists = setOf("", "various artists", "various", "unknown artist", "unknown", "soundtrack", "original soundtrack")

    private fun matchTag(raw: String): String? {
        val n = normTag(raw)
        if (n.isEmpty()) return null
        exactGenreMap[n]?.let { return it }
        val words = n.split(' ')
        if (words.size >= 3) {
            for (i in 0 until words.size - 2) {
                trigramGenreMap["${words[i]} ${words[i + 1]} ${words[i + 2]}"]?.let { return it }
            }
        }
        if (words.size >= 2) {
            for (i in 0 until words.size - 1) {
                bigramGenreMap["${words[i]} ${words[i + 1]}"]?.let { return it }
            }
        }
        // English genre compounds put the head genre LAST ("melodic death metal" -> metal, "jazz rap" -> rap, "rap rock" -> rock)
        for (i in words.size - 1 downTo 0) {
            safeWordGenreMap[words[i]]?.let { return it }
        }
        return null
    }

    /**
     * Parses a comma/semicolon/slash-separated tag string (supporting both new "tag:count" and legacy "tag" formats)
     * and adds calibrated per-source votes without synonym double-counting or 1-vote noise pollution.
     */
    private fun voteTags(tags: String, weight: Float, scores: MutableMap<String, Float>) {
        if (tags.isBlank()) return
        val hits = ArrayList<Pair<String, Int>>() // (genre, voteCount or 0 if legacy/unweighted)
        var hasCounts = false
        var maxCount = 0
        var start = 0
        val len = tags.length
        while (start <= len) {
            var end = start
            while (end < len && tags[end] != ',' && tags[end] != ';' && tags[end] != '/') end++
            if (end > start) {
                val token = tags.substring(start, end).trim()
                val colon = token.lastIndexOf(':')
                val count = if (colon > 0) token.substring(colon + 1).trim().toIntOrNull() else null
                val rawTag = if (count != null) token.substring(0, colon) else token
                val g = matchTag(rawTag)
                if (g != null) {
                    val c = count ?: 0
                    if (c > 0) { hasCounts = true; if (c > maxCount) maxCount = c }
                    hits += g to c
                }
            }
            start = end + 1
        }
        if (hits.isEmpty()) return

        // Accumulate per-genre within THIS source using max + small diminishing bonus so 4 synonyms don't 4x-stack
        val localBest = HashMap<String, Float>()
        val localExtra = HashMap<String, Float>()
        val logDenom = if (hasCounts) kotlin.math.ln((1 + maxCount).toDouble()).toFloat().coerceAtLeast(1f) else 1f
        for ((idx, pair) in hits.withIndex()) {
            val (g, count) = pair
            // Drop 1-vote noise outliers when strong consensus tags exist in the same source
            if (hasCounts && count in 1..1 && maxCount >= 5) continue
            val strength = if (hasCounts && count > 0) {
                (kotlin.math.ln((1 + count).toDouble()).toFloat() / logDenom).coerceIn(0.15f, 1f)
            } else {
                // Legacy/file tags: sharper rank decay on matched genres only (non-genre tags already filtered out)
                when (idx) { 0 -> 1.0f; 1 -> 0.72f; 2 -> 0.50f; 3 -> 0.36f; else -> 0.25f }
            }
            val specificity = if (g in broadGenres) 0.92f else 1.0f
            val v = strength * specificity
            val cur = localBest[g] ?: 0f
            if (v > cur) {
                if (cur > 0f) localExtra[g] = (localExtra[g] ?: 0f) + cur * 0.12f
                localBest[g] = v
            } else {
                localExtra[g] = (localExtra[g] ?: 0f) + v * 0.12f
            }
        }
        for ((g, top) in localBest) {
            val bonus = (localExtra[g] ?: 0f).coerceAtMost(top * 0.22f)
            scores[g] = (scores[g] ?: 0f) + weight * (top + bonus)
        }
    }

    /** "pop, country, country pop" -> "Country"; "rap rock" -> "Rock"; "garage rock" -> "Rock". */
    fun group(tags: String): String {
        if (tags.isBlank()) return ""
        val scores = HashMap<String, Float>()
        voteTags(tags, 1f, scores)
        return pickGenre(scores)
    }

    /** Picks the winning genre with a strict purity/margin gate so crossover tracks don't pollute Hip-hop/Metal/etc. */
    private fun pickGenre(scores: Map<String, Float>): String {
        if (scores.isEmpty()) return ""
        var bestKey = ""; var bestVal = 0f
        var secondKey = ""; var secondVal = 0f
        var total = 0f
        for ((k, v) in scores) {
            total += v
            if (v > bestVal) {
                secondKey = bestKey; secondVal = bestVal
                bestKey = k; bestVal = v
            } else if (v > secondVal) {
                secondKey = k; secondVal = v
            }
        }
        if (bestVal < 0.75f) return ""
        if (bestKey in strictGenres && secondVal > 0f) {
            val share = bestVal / total.coerceAtLeast(0.001f)
            val margin = bestVal / secondVal
            if (share < 0.45f || margin < 1.25f) {
                return if (secondKey in fallbackParentGenres && secondVal >= 0.85f) secondKey else ""
            }
        }
        return bestKey
    }

    // ---- what each song sounds like, saved in files/music/feel.json ----
    @Volatile private var feels: ConcurrentHashMap<Long, Feel>? = null
    private fun file(ctx: Context) = File(ctx.filesDir, "music/feel.json")

    fun feels(ctx: Context): Map<Long, Feel> {
        feels?.let { return it }
        val m = ConcurrentHashMap<Long, Feel>()
        runCatching {
            val j = JSONObject(file(ctx).readText())
            j.keys().forEach { k ->
                val a = j.getJSONArray(k)
                m[k.toLong()] = Feel(a.getDouble(0).toFloat(), a.getDouble(1).toFloat(), a.getDouble(2).toFloat(), a.getDouble(3).toFloat(),
                    a.getDouble(4).toFloat(), a.getDouble(5).toFloat(), a.getDouble(6).toFloat())
            }
        }
        return m.also { feels = it }
    }

    // test 310 (Jarrod: the AI listener was slow): writing the whole file after every song got slow with thousands of
    // songs, so it's written at most every 10 seconds, and once more when the scan stops ([flush])
    @Volatile private var lastSave = 0L
    @Volatile private var unsaved = false
    private fun save(ctx: Context) {
        unsaved = true
        if (System.currentTimeMillis() - lastSave < 10_000) return
        flush(ctx)
    }
    @Synchronized fun flush(ctx: Context) {
        if (!unsaved) return
        unsaved = false; lastSave = System.currentTimeMillis()
        val m = feels ?: return
        val j = JSONObject()
        m.forEach { (id, f) -> j.put(id.toString(), JSONArray(listOf(f.bpm, f.lufs, f.density, f.steady, f.bright, f.bass, f.dyn).map { (it * 1000).toInt() / 1000.0 })) }
        runCatching { file(ctx).apply { parentFile?.mkdirs() }.writeText(j.toString()) }
    }

    fun clear(ctx: Context) { (feels(ctx) as ConcurrentHashMap).clear(); file(ctx).delete() }

    /** Listens to one song (reads the whole file) and keeps what it found. False if the file couldn't be read. */
    suspend fun measure(ctx: Context, song: Song): Boolean {
        val map = BeatMap.analyze(ctx, song, needFeel = true) ?: run {
            // unreadable file: remember it, so it isn't tried again and again
            (feels(ctx) as ConcurrentHashMap)[song.id] = Feel(Float.NaN, Float.NaN, 0f, 0f, 0f, 0f, 0f); save(ctx); return false
        }
        (feels(ctx) as ConcurrentHashMap)[song.id] = feelOf(map, song.durationMs)
        save(ctx)
        return true
    }

    internal fun feelOf(m: BeatMap, durationMs: Long): Feel {
        val secs = (durationMs / 1000f).coerceAtLeast(1f)
        // tempo: the most common gap between beats (40 ms steps), folded into 70..170 BPM
        val gaps = (1 until m.beats.size).map { (m.beats[it] - m.beats[it - 1]).toInt() }.filter { it in 250..2000 }
        var bpm = 0f; var steady = 0f
        if (gaps.size >= 8) {
            val hist = HashMap<Int, Int>()
            gaps.forEach { g -> val b = (g + 10) / 20; hist[b] = (hist[b] ?: 0) + 2; hist[b - 1] = (hist[b - 1] ?: 0) + 1; hist[b + 1] = (hist[b + 1] ?: 0) + 1 }
            val gap = hist.maxByOrNull { it.value }!!.key * 20f
            bpm = 60000f / gap
            while (bpm < 70f) bpm *= 2f
            while (bpm >= 170f) bpm /= 2f
            // how many gaps are (close to) a whole number of beats
            steady = gaps.count { g -> val r = g / gap; val n = Math.round(r).coerceAtLeast(1); abs(r - n) < 0.12f * n }.toFloat() / gaps.size
        }
        val lv = m.level
        val mean = if (lv.isEmpty()) 0f else lv.average().toFloat()
        val dyn = if (lv.isEmpty()) 0f else sqrt(lv.map { (it - mean) * (it - mean) }.average()).toFloat()
        return Feel(bpm, if (m.lufs.isNaN()) -14f else m.lufs, m.beats.size / secs, steady,
            if (m.bright.isNaN()) 0.1f else m.bright, if (m.bassShare.isNaN()) 0.3f else m.bassShare, dyn)
    }

    /** Songs still to get ready: not measured yet, or (with the AI listener downloaded) not listened to yet. */
    fun left(ctx: Context, songs: List<Song>): Int {
        val f = feels(ctx); val ai = if (Clap.ready(ctx)) Clap.scores(ctx) else null
        return songs.count { it.id !in f || (ai != null && it.id !in ai) }
    }

    // ---- genres for each song ----
    /**
     * test 366/396 (Jarrod): High-precision multi-source genre classifier. Combines song MusicBrainz tags,
     * artist MusicBrainz tags, and file tags (including ID3v1 numeric codes) with phrase-first matching,
     * vote-count weighting, anti-synonym-stacking, and a purity/margin gate so crossover tracks never
     * pollute strict categories like Hip-hop or Metal.
     */
    fun genres(ctx: Context, songs: List<Song>): Map<Long, String> {
        val out = HashMap<Long, String>()
        val fixes = SongFixer.all(ctx)
        val feelMap = feels(ctx)
        for (s in songs) {
            // test 397 (Jarrod): manual genre set in Edit tags always wins over MusicBrainz
            val manual = fixes[s.id]?.genre?.takeIf { it.isNotBlank() }
            if (manual != null) {
                val exact = groups.firstOrNull { it.equals(manual.trim(), ignoreCase = true) } ?: matchTag(manual) ?: group(manual)
                if (exact.isNotEmpty()) { out[s.id] = exact; continue }
            }
            val scores = HashMap<String, Float>()
            val popGenres = Popularity.known(ctx, s)?.genres.orEmpty()
            val artistTags = ArtistTags.of(ctx, s.artist)
            val hasMb = popGenres.isNotBlank() || artistTags.isNotBlank()
            voteTags(popGenres, 1.5f, scores)   // song-specific MusicBrainz tags
            voteTags(artistTags, 1.3f, scores)  // artist's primary genres
            // File ID3 tags are often broad compilation labels ("Pop"/"Rock"), so let MusicBrainz lead when available
            voteTags(s.genre, if (hasMb) 0.55f else 1.0f, scores)
            var picked = pickGenre(scores)
            // test 397 (Jarrod): chill ballads / mellow grooves by metal-tagged bands (e.g. Incubus "Are You In?", Armored Saint "Take a Turn") shouldn't land in Metal
            if (picked == "Metal") {
                val f = feelMap[s.id]
                if (f != null && !f.bpm.isNaN() && ((f.lufs < -14.5f && f.density < 1.8f) || f.lufs < -16.5f)) {
                    scores.remove("Metal")
                    picked = pickGenre(scores).ifEmpty { "Rock" }
                }
            }
            if (picked.isNotEmpty()) out[s.id] = picked
        }
        // Untagged songs inherit their artist's genre only for real artists (never Various/Unknown) with >=70% agreement
        val byArtist = songs.groupBy { AlbumRules.artistKey(it.artist) }
        for ((artistKey, list) in byArtist) {
            if (artistKey in ignoredArtists) continue
            val tagged = list.mapNotNull { out[it.id] }
            if (tagged.isEmpty()) continue
            val counts = tagged.groupingBy { it }.eachCount()
            val top = counts.maxByOrNull { it.value } ?: continue
            if (top.value.toFloat() / tagged.size < 0.70f) continue
            list.forEach { if (it.id !in out) out[it.id] = top.key }
        }
        // test 368 (Jarrod): removed noisy CLAP AI genre guessing so untagged 90s house / UK garage / piano pop never gets misfiled into Rock or Hip-hop
        return out
    }

    // ---- the mood map ----
    /** Puts every measured song on the map (0..1 compared with your own library, so it works for any collection). */
    fun place(ctx: Context, songs: List<Song>): List<Placed> {
        val f = feels(ctx)
        val have = songs.filter { f[it.id]?.bpm?.isNaN() == false }
        if (have.isEmpty()) return emptyList()
        val g = genres(ctx, have)
        fun ranks(v: (Feel) -> Float): Map<Long, Float> {
            val sorted = have.sortedBy { v(f[it.id]!!) }
            val n = (sorted.size - 1).coerceAtLeast(1).toFloat()
            return sorted.withIndex().associate { it.value.id to it.index / n }
        }
        val rLoud = ranks { it.lufs }; val rDens = ranks { it.density }; val rBright = ranks { it.bright }; val rBpm = ranks { it.bpm }
        val rSteady = ranks { it.steady }; val rBass = ranks { it.bass }; val rDyn = ranks { it.dyn }
        // test 305: the AI listener's mood scores, as 0..1 within your library. Each song's scores are taken relative to its
        // own average first, so a song that is "close to everything" doesn't win every mood.
        val clap = Clap.scores(ctx)
        val moodIds = Clap.moodNames(ctx)
        val aiRank = HashMap<Long, MutableMap<String, Float>>()
        val listened = have.filter { (clap[it.id]?.size ?: 0) >= moodIds.size }
        if (listened.size >= 10) for ((mi, mid) in moodIds.withIndex()) {
            val rel = listened.associate { s -> val a = clap[s.id]!!; s.id to (a[mi] - (0 until moodIds.size).map { a[it] }.average().toFloat()) }
            val sorted = listened.sortedBy { rel[it.id] }
            val n = (sorted.size - 1).coerceAtLeast(1).toFloat()
            sorted.forEachIndexed { i, s -> aiRank.getOrPut(s.id) { HashMap() }[mid] = i / n }
        }
        return have.map { s ->
            val id = s.id
            val group = g[id] ?: ""
            var energy = 0.38f * rLoud[id]!! + 0.24f * rDens[id]!! + 0.2f * rBright[id]!! + 0.18f * rBpm[id]!!
            var dance = 0.5f * rSteady[id]!! + 0.3f * rBass[id]!! + 0.2f * (1 - rDyn[id]!!)
            // genres nudge the sound a little where the measuring can't tell
            when (group) {
                "Metal", "Punk" -> energy = energy * 0.7f + 0.3f
                "Classical", "Ambient" -> { energy *= 0.7f; dance *= 0.6f }
                "Dance", "Hip-hop", "Latin" -> dance = dance * 0.7f + 0.3f
            }
            // "happy" is the hardest to hear; quicker, brighter, steadier songs lean happy, heavy genres don't
            var happy = 0.35f * rBpm[id]!! + 0.3f * rBright[id]!! + 0.35f * rSteady[id]!!
            if (group in setOf("Metal", "Blues")) happy *= 0.6f
            if (group in setOf("Pop", "Reggae", "Funk & Soul", "Latin")) happy = happy * 0.8f + 0.2f
            val tags = (ArtistTags.of(ctx, s.artist) + "," + (Popularity.known(ctx, s)?.genres ?: "") + "," + s.genre).lowercase()
            Placed(s, energy.coerceIn(0f, 1f), dance.coerceIn(0f, 1f), rBright[id]!!, rBpm[id]!!, happy.coerceIn(0f, 1f), group, aiRank[id], tags)
        }
    }

    // ---- songs you took out of a mood: never again in that mood, and songs that sound like them drop down ----
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("music", Context.MODE_PRIVATE)
    fun removed(ctx: Context, mood: String): Set<Long> =
        prefs(ctx).getStringSet("mood_out_$mood", emptySet())!!.mapNotNull { it.toLongOrNull() }.toSet()
    fun remove(ctx: Context, mood: String, id: Long) {
        prefs(ctx).edit().putStringSet("mood_out_$mood", (removed(ctx, mood) + id).map { it.toString() }.toSet()).apply()
    }
    fun forgetRemoved(ctx: Context) {
        val e = prefs(ctx).edit(); all.forEach { e.remove("mood_out_${it.id}") }; e.apply()
    }

    /** What to play: the mood's targets, moved calmer or livelier by [lift] (-1..1), optionally only one genre. */
    class Ask(val mood: Mood?, val lift: Float = 0f, val genre: String = "", val popularFirst: Boolean = false, val title: String = "")

    fun mix(ctx: Context, placed: List<Placed>, ask: Ask, size: Int = 50, seed: Long = System.currentTimeMillis()): List<Song> {
        val mood = ask.mood
        var pool = placed
        if (ask.genre.isNotEmpty()) pool = pool.filter { it.group == ask.genre }
        if (mood == null) {
            // a genre on its own: smooth flow through all of it, livelier with the slider
            val target = (0.5f + ask.lift * 0.4f).coerceIn(0f, 1f)
            return flow(pool.sortedBy { abs(it.energy - target) + rand(seed, it.song.id) * 0.25f }.take(size), ask.lift)
        }
        val out = removed(ctx, mood.id)
        val outPlaced = placed.filter { it.song.id in out }
        val energy = (mood.energy + ask.lift * 0.3f).coerceIn(0f, 1f)
        fun score(p: Placed): Float {
            var d = 2.2f * sq(p.energy - energy)
            if (mood.dance >= 0) d += 1.0f * sq(p.dance - mood.dance)
            if (mood.happy >= 0) d += 0.8f * sq(p.happy - mood.happy)
            if (mood.tempo >= 0) d += 0.8f * sq(p.tempo - (mood.tempo + ask.lift * 0.2f).coerceIn(0f, 1f))
            if (mood.bright >= 0) d += 0.6f * sq(p.bright - mood.bright)
            if (p.group in mood.likes) d -= 0.06f
            // test 305: tag words like "chill" or "sad" from MusicBrainz
            if (mood.words.any { w -> p.tags.contains(w) }) d -= 0.1f
            // test 305: the AI listener counts the most when it has heard the song
            p.ai?.get(mood.id)?.let { r -> d -= 1.1f * (r - 0.5f) }
            // sounds like a song you took out of this mood
            if (outPlaced.any { o -> sq(o.energy - p.energy) + sq(o.dance - p.dance) + sq(o.bright - p.bright) < 0.004f }) d += 0.12f
            return d + rand(seed, p.song.id) * 0.04f // a little variety each time
        }
        // test 305 (Jarrod: random songs that don't fit): genre rules are firm now, the AI listener's worst fits are left out,
        // and the mix is only as long as there are songs that really fit (it used to fill up to 50 with poor ones)
        val heavyTags = setOf("metal", "hard rock", "heavy", "punk", "grunge", "hardcore", "thrash", "nu metal", "industrial", "screamo", "post-grunge", "stoner")
        val softRockTags = setOf("soft rock", "pop rock", "britpop", "indie pop", "folk rock", "acoustic", "ballad", "easy listening", "dream pop")
        val allowed = pool.filter { p ->
            val okBase = p.song.id !in out &&
                (ask.genre.isNotEmpty() || p.group.isEmpty() || (p.group !in mood.avoids && (mood.only.isEmpty() || p.group in mood.only)))
            if (!okBase) return@filter false
            val aiScore = p.ai?.get(mood.id)
            if (mood.id == "heavy") {
                val isMetalOrPunk = p.group in setOf("Metal", "Punk") || heavyTags.any { it in p.tags }
                val isSoftRock = softRockTags.any { it in p.tags }
                if (isSoftRock && !isMetalOrPunk) return@filter false
                if (!isMetalOrPunk) {
                    // Plain "Rock" or untagged songs must sound genuinely heavy to the AI listener & have high energy
                    if (aiScore != null) { if (aiScore < 0.65f || p.energy < 0.72f) return@filter false }
                    else if (p.energy < 0.85f) return@filter false
                } else if (aiScore != null && aiScore < 0.45f) {
                    return@filter false
                }
                true
            } else {
                aiScore?.let { it >= 0.35f } ?: true
            }
        }
        val ranked = allowed.map { it to score(it) }.sortedBy { it.second }
        val good = ranked.filter { it.second <= 0.32f }
        // test 343/348 (Jarrod): shuffle the matching pool with a fresh random seed every tap, without padding with poor fits
        val rng = java.util.Random(seed)
        val candidates = (if (good.size >= 12) good else ranked.take(12)).map { it.first }.shuffled(rng)
        val picked = candidates.take(size)
        if (ask.popularFirst) {
            val plays = picked.associate { it.song.id to (Popularity.known(ctx, it.song)?.plays ?: 0L) }
            return picked.sortedByDescending { plays[it.song.id] }.map { it.song }
        }
        return flow(picked, ask.lift, seed)
    }

    /** Orders the songs so each one sounds close to the one before (no ballad straight into metal), starting from a random song each time. */
    private fun flow(list: List<Placed>, lift: Float, seed: Long = System.currentTimeMillis()): List<Song> {
        if (list.size < 3) return list.map { it.song }
        val rng = java.util.Random(seed xor 0x517CC1B727220A95L)
        val left = list.toMutableList()
        var cur = left.removeAt(rng.nextInt(left.size))
        val out = arrayListOf(cur.song)
        while (left.isNotEmpty()) {
            val c = cur
            val next = left.minByOrNull {
                sq(it.energy - c.energy) * 2 + sq(it.tempo - c.tempo) + sq(it.bright - c.bright) * 0.5f +
                    (if (it.song.artist == c.song.artist) 0.08f else 0f) + rng.nextFloat() * 0.06f
            }!!
            left.remove(next); out += next.song; cur = next
        }
        return out
    }

    private fun sq(x: Float) = x * x
    private fun rand(seed: Long, id: Long): Float { var x = seed xor (id * -7046029254386353131L); x = x xor (x ushr 33); x *= -49064778989728563L; x = x xor (x ushr 29); return ((x ushr 11) and 0xFFFF).toFloat() / 65535f }

    // ---- "How are you feeling?" ----
    /** Turns what you typed into mood settings, using the writing model if it's there, otherwise simple word matching. */
    suspend fun understand(ctx: Context, text: String): Ask {
        val words = keywordAsk(text)
        val reply = runCatching {
            kotlinx.coroutines.withTimeoutOrNull(45_000) {
                helium314.keyboard.latin.WriterClient.ask(ctx,
                    "You pick music for someone's mood. Reply with ONLY one line of JSON, nothing else: " +
                        "{\"mood\":\"<one of: ${all.joinToString(", ") { it.id }}>\",\"lift\":<number from -1 (calmer) to 1 (livelier)>," +
                        "\"genre\":\"<one of: ${groups.joinToString(", ")}, or empty>\",\"title\":\"<2 to 4 word title for the mix>\"}",
                    "How I feel: $text", 80, quickOnly = true)
            }
        }.getOrNull() ?: return words
        return runCatching {
            val j = JSONObject(reply.substring(reply.indexOf('{'), reply.lastIndexOf('}') + 1))
            val mood = byId(j.optString("mood").lowercase().trim()) ?: words.mood
            val genre = groups.firstOrNull { it.equals(j.optString("genre").trim(), true) } ?: words.genre
            Ask(mood, j.optDouble("lift", 0.0).toFloat().coerceIn(-1f, 1f), genre, title = j.optString("title").take(40).ifBlank { words.title })
        }.getOrDefault(words)
    }

    internal fun keywordAsk(text: String): Ask {
        val t = text.lowercase()
        val hits = listOf(
            "sleep" to listOf("sleep", "bed", "insomnia", "can't sleep", "night night"),
            "relax" to listOf("tired", "relax", "chill", "calm", "stress", "unwind", "exhausted", "rest", "lazy", "peace"),
            "focus" to listOf("focus", "study", "work", "concentrat", "read", "code", "homework"),
            "happy" to listOf("happy", "good mood", "great", "sunny", "excited", "cheer", "joy"),
            "workout" to listOf("gym", "workout", "run", "exercise", "lift", "train", "pumped", "motivat"),
            "party" to listOf("party", "dance", "friends over", "drinks", "celebrat", "weekend"),
            "rainy" to listOf("sad", "down", "lonely", "rain", "miss", "heartbroken", "blue", "cry", "low"),
            "romance" to listOf("love", "romantic", "date", "wife", "husband", "partner", "dinner"),
            "driving" to listOf("drive", "driving", "road trip", "car", "commute"),
            "heavy" to listOf("angry", "mad", "rage", "heavy", "metal", "furious", "headbang"),
        ).maxByOrNull { (_, ws) -> ws.count { it in t } }
        val mood = hits?.takeIf { (_, ws) -> ws.any { it in t } }?.first?.let(::byId) ?: byId("relax")
        var lift = 0f
        if (listOf("but not sleepy", "a bit of energy", "upbeat", "livelier", "pick me up", "wake me").any { it in t }) lift += 0.4f
        if (listOf("really tired", "very tired", "soft", "quiet", "gentle", "slow").any { it in t }) lift -= 0.4f
        val genre = groups.firstOrNull { g -> Regex("\\b" + Regex.escape(g.lowercase()) + "\\b").containsMatchIn(t) } ?: ""
        return Ask(mood, lift.coerceIn(-1f, 1f), genre, title = (mood?.name ?: "Your") + " mix")
    }

    /** Gives a stable-ish number for how calm/hype a mix is, for the slider label. */
    fun liftLabel(lift: Float) = when {
        lift <= -0.6f -> "Very calm"; lift <= -0.2f -> "Calmer"; lift < 0.2f -> "Just right"; lift < 0.6f -> "Livelier"; else -> "Full hype"
    }

}
