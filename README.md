# MirrorPull

**MirrorPull** is a native Android multi-mirror segmented download manager (Kotlin + Jetpack Compose) inspired by IDM on Windows and ADM/1DM on Android — with a built-in browser sniffer that lets you **open the same file across multiple websites, verify they match byte-for-byte, and fuse them into a single faster download**.

## Key Features

- **Multi-Mirror Segmented Engine**: Splits files into dynamic chunks pulled from a shared work-stealing queue across any number of mirrors simultaneously, using thread-safe positional `FileChannel` writes.
- **Multi-Stage Mirror Matching**:
  - Exact byte size (`Content-Length` / `Content-Range`) check
  - Normalized filename & MIME compatibility check
  - RFC 9530 `Repr-Digest` / `Content-Digest` and legacy `Digest` / `Content-MD5` header matching
  - **Multi-point byte-probe fingerprinting**: fetches start, middle, and end slices (16 KB / 64 KB / 256 KB) via HTTP `Range` requests and compares SHA-256 hashes before merging a new mirror
- **Bad-Mirror Quarantine**: Spot-checks chunks against healthy peers; if a mirror serves corrupted/tampered data, it is quarantined automatically and its chunks are re-queued onto healthy mirrors.
- **Built-in Browser & Link Grabber**: Multi-tab WebView with ad/popup host blocking, desktop mode, bookmarks & history, download/media sniffing, cookie + `Referer` + `User-Agent` handoff per mirror, and one-tap **Refresh in Browser** for expired `401/403/410` links.
- **End-to-End Checksum Verification**: Supports **SHA-256**, **SHA-1**, **MD5**, and **CRC32**, pasted expected hashes, `.sha256`/`.md5` sidecar URL fetching, and optional receipt file generation.
- **Metalink v4 (`.meta4`) Import/Export**: Share or back up multi-mirror sets (compatible with `aria2` and other desktop tools).
- **Color-Coded Chunk Map**: Visually inspect which mirror downloaded each segment in real time.

## Settings Categories

1. **Mirror & Matching Engine** (auto-match mode, byte-probe sample size, filename normalization toggle, quarantine & cross-mirror spot checks)
2. **Engine & Performance** (max concurrent downloads, total connections/file, max connections/mirror, chunk size, dynamic work stealing, speed limiter, retries)
3. **Network & Proxy** (Wi-Fi only, `Accept-Encoding: identity`, HTTP proxy, User-Agent presets)
4. **Storage & Files** (auto-categorization, pre-allocation, duplicate policy, delete partial files on remove)
5. **Integrity & Checksums** (default hash algorithm, auto-verify on finish, `.sha256`/`.md5` receipt output)
6. **Built-in Browser & Grabber** (AdBlock, desktop mode, media sniffing, clear on exit)
7. **Battery & Notifications** (charging only, low-battery pause, completion notifications)
8. **Appearance** (System / Light / Dark / AMOLED Black, Material You dynamic colors)

## Project Structure

```
app/src/main/java/com/mirrorpull/app/
├── MirrorPullApp.kt
├── MainActivity.kt
├── core/
│   ├── model/Models.kt
│   ├── engine/
│   │   ├── HttpHeaderUtils.kt
│   │   ├── ChecksumVerifier.kt
│   │   ├── MirrorMatcher.kt
│   │   └── MultiMirrorDownloadEngine.kt
│   ├── storage/
│   │   ├── Entities.kt
│   │   ├── Daos.kt
│   │   ├── MirrorPullDatabase.kt
│   │   ├── SettingsRepository.kt
│   │   └── MetalinkCodec.kt
│   └── service/
│       ├── DownloadCoordinator.kt
│       └── DownloadForegroundService.kt
└── ui/
    ├── theme/Theme.kt
    ├── components/CommonComponents.kt
    ├── navigation/MirrorPullNav.kt
    └── screens/
        ├── DownloadsScreen.kt
        ├── DownloadDetailScreen.kt
        ├── BrowserScreen.kt
        ├── AddDownloadDialog.kt
        └── SettingsScreen.kt
```

## Build & Test

Requires JDK 17+ and Android SDK 35.

```bash
./gradlew testDebugUnitTest assembleDebug
```

Debug APK output: `app/build/outputs/apk/debug/app-debug.apk`

## Roadmap (Multi-Platform)

The core engine (`core/engine/`) and Metalink codec (`core/storage/MetalinkCodec.kt`) are pure JVM Kotlin with zero Android dependencies, making them directly reusable for a future **Compose Multiplatform / Desktop (Windows, Linux, macOS)** companion app with a Chrome/Firefox browser extension.
