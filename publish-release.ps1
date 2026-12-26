<#
.SYNOPSIS
    Builds a clean public GitHub Release APK (zero private tokens embedded) and publishes
    it to https://github.com/aman2500/AtlasTV/releases (or prepares release-out\ for drag-and-drop).
.EXAMPLE
    .\publish-release.ps1 -Notes "Added 400MB disk cache, smart search, and dark overlay updater"
#>
param(
    [string]$Repo = "aman2500/AtlasTV",
    [string]$Version = "",
    [string]$Notes = "Bug fixes, streaming improvements, and UI polish.",
    [switch]$SkipTests
)

$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

# 1. Auto-detect JDK 17
if (-not $env:JAVA_HOME -or -not (Test-Path "$env:JAVA_HOME\bin\java.exe")) {
    $jdk = Get-ChildItem "C:\Program Files\Java" -Directory -Filter "jdk-17*" -ErrorAction SilentlyContinue |
        Sort-Object Name -Descending | Select-Object -First 1
    if ($jdk) { $env:JAVA_HOME = $jdk.FullName }
}

# 2. Read versionName from app/build.gradle.kts if not explicitly provided
if (-not $Version) {
    $gradleText = Get-Content "app\build.gradle.kts" -Raw
    if ($gradleText -match 'versionName\s*=\s*"([^"]+)"') {
        $Version = $Matches[1]
    } else {
        throw "Could not detect versionName in app\build.gradle.kts. Pass -Version 1.1.0 explicitly."
    }
}
$tag = if ($Version.StartsWith("v")) { $Version } else { "v$Version" }

# 2b. Run mandatory secret hygiene audit before building any public release
if (Test-Path ".\scripts\check-secrets.ps1") {
    Write-Host "Running secret hygiene audit..." -ForegroundColor Cyan
    & .\scripts\check-secrets.ps1
    if ($LASTEXITCODE -ne 0) { throw "Secret hygiene audit failed. Fix findings before publishing." }
}

Write-Host "Building CLEAN PUBLIC APK for $Repo ($tag) — personal TMDB token excluded..." -ForegroundColor Cyan
$tasks = if ($SkipTests) { @("assembleDebug", "-PpublicRelease=true", "--no-daemon") } else { @("testDebugUnitTest", "assembleDebug", "-PpublicRelease=true", "--no-daemon") }
& .\gradlew.bat @tasks
if ($LASTEXITCODE -ne 0) { throw "Gradle build failed." }

$srcApk = "app\build\outputs\apk\debug\app-debug.apk"
if (-not (Test-Path $srcApk)) { throw "APK not found at $srcApk" }

$outDir = Join-Path $PSScriptRoot "release-out"
New-Item -ItemType Directory -Force -Path $outDir | Out-Null
$outApk = Join-Path $outDir "AtlasTV-$tag.apk"
Copy-Item -Force $srcApk $outApk
$sizeMb = [math]::Round((Get-Item $outApk).Length / 1MB, 1)
Write-Host "Clean public APK ready: $outApk ($sizeMb MB)" -ForegroundColor Green

# 3. Publish via GitHub CLI (`gh`) if available & authenticated
$gh = Get-Command gh -ErrorAction SilentlyContinue
if ($gh) {
    Write-Host "Publishing GitHub Release $tag to $Repo via gh CLI..." -ForegroundColor Cyan
    & gh release create $tag $outApk --repo $Repo --title "AtlasTV $tag" --notes $Notes
    if ($LASTEXITCODE -eq 0) {
        Write-Host "`nPUBLISHED! Every TV with AtlasTV will now see 'Update Available: $tag' automatically." -ForegroundColor Green
        exit 0
    }
}

Write-Host "`nNext step (2 clicks on GitHub):" -ForegroundColor Yellow
Write-Host "  1. Open: https://github.com/$Repo/releases/new?tag=$tag" -ForegroundColor White
Write-Host "  2. Drag & drop: $outApk" -ForegroundColor White
Write-Host "  3. Click 'Publish release' — every TV will automatically see the update!" -ForegroundColor White
