# Keep native methods
-keepclassmembers class * {
    native <methods>;
}

# Keep classes that are used as a parameter type of methods that are also marked as keep
# to preserve changing those methods' signature.
-keep class helium314.keyboard.latin.dictionary.Dictionary
-keep class helium314.keyboard.latin.NgramContext
-keep class helium314.keyboard.latin.makedict.ProbabilityInfo

# after upgrading to gradle 8, stack traces contain "unknown source"
-keepattributes SourceFile,LineNumberTable
-dontobfuscate

# sherpa-onnx speech recognition uses JNI, keep its classes and fields as they are
-keep class com.k2fsa.sherpa.onnx.** { *; }
# Text to speech: sherpa-onnx calls this callback's invoke([F)Ljava/lang/Integer; from native code
-keep class helium314.keyboard.tts.SpeechChunks { *; }

# ONNX Runtime's native code creates its Java objects (TensorInfo, OnnxTensor, ...) by name
-keep class ai.onnxruntime.** { *; }

# Image maker: native code calls these back by name
-keep class helium314.keyboard.media.ImageGen {
    public static void onProgress(int, int);
    public static void onStage(java.lang.String, long, long);
}

# Open Keyboard Converter (test 233): jsoup can use re2j if present; it is not
-dontwarn com.google.re2j.**

# Open Waves (test 256): jaudiotagger writes song tags; its desktop-only image code is never used on Android
-dontwarn java.awt.**
-dontwarn javax.imageio.**
-dontwarn javax.swing.**
-keep class org.jaudiotagger.** { *; }
# pdfbox-android optional JPEG2000 image filter (unused for text extraction)
-dontwarn com.gemalto.jp2.**
# Open Torrent (test 430): libtorrent4j SWIG JNI bindings
-keep class org.libtorrent4j.** { *; }
-dontwarn org.libtorrent4j.**
# Open Search (test 455): zstd-jni native bindings for offline .zim archives
-keep class com.github.luben.zstd.** { *; }
-dontwarn com.github.luben.zstd.**
