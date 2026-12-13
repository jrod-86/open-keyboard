// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.voice

import android.content.Context
import java.io.File

/** Speech models the keyboard can download. All run fully on the device through sherpa-onnx. */
enum class VoiceModel(
    val title: String,
    val description: String,
    val repo: String,
    val files: List<String>,
    val approxMb: Int,
    /** Structured licence info shown on the model's setup card (Decision 6a). */
    val licenseName: String,
    val licenseUrl: String,
    val licenseAttribution: String,
    /**
     * Known SHA-256 hashes per file name (matching [files]), used to verify downloads
     * byte for byte. Verified against the Hugging Face files on 14 Dec 2026 - nothing is fabricated.
     */
    val sha256: Map<String, String> = emptyMap(),
) {
    /**
     * Shows the words while you speak. Open Keyboard (test 184/185): chosen after cloud tests with
     * truck noise mixed into speech, live words wrong at 0 dB: small Zipformer 38%, NVIDIA
     * FastConformer 19%, Nemotron 17%. Writes capitals and punctuation itself.
     */
    LIVE_NEMOTRON(
        "Live words (NVIDIA Nemotron)",
        "Shows your words as you speak, with capitals and punctuation. Credit: NVIDIA, NVIDIA Open Model License.",
        "csukuangfj/sherpa-onnx-nemotron-speech-streaming-en-0.6b-int8-2026-01-14",
        listOf("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt"),
        633,
        "NVIDIA Open Model License Agreement",
        "https://www.nvidia.com/en-us/agreements/enterprise-software/nvidia-open-model-license/",
        "Licensed by NVIDIA Corporation under the NVIDIA Open Model License Agreement.",
        mapOf(
            "encoder.int8.onnx" to "2f6ae81fe4ccd69ef04cdf048ecd49628e2d3148a6195e152a91b4d2497952dc",
            "decoder.int8.onnx" to "1fb1795cb46e7d0e99b2e096eae83f7e324294e895975a1a894b0384cbbe37f6",
            "joiner.int8.onnx" to "a3f41dccc0f67f37e4210051d1c39a29d473c841cfc32fe574135bac890db91d",
            "tokens.txt" to "dc0b4584ab2e4ddbf888425c076c61b736e7356a015250db7d307e6f1a8188ff",
        ),
    ),

    /** Re-checks each sentence when you pause and makes it accurate. */
    PARAKEET_EN(
        "Clean-up (NVIDIA Parakeet)",
        "When you pause, listens to the sentence again and fixes any wrong words. Credit: NVIDIA, licensed CC-BY-4.0.",
        "csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8",
        listOf("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt"),
        661,
        "CC-BY-4.0",
        "https://creativecommons.org/licenses/by/4.0/",
        "Licensed by NVIDIA Corporation under CC-BY-4.0.",
        mapOf(
            "encoder.int8.onnx" to "92a10bd9c23936ea0566c29f963bc57c2a5df4261b6a8921c39abea66557ca8b",
            "decoder.int8.onnx" to "4d097bae3bac5c96018d5293ba39f1b657296102b142affda40378f38b020f41",
            "joiner.int8.onnx" to "77a29f3e5ac7d37074e0af465391b80f314015d5b97f0f90c6c7767f1d56f428",
            "tokens.txt" to "ec182b70dd42113aff6c5372c75cac58c952443eb22322f57bbd7f53977d497d",
        ),
    );

    fun dir(context: Context) = File(context.filesDir, "voice-models/$name")
    fun file(context: Context, name: String) = File(dir(context), name)
    fun url(fileName: String) = "https://huggingface.co/$repo/resolve/main/$fileName"
    fun isInstalled(context: Context) = files.all { file(context, it).let { f -> f.isFile && f.length() > 0 } }

    companion object {
        /** Folders of models earlier test builds offered, removed to free space (Jarrod, 16 Nov: keep only the two). */
        private val oldModelFolders = listOf("STREAMING_EN", "LIVE_FASTCONFORMER", "WHISPER_SMALL_EN", "WHISPER_TURBO")

        /** Deletes the models older builds could download. */
        fun removeOldModels(context: Context) {
            val root = File(context.filesDir, "voice-models")
            for (name in oldModelFolders) {
                File(root, name).takeIf { it.exists() }?.deleteRecursively()
            }
        }
    }
}

/** User choices for voice typing, kept in their own small preferences file. */
object VoicePrefs {
    private const val FILE = "voice_typing"

    private fun prefs(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** The clean-up model, or null if it isn't downloaded yet. */
    fun accuracyModel(context: Context): VoiceModel? = VoiceModel.PARAKEET_EN.takeIf { it.isInstalled(context) }

    /** The live model, or null if it isn't downloaded yet. */
    fun liveModel(context: Context): VoiceModel? = VoiceModel.LIVE_NEMOTRON.takeIf { it.isInstalled(context) }

    /** Clean up background noise before recognition. On by default. */
    /** When voice typing was last started (wall clock), so the keyboard only gets it ready for people who use it. */
    fun lastUsed(context: Context) = prefs(context).getLong("last_used", 0L)
    fun markUsed(context: Context) = prefs(context).edit().putLong("last_used", System.currentTimeMillis()).apply()

    fun noiseReduction(context: Context) = prefs(context).getBoolean("noise_reduction", true)
    fun setNoiseReduction(context: Context, on: Boolean) = prefs(context).edit().putBoolean("noise_reduction", on).apply()

    /** "call": record like a phone call, so the phone's strongest noise cancelling is used (trucks, traffic). */
    fun callMic(context: Context) = prefs(context).getBoolean("call_mic", false)
    fun setCallMic(context: Context, on: Boolean) = prefs(context).edit().putBoolean("call_mic", on).apply()

    /** Keep a copy of the last voice session, so it can be shared to help tune for noisy places. Off by default. */
    fun keepRecording(context: Context) = prefs(context).getBoolean("keep_recording", false)
    fun setKeepRecording(context: Context, on: Boolean) = prefs(context).edit().putBoolean("keep_recording", on).apply()
    fun lastRecording(context: Context) = java.io.File(context.cacheDir, "voice/last-recording.wav")

    /** Where you're from: sets the spelling used for voice typing. */
    fun region(context: Context): EnglishRegion =
        EnglishRegion.entries.firstOrNull { it.name == prefs(context).getString("region", null) } ?: EnglishRegion.US
    fun setRegion(context: Context, region: EnglishRegion) = prefs(context).edit().putString("region", region.name).apply()
}
