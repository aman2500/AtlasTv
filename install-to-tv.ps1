param(
    [string]$TvIp = "",
    [switch]$SkipBuild,
    [switch]$SkipTests,
    [switch]$Adb,
    [int]$AdbPort = 5555,
    [int]$LanPort = 8765,
    [string]$PairAddress = "",
    [string]$PairCode = ""
)

$ErrorActionPreference = 'Stop'
$repoRoot = $PSScriptRoot
$apk = Join-Path $repoRoot 'app\build\outputs\apk\debug\app-debug.apk'
$configPath = Join-Path $repoRoot 'tv-target.local.json'

function Find-Jdk17 {
    $candidates = @()
    if ($env:JAVA_HOME) { $candidates += $env:JAVA_HOME }
    foreach ($base in @(
        'C:\Program Files\Java',
        'C:\Program Files\Eclipse Adoptium',
        'C:\Program Files\Microsoft'
    )) {
        if (Test-Path $base) {
            Get-ChildItem -Path $base -Directory -Filter 'jdk-17*' -ErrorAction SilentlyContinue |
                Sort-Object Name -Descending |
                ForEach-Object { $candidates += $_.FullName }
        }
    }
    foreach ($dir in $candidates) {
        $javac = Join-Path $dir 'bin\javac.exe'
        if (Test-Path $javac) {
            return $dir
        }
    }
    return $null
}

function Load-SavedTvIp {
    if (Test-Path $configPath) {
        try {
            $cfg = Get-Content $configPath -Raw | ConvertFrom-Json
            if ($cfg.tvIp) { return [string]$cfg.tvIp }
        } catch { }
    }
    return ""
}

function Save-TvIp([string]$ip) {
    $obj = [ordered]@{ tvIp = $ip.Trim() }
    $obj | ConvertTo-Json | Set-Content -Path $configPath -Encoding UTF8
}

function Find-Adb {
    $sdkAdb = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
    if (Test-Path $sdkAdb) { return $sdkAdb }
    $cmd = Get-Command adb -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    return $null
}

# 1. Build & test (unless -SkipBuild)
if (-not $SkipBuild) {
    $jdk = Find-Jdk17
    if (-not $jdk) {
        throw "JDK 17 was not found. Install JDK 17 or set JAVA_HOME before running this script."
    }
    $env:JAVA_HOME = $jdk
    $env:PATH = "$jdk\bin;$env:PATH"
    Write-Host "Using JDK: $jdk" -ForegroundColor DarkGray

    $tasks = @()
    if (-not $SkipTests) { $tasks += 'testDebugUnitTest' }
    $tasks += 'assembleDebug'
    $tasks += '--no-daemon'

    Write-Host "Running Gradle: .\gradlew.bat $($tasks -join ' ')" -ForegroundColor Cyan
    Push-Location $repoRoot
    try {
        & (Join-Path $repoRoot 'gradlew.bat') @tasks
        if ($LASTEXITCODE -ne 0) {
            throw "Gradle build/tests failed with exit code $LASTEXITCODE."
        }
    } finally {
        Pop-Location
    }
}

if (-not (Test-Path $apk)) {
    throw "APK not found at $apk. Run without -SkipBuild to generate it."
}

$apkSizeMb = [math]::Round((Get-Item $apk).Length / 1MB, 1)

