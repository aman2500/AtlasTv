# AtlasTV — AI Agent & Architecture Guide

Native Android TV IPTV client (**AtlasTV**, internal package `com.tvapp`) replacing StbEmu's legacy Stalker/Ministra UI. Single APK targeting **Google TV** and **Amazon Fire TV Stick** (`minSdk = 23`, `targetSdk = 35`, zero Google Play Services).

> **CRITICAL UPGRADE INVARIANT**: Keep `applicationId = "com.tvapp"` and the `com.tvapp` package unchanged even though the public brand is **AtlasTV**. Changing `applicationId` breaks in-place updates and forces users to lose their saved StbEmu profile, pins, watch progress, and saved TMDB key.

## Architecture Map
- `app/src/main/java/com/tvapp/MainActivity.kt` — Top-level Compose state coordination, navigation, pagination, series detail (auto-select last-watched season + 1-click `Resume E##`), playback resolution, speculative pre-resolution, LAN Phone Companion wiring, and non-intrusive APK self-update orchestration.
- `app/src/main/java/com/tvapp/TvAppApplication.kt` — Coil `ImageLoader` with explicit 50 MB LRU disk cache (`coil_image_cache`) and `clearImageCache()`.
- `app/src/main/java/com/tvapp/di/AppContainer.kt` — Isolated OkHttp clients:
  - `httpClient` (60s read) for bulk catalog syncs & APK downloads,
  - `apiHttpClient` (8s/12s/15s) for interactive Stalker/TMDB/GitHub API RPCs,
  - `mediaHttpClient` (isolated `Dispatcher` + `ConnectionPool(8, 2m)`, 10s connect / 20s read, no `callTimeout`) so background API calls never contend with HLS/MP4 segment fetches.
- `app/src/main/java/com/tvapp/data/stalker/` — Stalker/Ministra client:
  - `StalkerSessionManager.kt` — Immutable session state with monotonic `generation`, mutex-guarded handshake, 401 anti-thundering-herd retry, and single 250 ms retry on intermittent empty `{"js":[]}` handshake responses.
  - `StalkerApiClient.kt` — Live TV, VOD, Series, EPG, 2-step VOD file resolution, `createItvLink` re-auth on empty/`localhost` placeholder responses.
  - `StalkerChannelStreamParser.kt` — Streaming O(1)-memory JSON parser for 10,000+ channel catalogs without building a full DOM tree.
- `app/src/main/java/com/tvapp/data/local/` — Room database (`TvAppDatabase.kt`, `Entities.kt`, `Daos.kt`), currently at **schema version 5** (`app/schemas/`).
- `app/src/main/java/com/tvapp/data/tmdb/` — TMDB client (`TmdbClient.kt` — search, details+providers+keywords, platform discovery, concept keyword discovery), platform normalization (`StreamingPlatform.kt`), and token storage (`TmdbTokenStore.kt` — persists TV-local TMDB key across clean public GitHub releases).
- `app/src/main/java/com/tvapp/data/update/` — Self-update engine:
  - `ApkSessionInstaller.kt` — Compact dark overlay installer via Android `PackageInstaller.Session` + `ApkInstallResultReceiver` (with `ACTION_VIEW` fallback).
  - `GitHubReleaseUpdater.kt` — Checks `aman2500/AtlasTV` GitHub Releases (`/releases/latest`), compares semver tags, streams APK with ZIP `PK` magic verification.
- `app/src/main/java/com/tvapp/data/companion/LocalSetupServer.kt` — Zero-install LAN Phone Companion PWA server (port `8765`): live search, pins, remote nav, settings, `/api/info`, `/api/status`, `/api/player-logs`, and streaming binary `POST /api/update-apk` (150 MB max, ZIP `PK` magic check).
- `app/src/main/java/com/tvapp/domain/` — `CatalogSyncRepository`, `PinRepository`, `PlatformEnrichmentRepository`, `RecencySorter`, `NameNormalizer`, `SearchEngine` (hybrid FTS4 + semantic taxonomy + live portal + 6.5s-capped TMDB concept discovery + `SearchVariantGrouper`), `SemanticSearchPlanner` (typo-tolerant genre/topic/decade/language planner), `SportsMatcher`.
- `app/src/main/java/com/tvapp/ui/` — Compose for TV screens:
  - `home/`, `live/`, `sports/`, `vod/`, `search/`, `settings/`, `navigation/`, `theme/`.
  - `components/` — `TvTextField` (OK-to-open-keyboard), `TvButtons`, `TvCards`, `MediaVariantPickerDialog`, `PinActionDialog`, `ExitConfirmDialog`, `SectionQuickSearch`.
  - `player/` — `PlayerScreen` (`FLAG_KEEP_SCREEN_ON`, explicit top-right OSD focus via `UP`), `PlayerFactory` (shared fullscreen/preview `ExoPlayer` builder with `45s–120s` buffer, `64 MB` heap cap, `IptvLoadErrorHandlingPolicy(6)` that fails fast on HTTP 401/403/404/410, and `6.5s` live target offset), `MediaStreamCache` (400 MB adaptive LRU VOD `SimpleCache` leaving >= 500 MB free), `StreamLinkPreResolver` (speculative 1-stream-safe `create_link` pre-resolver), `ActivePlayerRegistry`, `SafeRenderersFactory`, `PlaybackDiagnostics`.

