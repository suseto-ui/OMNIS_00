<#
.SYNOPSIS
    O.M.N.I.S. APEX v4.5.0-GA - Idempotentni aktualizace beziciho OCI serveru a PostgreSQL 17 + Server Vaultu z PowerShell konzole.

.DESCRIPTION
    Provede deterministickou, bezztratovou a opakovane spustitelnou aktualizaci bezici OCI instance:
      1. Lokalni Pre-Flight, Zero-Secret APK Audit, integrita _OMNIS_VAULT a SSH probe.
      2. Bezpecna synchronizace kodu na OCI (GitPull nebo UploadLocal) se zalohou predchoziho stavu pro pripadny rollback.
      3. Audit vsech klicu v /opt/omnis/.env se striktnim zachovanim stavajiciho VAULT_MASTER_KEY a doplnenim pouze chybejicich polozek.
      4. Pred-migracni zaloha PostgreSQL 17 (pg_dump .sql.gz) + zachyceni Pre-Parita snimku (pocty radku + hlava zk_audit_ledger).
      5. Database-First aktualizace: pozastaveni backend/electric, aplikace idempotentniho DDL (init.sql + Vault tabulky) a hesel roli,
         start stacku (volumes zachovany), ORM migrace, doplneni chybejicich Vault seedu a overeni desifrovani vsech slotu.
      6. Post-Parita kontrola 1:1, overeni triggeru a ElectricSQL publikace, test_vault_and_remote_config, HTTPS + RBAC 401 brany
         a volitelny lokalni build Android klienta (-BuildAndroid).

.EXAMPLE
    .\scripts\deploy_oci_ps.ps1
    .\scripts\deploy_oci_ps.ps1 -DryRun
    .\scripts\deploy_oci_ps.ps1 -InteractiveSecrets -BuildAndroid
    .\scripts\deploy_oci_ps.ps1 -SyncMode UploadLocal -AutoRollbackOnFail
#>