# 2. Deploy mode: ADB fallback vs default zero-ADB LAN update
if ($Adb) {
    $adbExe = Find-Adb
    if (-not $adbExe) {
        throw "adb.exe not found. Install Android Platform-Tools or use default zero-ADB LAN mode (without -Adb)."
    }

    if ($PairAddress -and $PairCode) {
        Write-Host "Pairing with $PairAddress ..." -ForegroundColor Cyan
        & $adbExe pair $PairAddress $PairCode
        if ($LASTEXITCODE -ne 0) { throw "ADB pairing failed." }
    }

    $target = ""
    if (-not $TvIp) {
        $TvIp = Load-SavedTvIp
    }

    Write-Host "Checking mDNS for paired Google TV devices ..." -ForegroundColor Cyan
    $mdnsLines = @(& $adbExe mdns services 2>$null)
    $discovered = @()
    foreach ($line in $mdnsLines) {
        if ($line -match '_adb-tls-connect\._tcp\s+([0-9]+\.[0-9]+\.[0-9]+\.[0-9]+:[0-9]+)') {
            $discovered += $Matches[1]
        }
    }
    if ($discovered.Count -gt 0) {
        if ($TvIp) {
            $match = $discovered | Where-Object { $_.StartsWith("${TvIp}:") } | Select-Object -First 1
            if ($match) { $target = $match }
        }
        if (-not $target) {
            $target = $discovered[0]
        }
        Write-Host "Discovered paired TV via mDNS: $target" -ForegroundColor Green
    }

    if (-not $target) {
        if (-not $TvIp) {
            $TvIp = (Read-Host "Enter your TV's IP address (e.g. 10.0.0.161)").Trim()
        }
        if (-not $TvIp) { throw "TV IP address is required." }
        Save-TvIp $TvIp
        $target = "${TvIp}:${AdbPort}"
    } else {
        $saveIp = ($target -split ':')[0]
        if ($saveIp) { Save-TvIp $saveIp }
    }

    Write-Host "Connecting to $target ..." -ForegroundColor Cyan
    & $adbExe connect $target
    & $adbExe -s $target shell am force-stop com.tvapp | Out-Null

    Write-Host "Installing $apk ($apkSizeMb MB) via ADB ..." -ForegroundColor Cyan
    $installOut = & $adbExe -s $target install -r $apk 2>&1
    Write-Host ($installOut | Out-String).Trim()
    if ($LASTEXITCODE -ne 0 -or ($installOut -join "`n") -notmatch 'Success') {
        Write-Host "First install attempt failed — retrying once ..." -ForegroundColor Yellow
        $installOut = & $adbExe -s $target install -r $apk 2>&1
        Write-Host ($installOut | Out-String).Trim()
        if ($LASTEXITCODE -ne 0 -or ($installOut -join "`n") -notmatch 'Success') {
            throw "ADB install failed on $target."
        }
    }

    Write-Host "Launching AtlasTV on $target ..." -ForegroundColor Green
    & $adbExe -s $target shell am start -n com.tvapp/.MainActivity
    Write-Host "Done! AtlasTV is now running on your TV." -ForegroundColor Green
    exit 0
}

# Default: Zero-ADB LAN APK Self-Update
if (-not $TvIp) {
    $TvIp = Load-SavedTvIp
}
if (-not $TvIp) {
    $TvIp = (Read-Host "Enter your TV's IP address (shown in AtlasTV -> Settings / Search Phone QR)").Trim()
}
if (-not $TvIp) {
    throw "TV IP address is required."
}
$TvIp = $TvIp.Trim()
Save-TvIp $TvIp

$infoUrl = "http://${TvIp}:${LanPort}/api/info"
Write-Host "Checking AtlasTV on $infoUrl ..." -ForegroundColor Cyan
try {
    $info = Invoke-RestMethod -Method Get -Uri $infoUrl -TimeoutSec 5
    if (-not $info.ok) {
        throw "Unexpected response from /api/info."
    }
} catch {
    throw "Could not reach AtlasTV at $infoUrl. Make sure AtlasTV is OPEN on your TV and your PC is on the same Wi-Fi network (or run with -Adb for first-time install)."
}

$uploadUrl = "http://${TvIp}:${LanPort}/api/update-apk"
Write-Host "Sending APK update ($apkSizeMb MB) to $uploadUrl ..." -ForegroundColor Cyan
$curlExe = Get-Command curl.exe -ErrorAction SilentlyContinue | Select-Object -ExpandProperty Source
if ($curlExe) {
    $rawJson = & $curlExe -sS --fail-with-body --max-time 120 -X POST `
        -H "Content-Type: application/vnd.android.package-archive" `
        -H "Expect:" `
        --data-binary "@$apk" `
        $uploadUrl
    if ($LASTEXITCODE -ne 0) {
        throw "curl upload failed (exit $LASTEXITCODE): $rawJson"
    }
    $resp = $rawJson | ConvertFrom-Json
} else {
    $resp = Invoke-RestMethod `
        -Method Post `
        -Uri $uploadUrl `
        -InFile $apk `
        -ContentType 'application/vnd.android.package-archive' `
        -TimeoutSec 120
}

if (-not $resp.ok) {
    $msg = if ($resp.error) { $resp.error } else { "Unknown error" }
    throw "TV rejected APK update: $msg"
}

Write-Host ""
Write-Host "SUCCESS! $($resp.message)" -ForegroundColor Green
Write-Host "Look at your TV screen and click 'Update' / 'Install'." -ForegroundColor Yellow
