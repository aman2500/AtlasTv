---
name: secret-hygiene
description: Audit tracked files, diffs, commits, and release APKs to guarantee no secrets, API keys, MAC addresses, serial numbers, portal URLs, or personal info are ever committed or published to Git/GitHub.
---

# Secret & PII Hygiene Guardrail

Run this audit **before every commit, push, PR, or public GitHub release** (especially when adding tests, fixtures, docs, scripts, or screenshots).

## 1. Automated Pre-Commit / Pre-Push Scan
Always run the repo's secret scanner script before pushing to `origin`:
```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\check-secrets.ps1
```
The script exits non-zero if it detects:
- **Forbidden tracked files**: `local.properties`, `tv-target.local.json`, `*.keystore`, `*.jks`, `*.pem`, `*.p12`, `.env*`, `showcase/`, `release-out/`.
- **API keys & tokens**: Real JWTs / TMDB Read Access Tokens (`eyJ...` with real-length segments), GitHub PATs (`ghp_`, `github_pat_`, `gho_`), Google/Gemini keys (`AIza...`), AWS keys (`AKIA...`), OpenAI/Anthropic keys (`sk-...`), private key blocks (`-----BEGIN ... PRIVATE KEY-----`).
- **IPTV / Personal Hardware Identifiers**:
  - Any `00:1A:79:XX:XX:XX` (Stalker/MAG) MAC address not in the explicit dummy allowlist (`00:1A:79:00:00:00`, `00:1A:79:11:22:33`, `00:1A:79:44:55:66`, `00:1A:79:AA:BB:CC`, `00:1A:79:AA:BB:CD`).
  - Any non-dummy `portalUrl` / provider URL (only `portal.example.com`, `provider.example`, `demo.local`, `portal.test`, `stalker.stbemu.com`, `localhost`, `127.0.0.1` are allowed in code/tests/docs).
  - Real STB serial numbers, personal Wi-Fi SSIDs/BSSIDs, or personal email addresses in source/test files.
  - Real home LAN IPs outside mock test fixtures.

## 2. Safe Test & Fixture Conventions
When writing unit tests, sample payloads, UI placeholders, or documentation:
- **MAC Address**: Always use `00:1A:79:AA:BB:CC` (or `00:1A:79:11:22:33`).
- **Portal URL**: Always use `https://portal.example.com` or `http://portal.example.com/c/`.
- **Serial Number / Device ID**: Always use `000000N000001` or `SN123` / `DEV1`.
- **TMDB Token in tests**: Always use short fake tokens like `eyJhbGci.payload.sig` or `test_api_key_123`.
- **Screenshots**: Never include Settings screens showing real portal URLs, MAC addresses, or Wi-Fi/network details in tracked assets or public galleries.

## 3. Public Release Binary Hygiene
Before publishing an APK to GitHub Releases:
- **ALWAYS** build public release APKs with `-PpublicRelease=true` (automated by `.\publish-release.ps1`) so `BuildConfig.DEFAULT_TMDB_TOKEN` is compiled as `""` (empty string) and no personal TMDB key from `local.properties` leaks into the public APK.
- Existing TVs retain their locally saved TMDB token automatically via `TmdbTokenStore` (`KEY_PERSISTED_DEFAULT` in private `SharedPreferences`).

## 4. Mandatory Workflow Before Pushing
1. Inspect diff & changed files:
   ```powershell
   jj status
   jj diff --stat
   ```
2. Run the scanner:
   ```powershell
   powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\check-secrets.ps1
   ```
3. Verify no untracked secret files will be snapshotted by `jj` (remember `jj` automatically snapshots any non-gitignored file in the working copy — **always add sensitive paths to `.gitignore` BEFORE creating them**!).
4. If a secret was accidentally snapshotted in an **unpushed** local `jj` commit:
   - Scrub the file, squash (`jj squash`) or edit the commit directly (`jj edit <rev>`), and verify `jj log -p` / `git grep` shows zero traces before pushing.
5. If a secret was **already pushed** to a public remote:
   - **Immediately rotate/revoke the leaked credential** (treat it as permanently compromised), then scrub history and force-push.
