# AtlasTV Changelog

## v1.1.1
- **Fixed HLS/VOD `HTTP 403` errors on resume & retry**: Manifests and playlists (`.m3u8`, `.mpd`, `.key`) now always bypass the 400 MB VOD disk cache so fresh `?token=` auth handshakes reach the server while video segments stay cached.
- **Upgraded D-pad scrubbing acceleration**: Duration-aware gears (`10s` → `30s` → `1m` → `2m` → `5m`), instant reset to `10s` on direction reversal, smooth hold-to-scrub pacing, `OK` to commit immediately, and live step-rate HUD badge.
- **Hardened streaming, buffering & retries**:
  - Automatic retry on transient `create_link` portal timeouts/blips.
  - Automatic cache eviction of corrupted or truncated VOD chunks before retrying.
  - Separate Live TV vs. VOD tuning (`10.5s` live-edge cushion, faster 3-retry live failover, polite `429` backoff).
  - Debounced Live TV channel zapping (`350 ms`) with socket-teardown gap for 1-stream-per-MAC providers.
  - Automatic minimal `User-Agent`-only header fallback on stubborn `400/403` CDNs.
- **A/V Lip-Sync improvements**: Neutral `AudioAttributes` (avoiding extra TV Cinema DSP delay), exact A/V alignment on resume (`SeekParameters.DEFAULT`), and a live, saved **`Sync: ±50ms`** adjuster (`-500 ms` to `+500 ms`) in the player OSD.
- **Auto-restart after self-update**: AtlasTV now relaunches automatically once Android finishes installing an in-app LAN or GitHub update.
- **Fixed Exit to Home**: Exit dialog now cleanly returns to the Google TV launcher.
- **Automated CI & Releases**: Added GitHub Actions workflows for secret scanning, unit testing, and signed clean public APK releases on version tags.
