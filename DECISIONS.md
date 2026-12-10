# Architecture Decision Records

2026-12-08 | Open Search ZIM unit tests use pure-Java XZ (comp=4) & uncompressed (comp=1) synthetic archives instead of Zstd | Android zstd-jni@aar omits Linux/Windows x86_64 .so libs needed for JVM JUnit runs
2026-12-08 | Open Search resumable downloads persist URL + ETag in `<file>.part.meta`, auto-reset HTTP 416, verify Content-Length before install, and swap via `.bak` rollback | Prevents silent cross-version file stitching, permanent 416 wedges, truncated ZIM installs, and data loss on full storage
2026-12-08 | Open Search Robolectric unit tests pin `@Config(sdk = [34])` | Robolectric 4.16.1 requires Java 21 for SDK 36+, while project builds and CI use JDK 17
2026-12-09 | Open Waves network, download, and atomic file helpers consolidated into `WavesNet.kt` | Centralizes 4 MB/8 MB bounded reads, per-hop http/https redirect checks, `.bak` rollback file replacement, and exact `skipFully` across Podcasts, Audiobooks, Radio, Lyrics, SongFixer, AcoustID, and Stems
2026-12-09 | Truncated HTTP download tests use raw `ServerSocket` TCP-FIN + pumped Robolectric Main Looper | `com.sun.net.httpserver.HttpServer` refuses to close early on short writes (stalling for `readTimeout`), and blocking Main without pumping starves `NonCancellable + Dispatchers.Main` cleanup
2026-12-09 | Dual-GPU coding team caps Strata `--conversation-cache-mib 6144` with `14 GB` sustained RAM watchdogs and `org.gradle.daemon=false` | Prevents Strata's default 20 GB auto conversation cache from colliding with peak Gradle NDK/R8 APK builds on 96 GB RAM