#Requires -Version 5.1
[CmdletBinding()]
param(
    [string]$ServerHost = "92.6.161.242",
    [string]$ServerUser = "ubuntu",
    [int]$SshPort = 22,
    [string]$SshKeyPath = "",
    [string]$RemoteDir = "/opt/omnis",
    [string]$DomainName = "omnisbysuseto.duckdns.org",
    [string]$GitBranch = "main",
    [ValidateSet("GitPull", "UploadLocal")]
    [string]$SyncMode = "GitPull",
    [switch]$InteractiveSecrets,
    [switch]$SyncEnvKeysToVault,
    [switch]$IngestOpenData,
    [switch]$BuildAndroid,
    [switch]$SkipLocalTests,
    [switch]$AllowFreshInit,
    [switch]$AutoRollbackOnFail,
    [switch]$DryRun
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

try {
    [Console]::OutputEncoding = [System.Text.Encoding]::UTF8
    $OutputEncoding = [System.Text.Encoding]::UTF8
} catch { }
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12 -bor [Net.SecurityProtocolType]::Tls13

$ScriptStart = Get-Date
$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$LogFile = Join-Path $env:TEMP ("omnis_oci_update_" + $ScriptStart.ToString("yyyyMMdd_HHmmss") + ".log")
$ExpectedVersionCode = 450
$ExpectedVersionName = "4.5.0"

function Write-Log {
    param(
        [Parameter(Mandatory = $true)][string]$Message,
        [ValidateSet("INFO", "GATE", "PASS", "WARN", "ERROR")][string]$Level = "INFO"
    )
    $ts = (Get-Date).ToString("HH:mm:ss")
    $line = "[$ts] [$Level] $Message"
    $color = switch ($Level) {
        "INFO"  { "Gray" }
        "GATE"  { "Cyan" }
        "PASS"  { "Green" }
        "WARN"  { "Yellow" }
        "ERROR" { "Red" }
    }
    Write-Host $line -ForegroundColor $color
    Add-Content -Path $LogFile -Value $line -Encoding UTF8
}

function Assert-CommandExists {
    param([Parameter(Mandatory = $true)][string]$Name)
    $cmd = Get-Command $Name -ErrorAction SilentlyContinue
    if (-not $cmd) {
        throw "Chybi povinny nastroj '$Name' v PATH. Nainstalujte jej a opakujte beh."
    }
    return $cmd.Source
}

function Resolve-SshKey {
    param([string]$RequestedPath)
    if (-not [string]::IsNullOrWhiteSpace($RequestedPath)) {
        if (-not (Test-Path $RequestedPath)) {
            throw "Zadany SSH klic neexistuje: $RequestedPath"
        }
        return (Resolve-Path $RequestedPath).Path
    }
    $candidates = @(
        (Join-Path $env:USERPROFILE ".ssh\omnis_oci_ed25519"),
        (Join-Path $env:USERPROFILE ".ssh\id_ed25519"),
        (Join-Path $env:USERPROFILE ".ssh\id_rsa")
    )
    foreach ($cand in $candidates) {
        if (Test-Path $cand) { return $cand }
    }
    throw "Nebyl nalezen zadny SSH privatni klic ($($candidates -join ', ')). Zadejte -SshKeyPath."
}

function Get-MaskedPreview {
    param([string]$Raw)
    if ([string]::IsNullOrWhiteSpace($Raw)) { return "[NENI NASTAVEN]" }
    $t = $Raw.Trim()
    if ($t.Length -le 10) { return "***" }
    return ($t.Substring(0, 6) + "..." + $t.Substring($t.Length - 4))
}

function New-RandomHex {
    param([int]$ByteLength = 32)
    $bytes = New-Object byte[] $ByteLength
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try {
        $rng.GetBytes($bytes)
    } finally {
        if ($rng -is [IDisposable]) { $rng.Dispose() }
    }
    return ([System.BitConverter]::ToString($bytes) -replace "-", "").ToLowerInvariant()
}

function Test-IsPlaceholder {
    param([string]$Value, [int]$MinLength = 1)
    if ([string]::IsNullOrWhiteSpace($Value)) { return $true }
    $v = $Value.Trim()
    if ($v.Length -lt $MinLength) { return $true }
    $lower = $v.ToLowerInvariant()
    $badPrefixes = @(
        "replace-with-",
        "your-",
        "changeme",
        "dummy",
        "<vas_",
        "super-secret-",
        "securepostgres",
        "secureapprw",
        "secureaudit",
        "securesync",
        "omnis-sync-gateway-shared-secret"
    )
    foreach ($p in $badPrefixes) {
        if ($lower.StartsWith($p)) { return $true }
    }
    if ($v -match "^<.*>$") { return $true }
    return $false
}

function Invoke-RemoteBash {
    param(
        [Parameter(Mandatory = $true)][string]$SshExe,
        [Parameter(Mandatory = $true)][string]$KeyFile,
        [Parameter(Mandatory = $true)][string]$Target,
        [Parameter(Mandatory = $true)][int]$Port,
        [Parameter(Mandatory = $true)][string]$ScriptContent,
        [switch]$CaptureOutput
    )
    $lfScript = ($ScriptContent -replace "`r`n", "`n").TrimEnd("`n") + "`n"
    $tempLocal = [System.IO.Path]::GetTempFileName()
    try {
        $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
        [System.IO.File]::WriteAllText($tempLocal, $lfScript, $utf8NoBom)

        $sshArgs = @(
            "-i", $KeyFile,
            "-p", $Port.ToString(),
            "-o", "BatchMode=yes",
            "-o", "ConnectTimeout=15",
            "-o", "ServerAliveInterval=15",
            "-o", "ServerAliveCountMax=6",
            "-o", "StrictHostKeyChecking=accept-new",
            $Target,
            "tr -d '\r' | sed '1s/^\xef\xbb\xbf//' | bash -s"
        )

        if ($CaptureOutput) {
            $output = Get-Content -Path $tempLocal -Raw -Encoding UTF8 | & $SshExe @sshArgs 2>&1
            $code = $LASTEXITCODE
            if ($code -ne 0) {
                $errText = ($output | Out-String).Trim()
                throw "Vzdaleny SSH prikaz selhal (exit code $code):`n$errText"
            }
            return ($output | Out-String)
        } else {
            $prevPref = $ErrorActionPreference
            $ErrorActionPreference = "Continue"
            try {
                Get-Content -Path $tempLocal -Raw -Encoding UTF8 | & $SshExe @sshArgs 2>&1 | ForEach-Object {
                    $line = $_.ToString()
                    Write-Host $line
                    Add-Content -Path $LogFile -Value $line -Encoding UTF8
                }
                $code = $LASTEXITCODE
            } finally {
                $ErrorActionPreference = $prevPref
            }
            if ($code -ne 0) {
                throw "Vzdaleny SSH skript selhal s exit kodem $code."
            }
        }
    } finally {
        if (Test-Path $tempLocal) { Remove-Item $tempLocal -Force -ErrorAction SilentlyContinue }
    }
}

function Invoke-HttpStatusCheck {
    param(
        [Parameter(Mandatory = $true)][string]$Url,
        [string]$Method = "GET"
    )
    try {
        $resp = Invoke-WebRequest -Uri $Url -Method $Method -UseBasicParsing -TimeoutSec 15
        return @{
            StatusCode = [int]$resp.StatusCode
            Content    = [string]$resp.Content
        }
    } catch {
        $respObj = $_.Exception.Response
        if ($null -ne $respObj) {
            return @{
                StatusCode = [int]$respObj.StatusCode
                Content    = $_.Exception.Message
            }
        }
        throw
    }
}

# ==============================================================================
# HLAVNI EXEKUCNI PIPELINE
# ==============================================================================
$SshExe = ""
$ScpExe = ""
$ResolvedKey = ""
$RemoteTarget = "$ServerUser@$ServerHost"
$PrevCommit = ""
$RemoteEnvBackup = ""
$MutationStarted = $false

try {
    Write-Log "=========================================================================" "GATE"
    Write-Log "O.M.N.I.S. APEX v$ExpectedVersionName - Idempotentni Aktualizace OCI & PG17" "GATE"
    Write-Log "Cilovy server : $RemoteTarget`:$SshPort ($RemoteDir)" "INFO"
    Write-Log "Domena HTTPS  : https://$DomainName" "INFO"
    Write-Log "Sync rezim    : $SyncMode | DryRun: $DryRun | AutoRollback: $AutoRollbackOnFail" "INFO"
    Write-Log "Log soubor    : $LogFile" "INFO"
    Write-Log "=========================================================================" "GATE"

    # --------------------------------------------------------------------------
    # FAZE 1: Lokalni Pre-Flight, Zero-Secret Audit & SSH Probe
    # --------------------------------------------------------------------------
    Write-Log "[Faze 1/6] Lokalni Pre-Flight, Zero-Secret APK Audit & SSH probe..." "GATE"

    $SshExe = Assert-CommandExists "ssh"
    $ScpExe = Assert-CommandExists "scp"
    $GitExe = Assert-CommandExists "git"
    $ResolvedKey = Resolve-SshKey -RequestedPath $SshKeyPath
    Write-Log "SSH klic: $ResolvedKey" "INFO"

    Push-Location $RepoRoot
    try {
        $requiredFiles = @(
            "docker-compose.yml", "Dockerfile", "Caddyfile", ".env.example",
            "backend/db/init.sql", "backend/db/02-apply-role-passwords.sh",
            "backend/security/vault_crypto.py", "backend/vault_config_service.py",
            "backend/remote_config_router.py", "app/build.gradle.kts"
        )
        foreach ($rel in $requiredFiles) {
            if (-not (Test-Path (Join-Path $RepoRoot $rel))) {
                throw "Chybi kriticky soubor projektu: $rel"
            }
        }

        $androidSrc = Join-Path $RepoRoot "app\src"
        $leakedPattern = "(AIza" + "Sy[0-9A-Za-z_-]{20,}|gsk_[0-9A-Za-z]{20,}|sk-or-v1-[0-9A-Za-z]{20,})"
        $leaks = Get-ChildItem -Path $androidSrc -Recurse -File -Include *.kt,*.java,*.xml |
            Select-String -Pattern $leakedPattern -ErrorAction SilentlyContinue
        if ($leaks) {
            $sample = ($leaks | Select-Object -First 3 | ForEach-Object { "$($_.Path):$($_.LineNumber)" }) -join "; "
            throw "ZERO-SECRET VIOLATION: Hardcoded API klic v Android kodu ($sample)!"
        }
        $gradleText = Get-Content (Join-Path $RepoRoot "app\build.gradle.kts") -Raw -Encoding UTF8
        if ($gradleText -match "OMNIS_SYNC_API_KEY|GEMINI_API_KEY") {
            throw "ZERO-SECRET VIOLATION: app/build.gradle.kts nesmi injektovat API klice do BuildConfig!"
        }
        Write-Log "Zero-Secret APK invariant potvrzen (0 klicu v klientovi)." "PASS"

        $pyCmd = Get-Command python -ErrorAction SilentlyContinue
        if (-not $pyCmd) { $pyCmd = Get-Command python3 -ErrorAction SilentlyContinue }
        if ($pyCmd -and -not $SkipLocalTests) {
            $vaultCheckPy = @'
import hashlib, json, sys
from pathlib import Path
topo = json.loads(Path("_OMNIS_VAULT/00_TOPOLOGY_GRAPH.json").read_text(encoding="utf-8"))
for node in topo.get("nodes", []):
    vp = Path(node["vault_path"])
    if not vp.exists():
        print(f"MISSING:{vp}", file=sys.stderr)
        sys.exit(1)
    if hashlib.sha256(vp.read_bytes()).hexdigest() != node.get("integrity_hash"):
        print(f"HASH_MISMATCH:{vp}", file=sys.stderr)
        sys.exit(1)
print(f"VAULT_OK:{len(topo.get('nodes', []))}")
'@
            $pyRes = $vaultCheckPy | & $pyCmd.Source - 2>&1
            if ($LASTEXITCODE -ne 0) { throw "Lokalni overeni _OMNIS_VAULT selhalo: $pyRes" }
            Write-Log "Lokalni _OMNIS_VAULT SHA-256 integrita OK ($pyRes)." "PASS"
        }

        $gitOriginUrl = (& $GitExe remote get-url origin 2>$null | Out-String).Trim()
        if ($SyncMode -eq "GitPull") {
            $dirty = (& $GitExe status --porcelain 2>$null | Out-String).Trim()
            if (-not [string]::IsNullOrWhiteSpace($dirty)) {
                Write-Log "POZOR: Mate necommitnute lokalni zmeny. V rezimu GitPull se nasadi jen stav pushnuty do vetve '$GitBranch'. Pro prime nasazeni lokalnich zmen pouzijte -SyncMode UploadLocal." "WARN"
            }
        }
    } finally {
        Pop-Location
    }

    # Test SSH, HW a overeni bezici OCI instance
    Write-Log "Kontroluji bezici OCI instanci ($RemoteTarget`:$SshPort)..." "INFO"
    $probeOut = Invoke-RemoteBash -SshExe $SshExe -KeyFile $ResolvedKey -Target $RemoteTarget -Port $SshPort -CaptureOutput -ScriptContent @"
set -euo pipefail
echo "DIR_EXISTS=`$([ -d "$RemoteDir" ] && echo yes || echo no)"
echo "ENV_EXISTS=`$([ -f "$RemoteDir/.env" ] && echo yes || echo no)"
echo "PREV_COMMIT=`$(git -C "$RemoteDir" rev-parse HEAD 2>/dev/null || echo "")"
echo "DOCKER_OK=`$(command -v docker >/dev/null 2>&1 && echo yes || echo no)"
echo "FREE_MB=`$(df -Pm / | awk 'NR==2 {print `$4}')"
"@
    Write-Log ("OCI Probe: " + (($probeOut -split "`n" | Where-Object { $_ -match "=" }) -join " | ")) "INFO"

    if ($probeOut -match "DOCKER_OK=no") { throw "Na OCI VM chybi Docker Engine!" }
    if (-not $AllowFreshInit -and ($probeOut -match "DIR_EXISTS=no" -or $probeOut -match "ENV_EXISTS=no")) {
        throw "Na OCI chybi bezici instalace v '$RemoteDir' (nebo .env). Tento postup je urcen pro aktualizaci beziciho OCI. Pokud chcete provest prvni inicializaci, pouzijte -AllowFreshInit."
    }
    if ($probeOut -match "PREV_COMMIT=([0-9a-fA-F]+)") {
        $PrevCommit = $Matches[1]
    }
    if ($probeOut -match "FREE_MB=(\d+)") {
        if ([int]$Matches[1] -lt 2048) { throw "Nedostatek volneho mista na OCI (< 2 GB)." }
    }

    # --------------------------------------------------------------------------
    # FAZE 2: Synchronizace kodu & audit klicu se zachovanim Vaultu
    # --------------------------------------------------------------------------
    Write-Log "[Faze 2/6] Synchronizace kodu a audit klicu v $RemoteDir/.env (zachovani VAULT_MASTER_KEY)..." "GATE"

    if (-not $DryRun) {
        $MutationStarted = $true
        if ($SyncMode -eq "GitPull") {
            Invoke-RemoteBash -SshExe $SshExe -KeyFile $ResolvedKey -Target $RemoteTarget -Port $SshPort -ScriptContent @"
set -euo pipefail
mkdir -p "$RemoteDir"
cd "$RemoteDir"
if [ ! -d ".git" ]; then
    git clone "$gitOriginUrl" "$RemoteDir"
fi
git fetch origin "$GitBranch"
git checkout "$GitBranch"
git pull --ff-only origin "$GitBranch"
chmod +x scripts/*.sh backend/db/*.sh 2>/dev/null || true
echo "Aktualizovano na commit: `$(git rev-parse --short HEAD)"
"@
        } else {
            $tarExe = Assert-CommandExists "tar"
            $archivePath = Join-Path $env:TEMP ("omnis_update_bundle_" + $ScriptStart.ToString("yyyyMMdd_HHmmss") + ".tar.gz")
            try {
                Push-Location $RepoRoot
                try {
                    & $tarExe -czf $archivePath `
                        --exclude=".git" --exclude=".env" --exclude=".env.local" --exclude=".env.server*" `
                        --exclude=".gradle" --exclude="app/build" --exclude="build" `
                        --exclude="release-*" --exclude="__pycache__" --exclude=".venv" `
                        --exclude="*.apk" --exclude="*.aab" --exclude="*.jks" --exclude="*.keystore" .
                    if ($LASTEXITCODE -ne 0) { throw "tar selhal." }
                } finally {
                    Pop-Location
                }
                $remoteTmpTar = "/tmp/omnis_update_bundle.tar.gz"
                & $ScpExe -i $ResolvedKey -P $SshPort -o StrictHostKeyChecking=accept-new $archivePath "${RemoteTarget}:${remoteTmpTar}"
                if ($LASTEXITCODE -ne 0) { throw "SCP upload archivu selhal." }
                Invoke-RemoteBash -SshExe $SshExe -KeyFile $ResolvedKey -Target $RemoteTarget -Port $SshPort -ScriptContent @"
set -euo pipefail
mkdir -p "$RemoteDir"
tar -xzf "$remoteTmpTar" -C "$RemoteDir"
rm -f "$remoteTmpTar"
chmod +x "$RemoteDir"/scripts/*.sh "$RemoteDir"/backend/db/*.sh 2>/dev/null || true
"@
            } finally {
                if (Test-Path $archivePath) { Remove-Item $archivePath -Force -ErrorAction SilentlyContinue }
            }
        }
    }

    # Nacteni a zalohovani stavajiciho .env
    $remoteEnvRaw = Invoke-RemoteBash -SshExe $SshExe -KeyFile $ResolvedKey -Target $RemoteTarget -Port $SshPort -CaptureOutput -ScriptContent @"
set -euo pipefail
if [ -f "$RemoteDir/.env" ]; then cat "$RemoteDir/.env"; fi
"@

    $envMap = [ordered]@{}
    foreach ($line in ($remoteEnvRaw -split "`n")) {
        $trimmed = $line.Trim()
        if ([string]::IsNullOrWhiteSpace($trimmed) -or $trimmed.StartsWith("#")) { continue }
        $eqIdx = $trimmed.IndexOf("=")
        if ($eqIdx -gt 0) {
            $k = $trimmed.Substring(0, $eqIdx).Trim()
            $v = $trimmed.Substring($eqIdx + 1).Trim()
            if (($v.StartsWith('"') -and $v.EndsWith('"')) -or ($v.StartsWith("'") -and $v.EndsWith("'"))) {
                if ($v.Length -ge 2) { $v = $v.Substring(1, $v.Length - 2) }
            }
            $envMap[$k] = $v
        }
    }

    $hadVaultMasterKey = $envMap.Contains("VAULT_MASTER_KEY") -and -not (Test-IsPlaceholder $envMap["VAULT_MASTER_KEY"] 24)
    $envUpdated = $false
    $generatedKeys = New-Object System.Collections.Generic.List[string]

    function Ensure-MissingEnvKey {
        param([string]$KeyName, [string]$GeneratedVal, [int]$MinLen = 1)
        $current = if ($envMap.Contains($KeyName)) { [string]$envMap[$KeyName] } else { "" }
        if (Test-IsPlaceholder -Value $current -MinLength $MinLen) {
            $envMap[$KeyName] = $GeneratedVal
            $script:envUpdated = $true
            $script:generatedKeys.Add($KeyName)
        }
    }

    $envMap["ENV"] = "production"
    $envMap["USE_OSS_POSTGRES_SYNC"] = "true"
    if (-not $envMap.Contains("REQUIRE_APP_CHECK") -or [string]::IsNullOrWhiteSpace($envMap["REQUIRE_APP_CHECK"])) {
        $envMap["REQUIRE_APP_CHECK"] = "false"; $envUpdated = $true
    }
    $envMap["AGE_GRAPH_NAME"] = "omnis_causal_graph"
    $envMap["DOMAIN_NAME"] = $DomainName

    $envMap["POSTGRES_DB"] = if ($envMap.Contains("POSTGRES_DB") -and $envMap["POSTGRES_DB"]) { $envMap["POSTGRES_DB"] } else { "omnis_db" }
    $envMap["POSTGRES_USER"] = if ($envMap.Contains("POSTGRES_USER") -and $envMap["POSTGRES_USER"]) { $envMap["POSTGRES_USER"] } else { "postgres" }
    $envMap["POSTGRES_APP_USER"] = "omnis_app_rw"
    $envMap["POSTGRES_AUDIT_USER"] = "omnis_audit_append"
    $envMap["POSTGRES_SYNC_USER"] = "omnis_sync_repl"

    Ensure-MissingEnvKey -KeyName "POSTGRES_PASSWORD"       -GeneratedVal (New-RandomHex 16) -MinLen 16
    Ensure-MissingEnvKey -KeyName "POSTGRES_APP_PASSWORD"   -GeneratedVal (New-RandomHex 16) -MinLen 16
    Ensure-MissingEnvKey -KeyName "POSTGRES_AUDIT_PASSWORD" -GeneratedVal (New-RandomHex 16) -MinLen 16
    Ensure-MissingEnvKey -KeyName "POSTGRES_SYNC_PASSWORD"  -GeneratedVal (New-RandomHex 16) -MinLen 16

    $expectedDbUrl = "postgresql+asyncpg://$($envMap['POSTGRES_APP_USER']):$($envMap['POSTGRES_APP_PASSWORD'])@db:5432/$($envMap['POSTGRES_DB'])"
    $expectedAuditUrl = "postgresql+asyncpg://$($envMap['POSTGRES_AUDIT_USER']):$($envMap['POSTGRES_AUDIT_PASSWORD'])@db:5432/$($envMap['POSTGRES_DB'])"
    if (-not $envMap.Contains("DATABASE_URL") -or $envMap["DATABASE_URL"] -ne $expectedDbUrl) {
        $envMap["DATABASE_URL"] = $expectedDbUrl; $envUpdated = $true
    }
    if (-not $envMap.Contains("AUDIT_DATABASE_URL") -or $envMap["AUDIT_DATABASE_URL"] -ne $expectedAuditUrl) {
        $envMap["AUDIT_DATABASE_URL"] = $expectedAuditUrl; $envUpdated = $true
    }

    $envMap["ELECTRIC_URL"] = "http://electric:3000"
    $envMap["ELECTRIC_INSECURE"] = "false"
    Ensure-MissingEnvKey -KeyName "ELECTRIC_SECRET"    -GeneratedVal (New-RandomHex 24) -MinLen 24
    Ensure-MissingEnvKey -KeyName "SECRET_KEY"         -GeneratedVal (New-RandomHex 32) -MinLen 24
    Ensure-MissingEnvKey -KeyName "AUDIT_HMAC_KEY"     -GeneratedVal (New-RandomHex 32) -MinLen 24
    Ensure-MissingEnvKey -KeyName "OMNIS_SYNC_API_KEY" -GeneratedVal (New-RandomHex 24) -MinLen 24

    # Kriticke: pokud VAULT_MASTER_KEY jiz existuje, NIKDY jej neprepisujeme
    if (-not $hadVaultMasterKey) {
        Ensure-MissingEnvKey -KeyName "VAULT_MASTER_KEY" -GeneratedVal (New-RandomHex 32) -MinLen 24
    } else {
        Write-Log "Stavajici VAULT_MASTER_KEY zachovan beze zmeny ($(Get-MaskedPreview $envMap['VAULT_MASTER_KEY']))." "PASS"
    }

    if (-not $envMap.Contains("GEMMA4_API_BASE_URL") -or [string]::IsNullOrWhiteSpace($envMap["GEMMA4_API_BASE_URL"])) {
        $envMap["GEMMA4_API_BASE_URL"] = "http://host.docker.internal:11434/v1"; $envUpdated = $true
    }
    if (-not $envMap.Contains("GEMMA4_MODEL_NAME") -or [string]::IsNullOrWhiteSpace($envMap["GEMMA4_MODEL_NAME"])) {
        $envMap["GEMMA4_MODEL_NAME"] = "gemma4:e4b"; $envUpdated = $true
    }

    if ($InteractiveSecrets) {
        $promptTargets = @(
            @{ Key = "DUCKDNS_TOKEN";      Label = "DuckDNS Token" },
            @{ Key = "GEMINI_API_KEY";     Label = "Gemini API Key (Primary)" },
            @{ Key = "GEMINI_API_KEY_2";   Label = "Gemini API Key 2 (Backup)" },
            @{ Key = "GROQ_API_KEY";       Label = "Groq API Key" },
            @{ Key = "OPENROUTER_API_KEY"; Label = "OpenRouter API Key" },
            @{ Key = "GOOGLE_CLIENT_ID";   Label = "Google OAuth Client ID (volitelne)" }
        )
        foreach ($pt in $promptTargets) {
            $curVal = if ($envMap.Contains($pt.Key)) { [string]$envMap[$pt.Key] } else { "" }
            $preview = if (Test-IsPlaceholder $curVal 4) { "NENASTAVEN" } else { Get-MaskedPreview $curVal }
            $secInput = Read-Host -Prompt "$($pt.Label) [$preview] (Enter = zachovat)" -AsSecureString
            if ($secInput.Length -gt 0) {
                $bstr = [System.Runtime.InteropServices.Marshal]::SecureStringToBSTR($secInput)
                try { $plain = [System.Runtime.InteropServices.Marshal]::PtrToStringAuto($bstr).Trim() }
                finally { [System.Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }
                if (-not [string]::IsNullOrWhiteSpace($plain)) {
                    $envMap[$pt.Key] = $plain
                    $envUpdated = $true
                }
            }
        }
    }

    foreach ($auditKey in @(
        "POSTGRES_PASSWORD", "POSTGRES_APP_PASSWORD", "POSTGRES_AUDIT_PASSWORD", "POSTGRES_SYNC_PASSWORD",
        "ELECTRIC_SECRET", "SECRET_KEY", "AUDIT_HMAC_KEY", "OMNIS_SYNC_API_KEY", "VAULT_MASTER_KEY",
        "DUCKDNS_TOKEN", "GEMINI_API_KEY", "GEMINI_API_KEY_2", "GROQ_API_KEY", "OPENROUTER_API_KEY"
    )) {
        $val = if ($envMap.Contains($auditKey)) { [string]$envMap[$auditKey] } else { "" }
        $state = if (Test-IsPlaceholder $val 8) { "CHYBI" } else { Get-MaskedPreview $val }
        Write-Log ("  Klic {0,-24}: {1}" -f $auditKey, $state) "INFO"
    }

    if ($generatedKeys.Count -gt 0) {
        Write-Log ("Doplnene chybejici klice: " + ($generatedKeys -join ", ")) "WARN"
    }

    if (-not $DryRun) {
        $backupStamp = (Get-Date).ToString("yyyyMMdd_HHmmss")
        $RemoteEnvBackup = "$RemoteDir/backups/env.bak.$backupStamp"
        Invoke-RemoteBash -SshExe $SshExe -KeyFile $ResolvedKey -Target $RemoteTarget -Port $SshPort -ScriptContent @"
set -euo pipefail
mkdir -p "$RemoteDir/backups"
if [ -f "$RemoteDir/.env" ]; then
    cp "$RemoteDir/.env" "$RemoteEnvBackup"
    chmod 600 "$RemoteEnvBackup"
fi
"@
        if ($envUpdated) {
            $sb = New-Object System.Text.StringBuilder
            [void]$sb.AppendLine("# O.M.N.I.S. APEX v4.5.0-GA - OCI Sovereign Production Environment")
            foreach ($entry in $envMap.GetEnumerator()) {
                [void]$sb.AppendLine("$($entry.Key)=$($entry.Value)")
            }
            $tmpEnv = [System.IO.Path]::GetTempFileName()
            try {
                $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
                [System.IO.File]::WriteAllText($tmpEnv, ($sb.ToString() -replace "`r`n", "`n"), $utf8NoBom)
                & $ScpExe -i $ResolvedKey -P $SshPort -o StrictHostKeyChecking=accept-new $tmpEnv "${RemoteTarget}:${RemoteDir}/.env"
                if ($LASTEXITCODE -ne 0) { throw "SCP zapis .env selhal." }
                Invoke-RemoteBash -SshExe $SshExe -KeyFile $ResolvedKey -Target $RemoteTarget -Port $SshPort -ScriptContent "chmod 600 '$RemoteDir/.env'"
                Write-Log "Aktualizovany .env ulozen (puvodni zalohovan do $RemoteEnvBackup)." "PASS"
            } finally {
                if (Test-Path $tmpEnv) { Remove-Item $tmpEnv -Force -ErrorAction SilentlyContinue }
            }
        } else {
            Write-Log "Stavajici .env je kompletni, ponechavam beze zmeny (zaloha: $RemoteEnvBackup)." "PASS"
        }
    }

    if ($DryRun) {
        Write-Log "[DryRun] Validace skoncila bez mutace OCI kontejneru nebo PostgreSQL 17." "PASS"
        return
    }

    # --------------------------------------------------------------------------
    # FAZE 3 & 4 & 5: PG17 Zaloha, Pre-Parita, Database-First Migrace, Post-Parita
    # --------------------------------------------------------------------------
    Write-Log "[Faze 3-5/6] Zaloha DB, Pre/Post-Parita, Database-First migrace & Server Vault..." "GATE"

    $syncKeysFlag = if ($SyncEnvKeysToVault) { "true" } else { "false" }
    $ingestFlag = if ($IngestOpenData) { "true" } else { "false" }
    $hadVaultMasterFlag = if ($hadVaultMasterKey) { "true" } else { "false" }

    $migrationBash = @"
set -euo pipefail
cd "$RemoteDir"

LOCK_FILE="/tmp/omnis_deploy.lock"
exec 200>"`$LOCK_FILE"
flock -n 200 || { echo "ERROR: Jiz bezi jina instance deploymentu." >&2; exit 1; }

mkdir -p backups duckdns
set -a
source .env
set +a

if [ -f "scripts/pre_deletion_gate.sh" ]; then
    chmod +x scripts/pre_deletion_gate.sh scripts/verify_and_clean_legacy.sh 2>/dev/null || true
    bash scripts/pre_deletion_gate.sh
fi

# Zajisteni beziciho db kontejneru bez mazani volumes (NIKDY down -v)
docker compose up -d db
DB_READY=0
for i in `$(seq 1 45); do
    if docker compose exec -T db pg_isready -U "`${POSTGRES_USER:-postgres}" -d "`${POSTGRES_DB:-omnis_db}" >/dev/null 2>&1; then
        DB_READY=1
        break
    fi
    sleep 2
done
[ "`$DB_READY" -eq 1 ] || { echo "ERROR: PostgreSQL 17 nenabehl." >&2; exit 1; }

capture_parity() {
    local out_file="`$1"
    docker compose exec -T db psql -v ON_ERROR_STOP=1 -At -F `$'\t' -U "`${POSTGRES_USER:-postgres}" -d "`${POSTGRES_DB:-omnis_db}" <<'SQL' > "`$out_file"
DO `$`$
DECLARE
    tbl TEXT;
    cnt BIGINT;
    tables_list TEXT[] := ARRAY[
        'users', 'conversations', 'messages', 'goals',
        'rag_memory_64d', 'tensor_states_8d', 'causal_nodes',
        'causal_edges', 'zk_audit_ledger', 'secret_vault',
        'runtime_config', 'model_registry', 'prompt_policies'
    ];
BEGIN
    CREATE TEMP TABLE IF NOT EXISTS _omnis_parity (tbl TEXT PRIMARY KEY, cnt BIGINT) ON COMMIT DROP;
    TRUNCATE _omnis_parity;
    FOREACH tbl IN ARRAY tables_list LOOP
        IF to_regclass('public.' || tbl) IS NOT NULL THEN
            EXECUTE format('SELECT count(*) FROM public.%I', tbl) INTO cnt;
            INSERT INTO _omnis_parity(tbl, cnt) VALUES (tbl, cnt);
        ELSE
            INSERT INTO _omnis_parity(tbl, cnt) VALUES (tbl, -1);
        END IF;
    END LOOP;
END `$`$;
SELECT tbl, cnt FROM _omnis_parity ORDER BY tbl;
SQL
}

# Pre-migracni zaloha + Pre-Parita snimek (pred zastavenim sluzeb / DDL)
PRE_PARITY="/tmp/omnis_pre_parity.tsv"
POST_PARITY="/tmp/omnis_post_parity.tsv"
DUMP_FILE="backups/omnis_db_pre_deploy_`$(date +%Y%m%d_%H%M%S).sql.gz"
echo "[DB Backup] Zalohuji PostgreSQL 17 do `$DUMP_FILE..."
docker compose exec -T db pg_dump -U "`${POSTGRES_USER:-postgres}" "`${POSTGRES_DB:-omnis_db}" | gzip > "`$DUMP_FILE"
ls -1t backups/omnis_db_pre_deploy_*.sql.gz 2>/dev/null | tail -n +11 | xargs -r rm -f
capture_parity "`$PRE_PARITY"

ZK_HEAD_PRE=`$(docker compose exec -T db psql -At -U "`${POSTGRES_USER:-postgres}" -d "`${POSTGRES_DB:-omnis_db}" -c "SELECT COALESCE((SELECT seq_id::text || ':' || commitment_hash FROM public.zk_audit_ledger ORDER BY seq_id DESC LIMIT 1), 'EMPTY');" 2>/dev/null || echo "NONE")
echo "ZK_HEAD_PRE=`$ZK_HEAD_PRE"

# Bezpecne zastaveni pouze backend + electric (db zustava nedotcena)
echo "[Database-First] Zastavuji backend a electric pro cistou aktualizaci schematu..."
docker compose stop backend electric 2>/dev/null || true

# Build novych obrazu
docker compose build --pull

# Idempotentni aplikace DDL & hesel roli
echo "[DB Migrate] Aplikuji 01-init.sql a hesla roli..."
docker compose exec -T db psql -v ON_ERROR_STOP=1 -U "`${POSTGRES_USER:-postgres}" -d "`${POSTGRES_DB:-omnis_db}" -f /docker-entrypoint-initdb.d/01-init.sql
docker compose exec -T db bash /docker-entrypoint-initdb.d/02-apply-role-passwords.sh

# Start aktualizovanych sluzeb
docker compose up -d --remove-orphans

STACK_OK=0
for i in `$(seq 1 45); do
    if docker compose exec -T backend python3 -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8000/readyz', timeout=3)" >/dev/null 2>&1 \
       && docker compose exec -T electric curl -sf http://127.0.0.1:3000/v1/health >/dev/null 2>&1; then
        STACK_OK=1
        break
    fi
    sleep 3
done
[ "`$STACK_OK" -eq 1 ] || { echo "ERROR: backend nebo electric neprosly healthcheckem!" >&2; exit 1; }

# ORM migrace + zachovani Vault klicu + kontrola desifrovatelnosti
echo "[Vault & ORM] Synchronizuji modely a overuji desifrovani vsech slotu..."
docker compose exec -T -e SYNC_ENV_KEYS_TO_VAULT="$syncKeysFlag" -e HAD_VAULT_MASTER_KEY="$hadVaultMasterFlag" backend python3 - <<'PYEOF'
import asyncio, hashlib, hmac, os
from sqlalchemy import select
from backend.database import init_db, async_session_factory
from backend.models import SecretVaultEntry
from backend.security.env_secrets import _SECRET_CACHE
from backend.security.vault_crypto import decrypt_secret, encrypt_secret, mask_secret
from backend.vault_config_service import _discover_env_vault_seeds, reload_runtime_key_pools, seed_defaults_and_reload_vault

async def run():
    await init_db()
    if async_session_factory is None:
        raise RuntimeError("async_session_factory je None!")
    async with async_session_factory() as session:
        # Pokud jiz existovaly zaznamy v secret_vault pred prvnim nastavenim VAULT_MASTER_KEY,
        # overime desifrovani a pripadne bezpecne re-sifrujeme ze stareho odvozeneho KEK na novy KEK.
        res_pre = await session.execute(select(SecretVaultEntry))
        existing_entries = res_pre.scalars().all()
        if existing_entries and os.getenv("HAD_VAULT_MASTER_KEY") == "false":
            for e in existing_entries:
                try:
                    decrypt_secret(e.encrypted_value)
                except Exception:
                    new_mk = os.environ.pop("VAULT_MASTER_KEY", "")
                    _SECRET_CACHE.pop("VAULT_MASTER_KEY", None)
                    try:
                        plain = decrypt_secret(e.encrypted_value)
                    finally:
                        if new_mk:
                            os.environ["VAULT_MASTER_KEY"] = new_mk
                            _SECRET_CACHE["VAULT_MASTER_KEY"] = new_mk
                    e.encrypted_value = encrypt_secret(plain)
                    e.rotated_by = "auto_kek_migration"
            await session.commit()

        # Doplni POUZE chybejici seedy (zachovava stavajici Vault klice a rotace)
        await seed_defaults_and_reload_vault(session)

        if os.getenv("SYNC_ENV_KEYS_TO_VAULT") == "true":
            for slot_name, provider, raw_val, prio in _discover_env_vault_seeds():
                res = await session.execute(select(SecretVaultEntry).where(SecretVaultEntry.slot_name == slot_name))
                ex = res.scalar_one_or_none()
                if ex:
                    ex.encrypted_value = encrypt_secret(raw_val)
                    ex.masked_preview = mask_secret(raw_val)
                    ex.is_active = True
                    ex.status = "ACTIVE"
                    ex.rotated_by = "oci_ps_explicit_sync"
                else:
                    session.add(SecretVaultEntry(
                        slot_name=slot_name, provider=provider,
                        encrypted_value=encrypt_secret(raw_val),
                        masked_preview=mask_secret(raw_val), is_active=True,
                        priority=prio, status="ACTIVE", rotated_by="oci_ps_explicit_sync",
                    ))
            await session.commit()
            await reload_runtime_key_pools(session)

        # Overeni desifrovatelnosti vsech aktivnich zaznamu trezoru
        res_all = await session.execute(select(SecretVaultEntry))
        all_rows = res_all.scalars().all()
        for row in all_rows:
            plain = decrypt_secret(row.encrypted_value)
            if not plain:
                raise RuntimeError(f"Desifrovani slotu {row.slot_name} selhalo!")
        print(f"VAULT_DECRYPT_VERIFIED={len(all_rows)}")

asyncio.run(run())
PYEOF

if [ "$ingestFlag" = "true" ]; then
    docker compose exec -T backend python3 /app/scripts/ingest_open_data.py
fi

# Post-Parita kontrola 1:1
capture_parity "`$POST_PARITY"
python3 - "`$PRE_PARITY" "`$POST_PARITY" <<'PYEOF'
import sys
def load(p):
    out = {}
    with open(p, encoding="utf-8") as f:
        for line in f:
            parts = line.strip().split("\t")
            if len(parts) == 2:
                out[parts[0]] = int(parts[1])
    return out

pre, post = load(sys.argv[1]), load(sys.argv[2])
errs = []
for tbl, p_cnt in pre.items():
    n_cnt = post.get(tbl, -1)
    if n_cnt < 0:
        errs.append(f"Chybi tabulka {tbl}")
    elif p_cnt >= 0 and n_cnt < p_cnt:
        errs.append(f"ZTRATA DAT v {tbl}: pred={p_cnt} po={n_cnt}")
    print(f"PARITY {tbl}: pred={p_cnt} -> po={n_cnt}")
for req in ("secret_vault", "runtime_config", "model_registry", "prompt_policies"):
    if post.get(req, -1) < 0:
        errs.append(f"Chybi nova Vault tabulka {req}")
if errs:
    print("PARITY_FAIL:", "; ".join(errs), file=sys.stderr)
    sys.exit(1)
print("PARITY_1_TO_1=OK")
PYEOF
rm -f "`$PRE_PARITY" "`$POST_PARITY"

# Overeni triggeru, rozsireni a publikace
docker compose exec -T db psql -v ON_ERROR_STOP=1 -U "`${POSTGRES_USER:-postgres}" -d "`${POSTGRES_DB:-omnis_db}" -c "
SELECT extname, extversion FROM pg_extension WHERE extname IN ('vector', 'age', 'pgcrypto') ORDER BY extname;
SELECT tgname FROM pg_trigger WHERE tgrelid = 'public.zk_audit_ledger'::regclass AND NOT tgisinternal ORDER BY tgname;
SELECT pubname, pg_get_userbyid(pubowner) AS owner FROM pg_publication WHERE pubname = 'electric_publication_default';
"

# Testy trezoru uvnitr backend kontejneru
docker compose exec -T backend python3 -m unittest backend/tests/test_vault_and_remote_config.py -v

if [ -n "`${DUCKDNS_TOKEN:-}" ] && [[ "`${DUCKDNS_TOKEN}" != your-* ]]; then
    SUBDOMAIN="`${DOMAIN_NAME%%.duckdns.org}"
    curl -fsS "https://www.duckdns.org/update?domains=`${SUBDOMAIN}&token=`${DUCKDNS_TOKEN}&ip=" -o duckdns/duck.log || echo "WARN: DuckDNS update selhal."
fi

docker system prune -f >/dev/null 2>&1 || true
docker compose ps
"@

    Invoke-RemoteBash -SshExe $SshExe -KeyFile $ResolvedKey -Target $RemoteTarget -Port $SshPort -ScriptContent $migrationBash
    Write-Log "PostgreSQL 17 migrace, paritni kontrola 1:1 a Server Vault overeny." "PASS"

    # --------------------------------------------------------------------------
    # FAZE 5b & 6: E2E HTTPS + RBAC Overeni & Volitelny Build Android klienta
    # --------------------------------------------------------------------------
    Write-Log "[Faze 6/6] E2E overeni HTTPS, Client-Gate & RBAC 401 bran..." "GATE"

    $syncApiKey = [string]$envMap["OMNIS_SYNC_API_KEY"]
    Invoke-RemoteBash -SshExe $SshExe -KeyFile $ResolvedKey -Target $RemoteTarget -Port $SshPort -ScriptContent @"
set -euo pipefail
curl -fsS http://127.0.0.1:8000/livez >/dev/null
curl -fsS http://127.0.0.1:8000/readyz >/dev/null
curl -fsS http://127.0.0.1:8000/healthz >/dev/null
curl -fsS http://127.0.0.1:8000/api/v1/health >/dev/null
curl -fsS http://127.0.0.1:8000/sync/health/ping >/dev/null
curl -fsS http://127.0.0.1:8000/api/v1/client-gate >/dev/null
C_BOOT=`$(curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:8000/api/v1/config/bootstrap)
C_VAULT=`$(curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:8000/api/v1/admin/vault/keys)
[ "`$C_BOOT" = "401" ] && [ "`$C_VAULT" = "401" ] || { echo "ERROR: RBAC 401 selhal (`$C_BOOT / `$C_VAULT)" >&2; exit 1; }
curl -fsS -X POST http://127.0.0.1:8000/api/v1/inference/analyze \
    -H "Content-Type: application/json" -H "X-OMNIS-API-KEY: $syncApiKey" \
    -d '{"query":"Idempotent parity probe","domain_scores":{"SYS":0.9,"SEC":0.9,"LAW":0.88,"ECON":0.85,"PSYCH":0.8,"ECO":0.78,"PHYS":0.82,"SOC":0.81},"priority_profile":"Balanced Core","latency_ms":10}' >/dev/null
echo "LOCAL_E2E_OK=true"
"@

    $baseHttps = "https://$DomainName"
    $httpsOk = $false
    for ($attempt = 1; $attempt -le 5; $attempt++) {
        try {
            $h1 = Invoke-HttpStatusCheck "$baseHttps/readyz"
            $h2 = Invoke-HttpStatusCheck "$baseHttps/api/v1/health"
            $h3 = Invoke-HttpStatusCheck "$baseHttps/sync/health/ping"
            $hGate = Invoke-HttpStatusCheck "$baseHttps/api/v1/client-gate"
            $hUnauth = Invoke-HttpStatusCheck "$baseHttps/api/v1/config/bootstrap"
            if ($h1.StatusCode -eq 200 -and $h2.StatusCode -eq 200 -and $h3.StatusCode -eq 200 -and $hGate.StatusCode -eq 200 -and $hUnauth.StatusCode -eq 401) {
                $gateObj = $hGate.Content | ConvertFrom-Json
                Write-Log "HTTPS Caddy TLS + /readyz + Client-Gate (min_ver=$($gateObj.min_supported_version_code), online_only=$($gateObj.online_only)) + RBAC 401 OK!" "PASS"
                $httpsOk = $true
                break
            }
        } catch {
            Write-Log "Cekam na HTTPS odpoved ($attempt/5): $($_.Exception.Message)" "WARN"
            Start-Sleep -Seconds 5
        }
    }
    if (-not $httpsOk) { throw "Externi HTTPS overeni na $baseHttps selhalo." }

    if ($BuildAndroid) {
        Write-Log "Sestavuji Android klienta proti $baseHttps..." "INFO"
        Push-Location $RepoRoot
        try {
            $gradleCmd = if (Test-Path ".\gradlew.bat") { ".\gradlew.bat" } else { Assert-CommandExists "gradle" }
            & $gradleCmd :app:testDebugUnitTest --no-daemon
            if ($LASTEXITCODE -ne 0) { throw "Android unit testy selhaly!" }
            & $gradleCmd :app:assembleRelease :app:bundleRelease "-POMNIS_BACKEND_URL=$baseHttps" --no-daemon
            if ($LASTEXITCODE -ne 0) { throw "Android Release build selhal!" }
            Write-Log "Android Release AAB & APK uspesne sestaveny." "PASS"
        } finally {
            Pop-Location
        }
    }

    $elapsed = [int]((Get-Date) - $ScriptStart).TotalSeconds
    Write-Log "=========================================================================" "PASS"
    Write-Log "IDEMPOTENTNI AKTUALIZACE OCI DOKONCENA BEZ ZTRATY DAT ZA ${elapsed}s!" "PASS"
    Write-Log "Backend HTTPS : $baseHttps" "PASS"
    Write-Log "Client Gate   : $baseHttps/api/v1/client-gate" "PASS"
    Write-Log "Plny log      : $LogFile" "INFO"
    Write-Log "=========================================================================" "PASS"
}
catch {
    Write-Log "SELHANI AKTUALIZACE: $($_.Exception.Message)" "ERROR"
    if ($MutationStarted -and $SshExe -and $ResolvedKey -and -not $DryRun) {
        try {
            Invoke-RemoteBash -SshExe $SshExe -KeyFile $ResolvedKey -Target $RemoteTarget -Port $SshPort -ScriptContent @"
cd "$RemoteDir" 2>/dev/null || exit 0
docker compose ps || true
docker compose logs --tail=50 backend db electric caddy || true
"@
        } catch { }

        if ($AutoRollbackOnFail) {
            Write-Log "Spoustim automaticky Rollback (.env + kod + restart stabilnich sluzeb)..." "WARN"
            try {
                Invoke-RemoteBash -SshExe $SshExe -KeyFile $ResolvedKey -Target $RemoteTarget -Port $SshPort -ScriptContent @"
set -euo pipefail
cd "$RemoteDir"
if [ -n "$RemoteEnvBackup" ] && [ -f "$RemoteEnvBackup" ]; then
    cp "$RemoteEnvBackup" "$RemoteDir/.env"
    chmod 600 "$RemoteDir/.env"
fi
if [ -n "$PrevCommit" ] && [ -d ".git" ]; then
    git checkout "$PrevCommit"
fi
docker compose up -d --build --remove-orphans
"@
                Write-Log "Automaticky Rollback uspesne proveden." "PASS"
            } catch {
                Write-Log "Automaticky Rollback selhal: $($_.Exception.Message)" "ERROR"
            }
        }
    }
    Write-Log "Manualni Rollback: .env zaloha '$RemoteEnvBackup', commit '$PrevCommit', DB dump v '$RemoteDir/backups/'." "WARN"
    Write-Log "Kompletni log: $LogFile" "INFO"
    exit 1
}
