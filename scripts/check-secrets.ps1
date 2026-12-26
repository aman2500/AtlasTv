<#
.SYNOPSIS
    Scans AtlasTV's tracked files and working tree for accidentally staged secrets,
    API keys, non-dummy IPTV MAC addresses, portal URLs, serial numbers, or personal credentials.
    Exits 0 if clean, 1 if any findings are detected.
#>
param(
    [switch]$VerboseOutput
)

$ErrorActionPreference = "Stop"
Set-Location (Split-Path -Parent $PSScriptRoot)

$git = Get-Command git -ErrorAction SilentlyContinue | Select-Object -ExpandProperty Source
if (-not $git -and (Test-Path "C:\Program Files\Git\cmd\git.exe")) {
    $git = "C:\Program Files\Git\cmd\git.exe"
}
if (-not $git) { throw "git executable not found." }

$findings = New-Object System.Collections.Generic.List[string]

# 1. Check tracked files for forbidden secret/build/artifact filenames
$trackedFiles = & $git ls-files
$forbiddenFilePatterns = @(
    '(^|/)local\.properties$',
    '(^|/)tv-target\.local\.json$',
    '(^|/)\.secret-denylist\.local$',
    '\.(keystore|jks|pem|p12|pfx|key)$',
    '(^|/)\.env(\.|$)',
    '^showcase/',
    '^release-out/'
)
foreach ($f in $trackedFiles) {
    foreach ($pat in $forbiddenFilePatterns) {
        if ($f -match $pat) {
            $findings.Add("[FORBIDDEN FILE] Tracked file matches secret/artifact rule '$pat': $f")
        }
    }
}

# 2. Scan tracked text files for generic credential & IPTV hardware PII patterns
$allowedDummyMacs = @(
    '00:1A:79:00:00:00',
    '00:1A:79:11:22:33',
    '00:1A:79:44:55:66',
    '00:1A:79:AA:BB:CC',
    '00:1A:79:AA:BB:CD'
)

$allowedDummyHosts = @(
    'portal.example.com',
    'provider.example',
    'demo.local',
    'portal.test',
    'stalker.stbemu.com',
    'localhost',
    '127.0.0.1',
    'host'
)

$allowedDummySerials = @(
    '000000N000001',
    'SN123',
    'SN000000',
    'TESTSERIAL'
)

$secretRules = @(
    @{ Name = 'Real JWT / Bearer Token';   Regex = 'eyJ[A-Za-z0-9_-]{20,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}' },
    @{ Name = 'GitHub Token';              Regex = '(ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}' },
    @{ Name = 'Google / Gemini API Key';   Regex = 'AIza[0-9A-Za-z\-_]{35}' },
    @{ Name = 'AWS Access Key';            Regex = 'AKIA[0-9A-Z]{16}' },
    @{ Name = 'Private Key Block';         Regex = '-----BEGIN [A-Z ]*PRIVATE KEY-----' }
)

# Optional gitignored local denylist (one literal pattern per line)
$localDenylist = @()
if (Test-Path '.secret-denylist.local') {
    $localDenylist = Get-Content '.secret-denylist.local' |
        ForEach-Object { $_.Trim() } |
        Where-Object { $_ -and -not $_.StartsWith('#') }
}

$skipExtensions = @('.jar', '.png', '.jpg', '.jpeg', '.webp', '.ico', '.apk', '.so', '.bin')

foreach ($relPath in $trackedFiles) {
    if ($relPath -eq 'scripts/check-secrets.ps1') { continue }
    $ext = [System.IO.Path]::GetExtension($relPath).ToLowerInvariant()
    if ($ext -in $skipExtensions) { continue }
    if (-not (Test-Path $relPath)) { continue }

    $lines = Get-Content -Path $relPath -ErrorAction SilentlyContinue
    if (-not $lines) { continue }

    for ($i = 0; $i -lt $lines.Count; $i++) {
        $line = $lines[$i]
        $lineNo = $i + 1

        foreach ($rule in $secretRules) {
            if ($line -match $rule.Regex) {
                $findings.Add("[$($rule.Name)] ${relPath}:${lineNo}")
            }
        }

        foreach ($custom in $localDenylist) {
            if ($line.IndexOf($custom, [System.StringComparison]::OrdinalIgnoreCase) -ge 0) {
                $findings.Add("[Local Denylist Match] ${relPath}:${lineNo}")
            }
        }

        # Check Stalker/MAG MAC addresses (00:1A:79:xx:xx:xx) against strict dummy allowlist
        $macMatches = [regex]::Matches($line, '(?i)\b00:1A:79:[0-9A-F]{2}:[0-9A-F]{2}:[0-9A-F]{2}\b')
        foreach ($m in $macMatches) {
            $macUpper = $m.Value.ToUpperInvariant()
            if ($macUpper -notin $allowedDummyMacs) {
                $findings.Add("[Non-Dummy MAG MAC ($macUpper)] ${relPath}:${lineNo}")
            }
        }

        # Check hardcoded portalUrl assignments against dummy host allowlist
        $portalMatches = [regex]::Matches($line, '(?i)portalUrl\s*[:=]\s*"https?://([^/"'':\s]+)')
        foreach ($pm in $portalMatches) {
            $hostName = $pm.Groups[1].Value.ToLowerInvariant()
            if ($hostName -notin $allowedDummyHosts) {
                $findings.Add("[Non-Dummy Portal Host ($hostName)] ${relPath}:${lineNo}")
            }
        }

        # Check hardcoded STB serialNumber assignments (>= 8 alphanumeric chars)
        $serialMatches = [regex]::Matches($line, '(?i)serialNumber\s*[:=]\s*"([A-Za-z0-9]{8,})"')
        foreach ($sm in $serialMatches) {
            $snVal = $sm.Groups[1].Value.ToUpperInvariant()
            if ($snVal -notin $allowedDummySerials) {
                $findings.Add("[Non-Dummy Serial Number ($snVal)] ${relPath}:${lineNo}")
            }
        }
    }
}

# 3. Verify .gitignore still protects local secrets
$gitignoreText = if (Test-Path '.gitignore') { Get-Content '.gitignore' -Raw } else { '' }
foreach ($requiredIgnore in @('local.properties', 'tv-target.local.json', 'showcase/', 'release-out/')) {
    if ($gitignoreText -notmatch [regex]::Escape($requiredIgnore)) {
        $findings.Add("[.gitignore MISSING] '$requiredIgnore' is not listed in .gitignore")
    }
}

if ($findings.Count -gt 0) {
    Write-Host "SECRET HYGIENE CHECK FAILED ($($findings.Count) finding(s)):" -ForegroundColor Red
    foreach ($item in $findings) {
        Write-Host "  - $item" -ForegroundColor Red
    }
    exit 1
}

if ($VerboseOutput) {
    Write-Host "Scanned $($trackedFiles.Count) tracked files." -ForegroundColor Gray
}
Write-Host "PASS: Secret hygiene check clean ($($trackedFiles.Count) tracked files scanned, 0 findings)." -ForegroundColor Green
exit 0
