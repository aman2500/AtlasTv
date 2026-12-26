# AtlasTV

A fast, modern, D-pad-first **Android TV IPTV client** for **Google TV** and **Amazon Fire TV Stick** (`minSdk 23`, `targetSdk 35`, zero Play Services) that replaces legacy StbEmu / Stalker / Ministra portal UIs.

---

## Highlights

- **Dense Living-Room UI**: High-contrast dark theme built with Compose for TV, smart D-pad focus scoping, and click-once-to-preview / click-again-for-fullscreen (respecting 1-stream-per-MAC limits).
- **Semantic Smart Search**: Instant Room FTS4 + typo-tolerant taxonomy (`"animal documentaries"`, `"90s action movies"`, `"bollywood comedy"`) + TMDB keyword/concept discovery cross-matched live against your portal, with **Sort: Recent** and automatic **language & quality grouping** (`EN · HI · +3`).
- **TMDB Streaming Platform Badges & Filtering**: Filter Movies & TV Series by `Netflix`, `HBO / Max`, `Hulu`, `Prime`, `Apple TV`, `Disney+`, `Peacock`, `Paramount+`, `Hotstar / StarPlus`, `SonyLIV`, `ZEE5`, and `Colors` with cached 30-day metadata.
- **Dedicated Sports Hub & Custom Pins**: Auto-grouped sports leagues (`NFL`, `NBA`, `Cricket`, `Soccer`, `UFC`, `F1`) sorted by most recently watched, plus custom pinned shelves and **Continue Watching** with 1-click episode resume.
- **Resilient Low-Buffer Playback**: Media3 ExoPlayer with a **400 MB adaptive VOD disk cache (`SimpleCache`)**, `45s–120s` memory buffer (`64 MB` heap cap for 192 MB TV heaps), speculative 1-stream-safe `create_link` pre-resolution, fast-fail HTTP 401/403 link refresh, and screen-awake playback (`FLAG_KEEP_SCREEN_ON`).
- **Zero-Install Phone Companion (`:8765`)**: Scan the QR code on your TV to type/voice-search from your phone, jump between tabs, edit portal credentials, view `/api/player-logs`, or upload APK updates over Wi-Fi.
- **Effortless Self-Updates**: Non-intrusive **"Update Available / Ready"** banner on Home & Settings, compact dark `PackageInstaller.Session` overlay, and automatic remote update checks via **GitHub Releases** (`aman2500/AtlasTV`).

---

## 1. Installing on Your TV

1. Download the latest `AtlasTV-vX.Y.Z.apk` from **[GitHub Releases](https://github.com/aman2500/AtlasTV/releases)** (or build locally with `.\gradlew.bat assembleDebug`).
2. Install via ADB (`adb install -r AtlasTV-v1.1.0.apk`) or sideload with Downloader / file manager.
3. Open **AtlasTV** → **Settings**, scan the QR code with your phone (`http://<TV_IP>:8765/setup`), and enter your StbEmu Portal URL + MAC address (and optional free [TMDB Read Access Token](https://www.themoviedb.org/settings/api) for streaming platform badges & smart search).
4. **One-time self-update permission** (for future 1-click GitHub & Wi-Fi updates):
   - **Google TV**: **Settings → Apps → Security & restrictions → Unknown sources → AtlasTV → ON**
   - **Fire TV Stick**: **Settings → My Fire TV → Developer Options → Install unknown apps → AtlasTV → ON**
   *(AtlasTV will also automatically open this toggle for you the first time you tap Install Update.)*

---

## 2. Local Development Setup

1. **Prerequisites**: **JDK 17** and **Android SDK** (API 35).
2. **Create gitignored `local.properties`** at the repo root:
   ```properties
   sdk.dir=C:\\Users\\YOUR_NAME\\AppData\\Local\\Android\\Sdk
   tmdb.token=OPTIONAL_TMDB_READ_ACCESS_TOKEN_OR_V3_KEY
   ```
3. **Build & Run Unit Tests**:
   ```powershell
   .\gradlew.bat testDebugUnitTest assembleDebug --no-daemon
   ```
4. **Deploy to TV over Wi-Fi (Zero-ADB)**:
   - Open **AtlasTV** on your TV (same Wi-Fi network) and run `.\install-to-tv.ps1` (or double-click `Deploy to TV.bat`).
   - For first-time install over ADB, run `.\install-to-tv.ps1 -Adb`.
5. **Preserve TV Data Across PCs**:
   - Copy `%USERPROFILE%\.android\debug.keystore` when moving to another PC so updates stay signed with the same key and install **in-place** without wiping pins, profiles, watch progress, or saved TMDB tokens.

---

## 3. Publishing Clean Public GitHub Releases

Run the built-in release script after bumping `versionCode` and `versionName` in [app/build.gradle.kts](app/build.gradle.kts):

```powershell
powershell -ExecutionPolicy Bypass -File .\publish-release.ps1 -Notes "Your release notes"
```

- Automatically passes `-PpublicRelease=true` so **zero private TMDB keys** are embedded into the public APK.
- Any TV that already ran a local build or saved a TMDB key in Settings automatically retains its key in private `SharedPreferences` (`Saved on TV`) across every future public GitHub update.
- Upload `release-out\AtlasTV-vX.Y.Z.apk` to **[GitHub Releases](https://github.com/aman2500/AtlasTV/releases)** (or install `gh` CLI for automatic upload) — every TV running AtlasTV will automatically show the non-intrusive **"Update Available"** banner on Home.

---

## 4. Guide for AI Coding Agents & Contributors

This repository ships with dedicated documentation for AI coding agents:
- **[AGENTS.md](AGENTS.md)** — Complete architecture map, Stalker/Ministra protocol invariants, Room v5 migration rules, Media3 caching/buffering rules, Compose for TV focus rules, and secret hygiene checklist.
- **[.agents/skills/deploy-to-tv/SKILL.md](.agents/skills/deploy-to-tv/SKILL.md)** — Step-by-step build, test, zero-ADB LAN deploy, ADB fallback, and live `/api/player-logs` verification workflow.
