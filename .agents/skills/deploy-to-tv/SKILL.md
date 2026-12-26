---
name: deploy-to-tv
description: Build, unit-test, deploy, and verify AtlasTV on Google TV or Fire TV Stick using zero-ADB LAN self-update or ADB fallback.
---

# Deploy AtlasTV to TV

Use this workflow whenever deploying code changes to a TV device.

## 1. Build & Run Unit Tests
Ensure JDK 17 is active (or let `install-to-tv.ps1` auto-detect it):
```powershell
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-17'
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
.\gradlew.bat testDebugUnitTest assembleDebug --no-daemon
```
Confirm `BUILD SUCCESSFUL` and zero test failures before deploying.

## 2. Deploy via Zero-ADB LAN Update (Preferred)
Make sure AtlasTV is **open** on the TV and the PC is on the same Wi-Fi network.
```powershell
powershell -ExecutionPolicy Bypass -File .\install-to-tv.ps1 -SkipBuild
```
- Uses the TV IP saved in gitignored `tv-target.local.json` (or pass `-TvIp <TV_IP>`).
- Calls `GET http://<TV_IP>:8765/api/info` to verify reachability.
- Streams `app\build\outputs\apk\debug\app-debug.apk` to `POST http://<TV_IP>:8765/api/update-apk`.
- If a video is playing, AtlasTV stages the update quietly as a non-intrusive **"Update Ready"** banner on Home/Settings without interrupting playback; if on Settings, it launches the compact dark `PackageInstaller.Session` dialog immediately.
- First-time only: if the TV opens **Install unknown apps**, toggle **AtlasTV** ON and press **Back** — AtlasTV auto-resumes the install prompt.

You can also run build + tests + LAN deploy in one command:
```powershell
powershell -ExecutionPolicy Bypass -File .\install-to-tv.ps1
```
(Or double-click `Deploy to TV.bat`.)

## 3. Publish Public GitHub Release (Remote Updates)
To build a clean public APK (`-PpublicRelease=true`, zero private TMDB tokens embedded) for `https://github.com/aman2500/AtlasTV/releases`:
```powershell
powershell -ExecutionPolicy Bypass -File .\publish-release.ps1
```
Every TV running AtlasTV will automatically detect the new release and display a non-intrusive **"Update Available"** banner on Home (preserving its local profile, pins, watch progress, and saved TMDB key).

## 4. ADB Fallback (First-Time Install or When App Is Closed)
Works for paired Google TV (mDNS auto-discovery) and Fire TV Stick (port `5555`):
```powershell
powershell -ExecutionPolicy Bypass -File .\install-to-tv.ps1 -SkipBuild -Adb
```
For first-time Wireless Debugging pairing on Google TV:
```powershell
powershell -ExecutionPolicy Bypass -File .\install-to-tv.ps1 -SkipBuild -Adb -PairAddress <IP:PAIR_PORT> -PairCode <6_DIGIT_CODE>
```

## 5. Verify After Deploy
Replace `<TV_IP>` with the TV's LAN IP:
```powershell
Invoke-RestMethod "http://<TV_IP>:8765/api/info"
Invoke-RestMethod "http://<TV_IP>:8765/api/status" | ConvertTo-Json -Depth 3
Invoke-RestMethod "http://<TV_IP>:8765/api/player-logs"
```
Confirm:
- `/api/info` returns `ok: true`.
- `/api/status` returns `ok: true`, intact profile, and expected channel/movie/series/pin counts.
- `/api/player-logs` returns HTTP `200` (inspect when diagnosing startup latency or buffering).

## Troubleshooting
- **TV unreachable on port `8765`**: Confirm AtlasTV is open on the TV and both PC and TV are on the same Wi-Fi subnet.
- **"App not installed" / signature mismatch**: Updates must be signed with the same `~/.android/debug.keystore` so existing TV installs update in-place without wiping user data.
- **Empty handshake / HTTP errors**: Check `/api/player-logs` or Settings -> Run Diagnostics. Remember most providers allow only **1 active stream per MAC**.