## Stalker / Ministra Protocol Invariants
- Send **raw, unencoded** `mac=<MAC>; stb_lang=en; timezone=<TZ>` in the `Cookie` header (Stalker 5.x rejects `%3A` URL-encoded colons).
- Keep **streaming parsing** (`StalkerChannelStreamParser`) for `get_all_channels` (catalogs can exceed 12 MB / 10,000+ channels).
- Preserve **dual-mode Series** detection (`TYPE_SERIES` vs classic `VOD_IS_SERIES`) and **2-step VOD file resolution** (`/media/<id>.mpg` -> `/media/file_<id>.mpg`).
- Never fall back to `localhost` / `127.0.0.1` placeholder stream URLs (`isLocalhostPlaceholder`).
- Keep the single `250 ms` retry in `StalkerSessionManager.performHandshake` for intermittent empty `{"js":[]}` cold-start responses.
- **1-stream-per-MAC**: most IPTV providers enforce one active stream per MAC address. Always release preview players cleanly (`ActivePlayerRegistry`), reuse in-flight `createItvLink` calls when promoting previews to fullscreen, and never open a second media socket during speculative pre-resolution (`StreamLinkPreResolver` only caches the JSON URL).

## Room Database, Cache & Secret Hygiene Rules
- Current schema version is **5** (`MIGRATION_1_2`, `MIGRATION_2_3`, `MIGRATION_3_4`, `MIGRATION_4_5`). Schema JSON snapshots live in `app/schemas/`.
- **NEVER** add `fallbackToDestructiveMigration()` — always write explicit `Migration(n, n+1)` objects so user pins, profiles, watch progress, and custom shelves are never wiped.
- Store TMDB metadata (platforms, genres, keywords, overview, poster, rating) in the separate `media_enrichment` table (30-day TTL, `-1` negative cache) so `MediaItemDao.upsertAll` (`REPLACE`) never overwrites cached enrichment.
- To invalidate stale TMDB enrichment without a Room schema change, bump `PlatformEnrichmentRepository.ENRICHMENT_CACHE_VERSION` (backed by `TmdbTokenStore`).
- Keep Coil's disk cache capped at **50 MB LRU**, Media3's VOD `SimpleCache` capped at **400 MB LRU** (preserving >= 500 MB free disk space), and ExoPlayer's JVM heap buffer capped at **64 MB** (Android TV standard app heap is often 192 MB).
- **Zero secrets in Git / Jujutsu**: Never commit `local.properties`, `tv-target.local.json`, `showcase/`, `release-out/`, real MAC addresses, serial numbers, portal URLs, or TMDB tokens. Always use dummy values (`00:1A:79:AA:BB:CC`, `https://portal.example.com`) in tests, build public GitHub Release APKs with `-PpublicRelease=true`, and run `.\scripts\check-secrets.ps1` (see `.agents/skills/secret-hygiene/SKILL.md`) before every commit or push.
- **Source Control (`jj`)**: This repo uses **colocated Jujutsu (`jj`)** backed by Git (`origin = https://github.com/aman2500/AtlasTV.git`). Prefer `jj status`, `jj log`, `jj describe -m "..."`, `jj new`, `jj bookmark set main -r @-`, and `jj git push --bookmark main` when managing commits.

## Compose for TV Focus, Playback & Logging Rules
- Use `TvTextField` for text inputs so D-pad focus highlights the input **without** auto-opening the soft keyboard (OK opens Gboard; Search/Done hides it).
- Track row/card focus styling with `it.isFocused || it.hasFocus` (TV Material `Surface` may delegate focus to a child).
- Keep `PlayerView` non-focusable (`isFocusable = false`, `isFocusableInTouchMode = false`, `descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS`) so D-pad keys reach Compose player controls.
- Keep `FLAG_KEEP_SCREEN_ON` + `keepScreenOn = true` active during playback and clear them on pause/error/exit so Google TV Ambient Mode never interrupts movies or shows.
- Previews in Live TV and Sports are **click-once-to-preview, click-again-for-fullscreen** — never auto-start video previews on focus/hover.
- Always route player/preview/cache/update diagnostics through `PlaybackDiagnostics.log(tag, message)` (mirrors to `Log.w` and the `/api/player-logs` ring buffer; redact query tokens via `PlaybackDiagnostics.redactStreamUrl`).

## Build, Test, Deploy & Release Commands
- **Unit tests + Debug APK** (PowerShell, JDK 17):
  ```powershell
  .\gradlew.bat testDebugUnitTest assembleDebug --no-daemon
  ```
- **Zero-ADB LAN deploy (preferred)**:
  ```powershell
  .\install-to-tv.ps1
  ```
  (Or double-click `Deploy to TV.bat`. See `.agents/skills/deploy-to-tv/SKILL.md` for `-Adb` fallback and `/api/info` + `/api/player-logs` verification.)
- **Clean Public GitHub Release APK** (strips personal `tmdb.token` from APK while TVs retain their locally saved key):
  ```powershell
  powershell -ExecutionPolicy Bypass -File .\publish-release.ps1
  ```
