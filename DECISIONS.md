# Architecture Decision Records

2026-12-08 | Open Search ZIM unit tests use pure-Java XZ (comp=4) & uncompressed (comp=1) synthetic archives instead of Zstd | Android zstd-jni@aar omits Linux/Windows x86_64 .so libs needed for JVM JUnit runs
2026-12-08 | Open Search resumable downloads persist URL + ETag in `<file>.part.meta`, auto-reset HTTP 416, verify Content-Length before install, and swap via `.bak` rollback | Prevents silent cross-version file stitching, permanent 416 wedges, truncated ZIM installs, and data loss on full storage
2026-12-08 | Open Search Robolectric unit tests pin `@Config(sdk = [34])` | Robolectric 4.16.1 requires Java 21 for SDK 36+, while project builds and CI use JDK 17
