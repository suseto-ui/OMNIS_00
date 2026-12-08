<#
.SYNOPSIS
    O.M.N.I.S. APEX v4.5.0-GA — Kompletni nasazovaci skript pro Oracle Cloud (OCI) a PostgreSQL 17 + Vault z PowerShell konzole.

.DESCRIPTION
    Provede kompletni, deterministicke a chybove osetrene nasazeni aktualni verze aplikace (Zero-Secret Thin Client + Server Vault):
      1. Lokalni Pre-Flight & Zero-Secret APK Audit (bez API klicu v Kotlin kodu, kontrola _OMNIS_VAULT SHA-256).
      2. Overeni SSH konektivity a prav klice na OCI VM (ubuntu@92.6.161.242).
      3. Kompletni audit, validace a bezpecne doplneni vsech klicu v /opt/omnis/.env
         (VAULT_MASTER_KEY, SECRET_KEY, AUDIT_HMAC_KEY, OMNIS_SYNC_API_KEY, ELECTRIC_SECRET, PG17 hesla, LLM klice, DuckDNS).
      4. Bezpecna synchronizace kodu na OCI (GitPull nebo UploadLocal bez lokalniho .env) + pre-deployment PostgreSQL 17 zaloha.
      5. Sestaveni Docker Compose stacku (db, electric, backend, caddy), idempotentni aktualizace PostgreSQL 17 schematu
         (init.sql, role, pgvector, Apache AGE, ElectricSQL publikace, secret_vault, runtime_config, model_registry, prompt_policies),
         SQLAlchemy migrace sloupcu a synchronizace Server Vaultu.
      6. End-to-End verifikace lokalne na OCI i externe pres HTTPS (healthz, PG17, ElectricSQL, client-gate, RBAC 401 brany, AKGE-8D inference).
      7. Volitelne sestaveni Android klienta (-BuildAndroid) s overenim Zero-Secret konfigurace.

.EXAMPLE
    .\scripts\deploy_oci_ps.ps1
    .\scripts\deploy_oci_ps.ps1 -InteractiveSecrets -SyncEnvKeysToVault -IngestOpenData
    .\scripts\deploy_oci_ps.ps1 -SyncMode UploadLocal -BuildAndroid
    .\scripts\deploy_oci_ps.ps1 -DryRun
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
    [switch]$DryRun
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

# Zajisteni UTF-8 vystupu a TLS 1.2+ pro Windows PowerShell 5.1
try {
    [Console]::OutputEncoding = [System.Text.Encoding]::UTF8
    $OutputEncoding = [System.Text.Encoding]::UTF8
} catch { }
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12 -bor [Net.SecurityProtocolType]::Tls13

$ScriptStart = Get-Date
$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$LogFile = Join-Path $env:TEMP ("omnis_oci_deploy_" + $ScriptStart.ToString("yyyyMMdd_HHmmss") + ".log")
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
        throw "Chybi povinny nastroj '$Name' v PATH. Nainstalujte jej (napr. OpenSSH Client / Git for Windows) a opakujte beh."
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
        if (Test-Path $cand) {
            return $cand
        }
    }
    throw "Nebyl nalezen zadny SSH privatni klic (zkouseno: $($candidates -join ', ')). Zadejte parametr -SshKeyPath."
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
            "tr -d '\r' | bash -s"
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
$DeploySucceeded = $false

try {
    Write-Log "=========================================================================" "GATE"
    Write-Log "O.M.N.I.S. APEX v$ExpectedVersionName (Code: $ExpectedVersionCode) — OCI & PostgreSQL 17 Deploy (PS)" "GATE"
    Write-Log "Cilovy server : $RemoteTarget`:$SshPort ($RemoteDir)" "INFO"
    Write-Log "Domena HTTPS  : https://$DomainName" "INFO"
    Write-Log "Sync rezim    : $SyncMode | DryRun: $DryRun" "INFO"
    Write-Log "Log soubor    : $LogFile" "INFO"
    Write-Log "=========================================================================" "GATE"

    # --------------------------------------------------------------------------
    # FAZE 1: Lokalni Pre-Flight, Zero-Secret Audit & SSH Konektivita
    # --------------------------------------------------------------------------
    Write-Log "[Faze 1/6] Lokalni Pre-Flight, Zero-Secret APK Audit & SSH kontrola..." "GATE"

    $SshExe = Assert-CommandExists "ssh"
    $ScpExe = Assert-CommandExists "scp"
    $GitExe = Assert-CommandExists "git"
    $ResolvedKey = Resolve-SshKey -RequestedPath $SshKeyPath
    Write-Log "Pouzity SSH klic: $ResolvedKey" "INFO"

    Push-Location $RepoRoot
    try {
        # 1.1 Kontrola klíčových souborů projektu
        $requiredFiles = @(
            "docker-compose.yml",
            "Dockerfile",
            "Caddyfile",
            ".env.example",
            "backend/db/init.sql",
            "backend/db/02-apply-role-passwords.sh",
            "backend/security/vault_crypto.py",
            "backend/vault_config_service.py",
            "backend/remote_config_router.py",
            "app/build.gradle.kts"
        )
        foreach ($rel in $requiredFiles) {
            $full = Join-Path $RepoRoot $rel
            if (-not (Test-Path $full)) {
                throw "Chybi kriticky soubor aktualni verze projektu: $rel"
            }
        }

        # 1.2 Zero-Secret APK kontrola (nesmi obsahovat zadne API klice v Android kodu)
        $androidSrc = Join-Path $RepoRoot "app\src"
        $leakedPattern = "(AIza" + "Sy[0-9A-Za-z_-]{20,}|gsk_[0-9A-Za-z]{20,}|sk-or-v1-[0-9A-Za-z]{20,})"
        $leaks = Get-ChildItem -Path $androidSrc -Recurse -File -Include *.kt,*.java,*.xml |
            Select-String -Pattern $leakedPattern -ErrorAction SilentlyContinue
        if ($leaks) {
            $sample = ($leaks | Select-Object -First 3 | ForEach-Object { "$($_.Path):$($_.LineNumber)" }) -join "; "
            throw "ZERO-SECRET VIOLATION: Nalezen hardcoded API klic v Android kodu ($sample)!"
        }
        $gradleText = Get-Content (Join-Path $RepoRoot "app\build.gradle.kts") -Raw -Encoding UTF8
        if ($gradleText -match "OMNIS_SYNC_API_KEY|GEMINI_API_KEY") {
            throw "ZERO-SECRET VIOLATION: app/build.gradle.kts nesmi injektovat GEMINI_API_KEY ani OMNIS_SYNC_API_KEY do BuildConfig!"
        }
        if ($gradleText -notmatch "versionCode\s*=\s*$ExpectedVersionCode") {
            Write-Log "Varovani: app/build.gradle.kts nema versionCode = $ExpectedVersionCode." "WARN"
        }
        Write-Log "Zero-Secret APK invariant overen (0 klicu v klientskem kodu)." "PASS"

        # 1.3 Lokalni Python integritni brana & _OMNIS_VAULT SHA-256 (pokud je Python k dispozici)
        $pyCmd = Get-Command python -ErrorAction SilentlyContinue
        if (-not $pyCmd) { $pyCmd = Get-Command python3 -ErrorAction SilentlyContinue }
        if ($pyCmd -and -not $SkipLocalTests) {
            Write-Log "Overuji lokalne _OMNIS_VAULT SHA-256 integritu a vault_crypto testy..." "INFO"
            $vaultCheckPy = @'
import hashlib, json, sys
from pathlib import Path
topo = json.loads(Path("_OMNIS_VAULT/00_TOPOLOGY_GRAPH.json").read_text(encoding="utf-8"))
for node in topo.get("nodes", []):
    vp = Path(node["vault_path"])
    if not vp.exists():
        print(f"MISSING:{vp}", file=sys.stderr)
        sys.exit(1)
    h = hashlib.sha256(vp.read_bytes()).hexdigest()
    if h != node.get("integrity_hash"):
        print(f"HASH_MISMATCH:{vp}", file=sys.stderr)
        sys.exit(1)
print(f"VAULT_OK:{len(topo.get('nodes', []))}")
'@
            $pyRes = $vaultCheckPy | & $pyCmd.Source - 2>&1
            if ($LASTEXITCODE -ne 0) {
                throw "Lokalni overeni _OMNIS_VAULT selhalo: $pyRes"
            }
            Write-Log "Lokalni _OMNIS_VAULT integrita OK ($pyRes)." "PASS"

            & $pyCmd.Source -m unittest backend/tests/test_vault_and_remote_config.py -v 2>&1 | Out-Null
            if ($LASTEXITCODE -eq 0) {
                Write-Log "Lokalni unit testy test_vault_and_remote_config.py prosly." "PASS"
            } else {
                Write-Log "Lokalni Python prostredi nema vsechny zavislosti pro test_vault_and_remote_config.py — plne testy pobezi na OCI v Dockeru." "WARN"
            }
        }

        # 1.4 Kontrola Git stavu pri rezimu GitPull
        $gitOriginUrl = (& $GitExe remote get-url origin 2>$null | Out-String).Trim()
        if ($SyncMode -eq "GitPull") {
            $dirty = (& $GitExe status --porcelain 2>$null | Out-String).Trim()
            if (-not [string]::IsNullOrWhiteSpace($dirty)) {
                Write-Log "POZOR: Mate lokalne necommitnute zmeny v repozitari. V rezimu -SyncMode GitPull server stahne jen to, co je pushnute na GitHub ($GitBranch). Pokud chcete nasadit lokalni zmeny bez pushe, pouzijte -SyncMode UploadLocal." "WARN"
            }
        }
    } finally {
        Pop-Location
    }

    # 1.5 Test SSH konektivity a HW zdroju na OCI
    Write-Log "Testuji SSH spojeni na $RemoteTarget`:$SshPort..." "INFO"
    $probeOut = Invoke-RemoteBash -SshExe $SshExe -KeyFile $ResolvedKey -Target $RemoteTarget -Port $SshPort -CaptureOutput -ScriptContent @'
set -euo pipefail
echo "HOST=$(hostname)"
echo "ARCH=$(uname -m)"
echo "DOCKER_OK=$(command -v docker >/dev/null 2>&1 && echo yes || echo no)"
echo "COMPOSE_OK=$(docker compose version >/dev/null 2>&1 && echo yes || echo no)"
echo "FREE_MB=$(df -Pm / | awk 'NR==2 {print $4}')"
echo "RAM_MB=$(free -m | awk '/Mem:/ {print $2}')"
'@
    Write-Log ("OCI VM Probe: " + (($probeOut -split "`n" | Where-Object { $_ -match "=" }) -join " | ")) "PASS"
    if ($probeOut -match "DOCKER_OK=no" -or $probeOut -match "COMPOSE_OK=no") {
        throw "Na OCI serveru chybi Docker Engine nebo Docker Compose v2 plugin!"
    }

    # --------------------------------------------------------------------------
    # FAZE 2: Synchronizace zdrojovych kodu & prevence kolize
    # --------------------------------------------------------------------------
    Write-Log "[Faze 2/6] Synchronizace repozitare na OCI ($RemoteDir) v rezimu $SyncMode..." "GATE"

    if (-not $DryRun) {
        if ($SyncMode -eq "GitPull") {
            $syncBash = @"
set -euo pipefail
if [ ! -d "$RemoteDir" ]; then
    sudo mkdir -p "$RemoteDir"
    sudo chown -R "`$USER:`$USER" "$RemoteDir"
fi
if [ ! -d "$RemoteDir/.git" ]; then
    if [ -z "$gitOriginUrl" ]; then
        echo "ERROR: Adresar $RemoteDir neni git repozitar a nebyla zjisten URL origin." >&2
        exit 1
    fi
    echo "Klonuji repozitar do $RemoteDir..."
    git clone "$gitOriginUrl" "$RemoteDir"
fi
cd "$RemoteDir"
git fetch origin "$GitBranch"
git checkout "$GitBranch"
git pull --ff-only origin "$GitBranch"
chmod +x scripts/*.sh backend/db/*.sh 2>/dev/null || true
echo "Aktualni commit na OCI: `$(git rev-parse --short HEAD)"
"@
            Invoke-RemoteBash -SshExe $SshExe -KeyFile $ResolvedKey -Target $RemoteTarget -Port $SshPort -ScriptContent $syncBash
        } else {
            # UploadLocal: zabali cisty projekt (bez .env, .git, app/build, .gradle) a rozbali do /opt/omnis
            $tarExe = Assert-CommandExists "tar"
            $archivePath = Join-Path $env:TEMP ("omnis_deploy_bundle_" + $ScriptStart.ToString("yyyyMMdd_HHmmss") + ".tar.gz")
            try {
                Write-Log "Balim lokalni projekt (bez .env, .git, build/) do archivu..." "INFO"
                Push-Location $RepoRoot
                try {
                    & $tarExe -czf $archivePath `
                        --exclude=".git" `
                        --exclude=".env" `
                        --exclude=".env.local" `
                        --exclude=".env.production" `
                        --exclude=".gradle" `
                        --exclude="app/build" `
                        --exclude="build" `
                        --exclude="release-v*" `
                        --exclude="release-play-*" `
                        --exclude="__pycache__" `
                        --exclude=".venv" `
                        --exclude="venv" `
                        --exclude="*.apk" `
                        --exclude="*.aab" `
                        --exclude="*.jks" `
                        --exclude="*.keystore" `
                        .
                    if ($LASTEXITCODE -ne 0) {
                        throw "tar selhal pri vytvareni deploy archivu."
                    }
                } finally {
                    Pop-Location
                }

                $prepDirBash = @"
set -euo pipefail
if [ ! -d "$RemoteDir" ]; then
    sudo mkdir -p "$RemoteDir"
    sudo chown -R "`$USER:`$USER" "$RemoteDir"
fi
"@
                Invoke-RemoteBash -SshExe $SshExe -KeyFile $ResolvedKey -Target $RemoteTarget -Port $SshPort -ScriptContent $prepDirBash

                $remoteTmpTar = "/tmp/omnis_upload_bundle.tar.gz"
                Write-Log "Nahravam archiv na OCI ($remoteTmpTar)..." "INFO"
                & $ScpExe -i $ResolvedKey -P $SshPort -o StrictHostKeyChecking=accept-new $archivePath "${RemoteTarget}:${remoteTmpTar}"
                if ($LASTEXITCODE -ne 0) { throw "SCP nahrani archivu na OCI selhalo." }

                $unpackBash = @"
set -euo pipefail
cd "$RemoteDir"
tar -xzf "$remoteTmpTar" -C "$RemoteDir"
rm -f "$remoteTmpTar"
chmod +x scripts/*.sh backend/db/*.sh 2>/dev/null || true
echo "Rozbaleni lokalniho buildu na OCI dokonceno."
"@
                Invoke-RemoteBash -SshExe $SshExe -KeyFile $ResolvedKey -Target $RemoteTarget -Port $SshPort -ScriptContent $unpackBash
            } finally {
                if (Test-Path $archivePath) { Remove-Item $archivePath -Force -ErrorAction SilentlyContinue }
            }
        }
        Write-Log "Kod na OCI uspesne synchronizovan." "PASS"
    } else {
        Write-Log "[DryRun] Preskakuji mutacni synchronizaci kodu na OCI." "INFO"
    }

    # --------------------------------------------------------------------------
    # FAZE 3: Audit, Generovani & Overeni vsech klicu v /opt/omnis/.env
    # --------------------------------------------------------------------------
    Write-Log "[Faze 3/6] Kompletni audit a overeni vsech klicu v $RemoteDir/.env..." "GATE"

    $remoteEnvRaw = Invoke-RemoteBash -SshExe $SshExe -KeyFile $ResolvedKey -Target $RemoteTarget -Port $SshPort -CaptureOutput -ScriptContent @"
set -euo pipefail
if [ -f "$RemoteDir/.env" ]; then
    cat "$RemoteDir/.env"
fi
"@

    $envMap = [ordered]@{}
    foreach ($line in ($remoteEnvRaw -split "`n")) {
        $trimmed = $line.Trim()
        if ([string]::IsNullOrWhiteSpace($trimmed) -or $trimmed.StartsWith("#")) { continue }
        $eqIdx = $trimmed.IndexOf("=")
        if ($eqIdx -gt 0) {
            $k = $trimmed.Substring(0, $eqIdx).Trim()
            $v = $trimmed.Substring($eqIdx + 1).Trim()
            # Odstraneni pripadnych obalovych uvozovek
            if (($v.StartsWith('"') -and $v.EndsWith('"')) -or ($v.StartsWith("'") -and $v.EndsWith("'"))) {
                if ($v.Length -ge 2) { $v = $v.Substring(1, $v.Length - 2) }
            }
            $envMap[$k] = $v
        }
    }

    $envUpdated = $false
    $generatedKeys = New-Object System.Collections.Generic.List[string]

    function Ensure-EnvKey {
        param(
            [string]$KeyName,
            [string]$DefaultOrGenerator,
            [int]$MinLen = 1,
            [switch]$IsSecret
        )
        $current = if ($envMap.Contains($KeyName)) { [string]$envMap[$KeyName] } else { "" }
        if (Test-IsPlaceholder -Value $current -MinLength $MinLen) {
            $envMap[$KeyName] = $DefaultOrGenerator
            $script:envUpdated = $true
            $script:generatedKeys.Add($KeyName)
        }
    }

    # Zakladni provozni promenne v4.5.0-GA
    $envMap["ENV"] = "production"
    $envMap["USE_OSS_POSTGRES_SYNC"] = "true"
    if (-not $envMap.Contains("REQUIRE_APP_CHECK") -or [string]::IsNullOrWhiteSpace($envMap["REQUIRE_APP_CHECK"])) {
        $envMap["REQUIRE_APP_CHECK"] = "false"
    }
    $envMap["AGE_GRAPH_NAME"] = "omnis_causal_graph"
    $envMap["DOMAIN_NAME"] = $DomainName

    # PostgreSQL 17 role & hesla
    $envMap["POSTGRES_DB"] = "omnis_db"
    $envMap["POSTGRES_USER"] = "postgres"
    $envMap["POSTGRES_APP_USER"] = "omnis_app_rw"
    $envMap["POSTGRES_AUDIT_USER"] = "omnis_audit_append"
    $envMap["POSTGRES_SYNC_USER"] = "omnis_sync_repl"

    Ensure-EnvKey -KeyName "POSTGRES_PASSWORD"       -DefaultOrGenerator (New-RandomHex 16) -MinLen 16 -IsSecret
    Ensure-EnvKey -KeyName "POSTGRES_APP_PASSWORD"   -DefaultOrGenerator (New-RandomHex 16) -MinLen 16 -IsSecret
    Ensure-EnvKey -KeyName "POSTGRES_AUDIT_PASSWORD" -DefaultOrGenerator (New-RandomHex 16) -MinLen 16 -IsSecret
    Ensure-EnvKey -KeyName "POSTGRES_SYNC_PASSWORD"  -DefaultOrGenerator (New-RandomHex 16) -MinLen 16 -IsSecret

    # Vzdy udrzovat 100% shodu hesel v DATABASE_URL & AUDIT_DATABASE_URL s POSTGRES_*_PASSWORD
    $expectedDbUrl = "postgresql+asyncpg://$($envMap['POSTGRES_APP_USER']):$($envMap['POSTGRES_APP_PASSWORD'])@db:5432/$($envMap['POSTGRES_DB'])"
    $expectedAuditUrl = "postgresql+asyncpg://$($envMap['POSTGRES_AUDIT_USER']):$($envMap['POSTGRES_AUDIT_PASSWORD'])@db:5432/$($envMap['POSTGRES_DB'])"
    if (-not $envMap.Contains("DATABASE_URL") -or $envMap["DATABASE_URL"] -ne $expectedDbUrl) {
        $envMap["DATABASE_URL"] = $expectedDbUrl
        $envUpdated = $true
    }
    if (-not $envMap.Contains("AUDIT_DATABASE_URL") -or $envMap["AUDIT_DATABASE_URL"] -ne $expectedAuditUrl) {
        $envMap["AUDIT_DATABASE_URL"] = $expectedAuditUrl
        $envUpdated = $true
    }

    # ElectricSQL 1.8.1
    $envMap["ELECTRIC_URL"] = "http://electric:3000"
    $envMap["ELECTRIC_INSECURE"] = "false"
    Ensure-EnvKey -KeyName "ELECTRIC_SECRET" -DefaultOrGenerator (New-RandomHex 24) -MinLen 24 -IsSecret

    # Kryptograficke klice & Server Vault Master KEK (KRITICKE!)
    Ensure-EnvKey -KeyName "SECRET_KEY"         -DefaultOrGenerator (New-RandomHex 32) -MinLen 24 -IsSecret
    Ensure-EnvKey -KeyName "AUDIT_HMAC_KEY"     -DefaultOrGenerator (New-RandomHex 32) -MinLen 24 -IsSecret
    Ensure-EnvKey -KeyName "OMNIS_SYNC_API_KEY" -DefaultOrGenerator (New-RandomHex 24) -MinLen 24 -IsSecret
    Ensure-EnvKey -KeyName "VAULT_MASTER_KEY"   -DefaultOrGenerator (New-RandomHex 32) -MinLen 24 -IsSecret

    if (-not $envMap.Contains("GEMMA4_API_BASE_URL") -or [string]::IsNullOrWhiteSpace($envMap["GEMMA4_API_BASE_URL"])) {
        $envMap["GEMMA4_API_BASE_URL"] = "http://host.docker.internal:11434/v1"
    }
    if (-not $envMap.Contains("GEMMA4_MODEL_NAME") -or [string]::IsNullOrWhiteSpace($envMap["GEMMA4_MODEL_NAME"])) {
        $envMap["GEMMA4_MODEL_NAME"] = "gemma4:e4b"
    }

    # Interaktivni doplneni/aktualizace externich klicu z PowerShell konzole (bez logovani hodnot!)
    if ($InteractiveSecrets) {
        $promptTargets = @(
            @{ Key = "DUCKDNS_TOKEN";       Label = "DuckDNS Token" },
            @{ Key = "GEMINI_API_KEY";      Label = "Gemini API Key (Primary)" },
            @{ Key = "GEMINI_API_KEY_2";    Label = "Gemini API Key 2 (Backup)" },
            @{ Key = "GROQ_API_KEY";        Label = "Groq API Key" },
            @{ Key = "OPENROUTER_API_KEY";  Label = "OpenRouter API Key" },
            @{ Key = "GOOGLE_CLIENT_ID";    Label = "Google OAuth Client ID (volitelne)" }
        )
        foreach ($pt in $promptTargets) {
            $curVal = if ($envMap.Contains($pt.Key)) { [string]$envMap[$pt.Key] } else { "" }
            $preview = if (Test-IsPlaceholder $curVal 4) { "NENASTAVEN" } else { Get-MaskedPreview $curVal }
            $secInput = Read-Host -Prompt "$($pt.Label) [$preview] (Enter = ponechat)" -AsSecureString
            if ($secInput.Length -gt 0) {
                $bstr = [System.Runtime.InteropServices.Marshal]::SecureStringToBSTR($secInput)
                try {
                    $plain = [System.Runtime.InteropServices.Marshal]::PtrToStringAuto($bstr).Trim()
                } finally {
                    [System.Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr)
                }
                if (-not [string]::IsNullOrWhiteSpace($plain)) {
                    $envMap[$pt.Key] = $plain
                    $envUpdated = $true
                }
            }
        }
    }

    # Validace formatu LLM a DuckDNS klicu
    $hasCloudLlmKey = $false
    foreach ($gk in @("GEMINI_API_KEY", "GEMINI_API_KEY_2", "GEMINI_API_KEY_3")) {
        if ($envMap.Contains($gk) -and -not (Test-IsPlaceholder $envMap[$gk] 10)) {
            $hasCloudLlmKey = $true
            if ($envMap[$gk] -notmatch "^AIza") {
                Write-Log "Varovani: Klic $gk nezacina standardnim prefixem AIza..." "WARN"
            }
        }
    }
    if ($envMap.Contains("GROQ_API_KEY") -and -not (Test-IsPlaceholder $envMap["GROQ_API_KEY"] 10)) {
        $hasCloudLlmKey = $true
        if ($envMap["GROQ_API_KEY"] -notmatch "^gsk_") {
            Write-Log "Varovani: GROQ_API_KEY nezacina prefixem gsk_." "WARN"
        }
    }
    if ($envMap.Contains("OPENROUTER_API_KEY") -and -not (Test-IsPlaceholder $envMap["OPENROUTER_API_KEY"] 10)) {
        $hasCloudLlmKey = $true
        if ($envMap["OPENROUTER_API_KEY"] -notmatch "^sk-or-") {
            Write-Log "Varovani: OPENROUTER_API_KEY nezacina prefixem sk-or-." "WARN"
        }
    }

    if (-not $envMap.Contains("LLM_PROVIDER_MODE") -or [string]::IsNullOrWhiteSpace($envMap["LLM_PROVIDER_MODE"])) {
        $envMap["LLM_PROVIDER_MODE"] = if ($hasCloudLlmKey) { "all" } else { "gemma4_local" }
        $envUpdated = $true
    } elseif ($hasCloudLlmKey -and $envMap["LLM_PROVIDER_MODE"] -eq "gemma4_local") {
        Write-Log "Poznamka: LLM_PROVIDER_MODE je 'gemma4_local', ale mate nastaveny cloudove API klice. Doporuceni: 'all' pro failover." "INFO"
    }

    if ($envMap.Contains("OMNIS_ADMIN_SECRET_HASHES") -and -not [string]::IsNullOrWhiteSpace($envMap["OMNIS_ADMIN_SECRET_HASHES"])) {
        foreach ($h in ($envMap["OMNIS_ADMIN_SECRET_HASHES"] -split ",")) {
            if ($h.Trim() -and ($h.Trim() -notmatch "^[0-9a-fA-F]{64}$")) {
                throw "Neplatny format OMNIS_ADMIN_SECRET_HASHES: kazdy hash musi byt 64-znakovy SHA-256 hex."
            }
        }
    }

    # Prehled klicu (pouze maskovane nahledy!)
    Write-Log "Audit stavu klicu pro OCI nasazeni:" "INFO"
    foreach ($auditKey in @(
        "POSTGRES_PASSWORD", "POSTGRES_APP_PASSWORD", "POSTGRES_AUDIT_PASSWORD", "POSTGRES_SYNC_PASSWORD",
        "ELECTRIC_SECRET", "SECRET_KEY", "AUDIT_HMAC_KEY", "OMNIS_SYNC_API_KEY", "VAULT_MASTER_KEY",
        "DUCKDNS_TOKEN", "GEMINI_API_KEY", "GEMINI_API_KEY_2", "GROQ_API_KEY", "OPENROUTER_API_KEY"
    )) {
        $val = if ($envMap.Contains($auditKey)) { [string]$envMap[$auditKey] } else { "" }
        $state = if (Test-IsPlaceholder $val 8) { "NEAKTIVNI/CHYBI" } else { Get-MaskedPreview $val }
        Write-Log ("  - {0,-25}: {1}" -f $auditKey, $state) "INFO"
    }

    if (-not $envMap.Contains("DUCKDNS_TOKEN") -or (Test-IsPlaceholder $envMap["DUCKDNS_TOKEN"] 8)) {
        Write-Log "DUCKDNS_TOKEN neni nastaven — automaticka aktualizace IP pro $DomainName bude preskocena." "WARN"
    }

    if ($generatedKeys.Count -gt 0) {
        Write-Log ("Automaticky vygenerovany chybejici/placeholder klice: " + ($generatedKeys -join ", ")) "WARN"
        if ($generatedKeys -contains "VAULT_MASTER_KEY") {
            Write-Log "Vygenerovan novy VAULT_MASTER_KEY (KEK pro AES-256-GCM Server Vault)." "INFO"
        }
    }

    if ($envUpdated -and -not $DryRun) {
        $sb = New-Object System.Text.StringBuilder
        [void]$sb.AppendLine("# ==============================================================================")
        [void]$sb.AppendLine("# O.M.N.I.S. APEX v4.5.0-GA — OCI Sovereign Production Environment")
        [void]$sb.AppendLine("# Generovano/overeno pres deploy_oci_ps.ps1 dne $((Get-Date).ToString('u'))")
        [void]$sb.AppendLine("# ==============================================================================")
        foreach ($entry in $envMap.GetEnumerator()) {
            [void]$sb.AppendLine("$($entry.Key)=$($entry.Value)")
        }
        $newEnvContent = $sb.ToString() -replace "`r`n", "`n"
        $tmpEnv = [System.IO.Path]::GetTempFileName()
        try {
            $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
            [System.IO.File]::WriteAllText($tmpEnv, $newEnvContent, $utf8NoBom)

            Invoke-RemoteBash -SshExe $SshExe -KeyFile $ResolvedKey -Target $RemoteTarget -Port $SshPort -ScriptContent @"
set -euo pipefail
mkdir -p "$RemoteDir/backups"
if [ -f "$RemoteDir/.env" ]; then
    cp "$RemoteDir/.env" "$RemoteDir/backups/env.bak.`$(date +%Y%m%d_%H%M%S)"
fi
"@
            & $ScpExe -i $ResolvedKey -P $SshPort -o StrictHostKeyChecking=accept-new $tmpEnv "${RemoteTarget}:${RemoteDir}/.env"
            if ($LASTEXITCODE -ne 0) { throw "SCP nahrani overeneho .env na OCI selhalo." }

            Invoke-RemoteBash -SshExe $SshExe -KeyFile $ResolvedKey -Target $RemoteTarget -Port $SshPort -ScriptContent @"
set -euo pipefail
chmod 600 "$RemoteDir/.env"
"@
            Write-Log "Aktualizovany .env bezpecne ulozen na OCI (chmod 600, puvodni zalohovan)." "PASS"
        } finally {
            if (Test-Path $tmpEnv) { Remove-Item $tmpEnv -Force -ErrorAction SilentlyContinue }
        }
    } else {
        Write-Log ".env na OCI je kompletni a overeny." "PASS"
    }

    if ($DryRun) {
        Write-Log "[DryRun] Validace skoncila uspesne bez zmen na OCI kontejnerech a databazi." "PASS"
        $DeploySucceeded = $true
        return
    }

    # --------------------------------------------------------------------------
    # FAZE 4: PostgreSQL 17 Zaloha, Docker Build & Databazova Migrace + Vault
    # --------------------------------------------------------------------------
    Write-Log "[Faze 4/6] Zaloha DB, Docker Build & Aktualizace PostgreSQL 17 + Server Vault..." "GATE"

    $syncKeysFlag = if ($SyncEnvKeysToVault) { "true" } else { "false" }
    $ingestFlag = if ($IngestOpenData) { "true" } else { "false" }

    $deployAndMigrateBash = @"
set -euo pipefail
cd "$RemoteDir"

LOCK_FILE="/tmp/omnis_deploy.lock"
exec 200>"`$LOCK_FILE"
flock -n 200 || { echo "ERROR: Na serveru jiz bezi jiny deployment." >&2; exit 1; }

mkdir -p backups duckdns

set -a
source .env
set +a

# 4.1 Kontrola volneho mista
FREE_KB=`$(df -Pk "$RemoteDir" | awk 'NR==2 {print `$4}')
if [ "`${FREE_KB:-0}" -lt 2097152 ]; then
    echo "ERROR: Nedostatek mista na disku (< 2 GB)." >&2
    exit 1
fi

# 4.2 Verifikacni zavora pred buildem
if [ -f "scripts/pre_deletion_gate.sh" ]; then
    chmod +x scripts/pre_deletion_gate.sh scripts/verify_and_clean_legacy.sh 2>/dev/null || true
    bash scripts/pre_deletion_gate.sh
fi

# 4.3 Bezpecnostni zaloha existujici DB pred migraci
if docker compose ps --status running 2>/dev/null | grep -qE "omnis_pg17|db"; then
    DUMP_FILE="backups/omnis_db_pre_deploy_`$(date +%Y%m%d_%H%M%S).sql.gz"
    echo "[DB Backup] Zalohuji PostgreSQL 17 do `$DUMP_FILE..."
    docker compose exec -T db pg_dump -U "`${POSTGRES_USER:-postgres}" "`${POSTGRES_DB:-omnis_db}" | gzip > "`$DUMP_FILE"
    ls -1t backups/omnis_db_pre_deploy_*.sql.gz 2>/dev/null | tail -n +11 | xargs -r rm -f
fi

# 4.4 Build novych obrazu a start PostgreSQL 17
echo "[Docker] Sestavuji obrazy (db, backend)..."
docker compose build --pull
docker compose up -d db

echo "[PG17] Cekam na pg_isready..."
DB_READY=0
for i in `$(seq 1 45); do
    if docker compose exec -T db pg_isready -U "`${POSTGRES_USER:-postgres}" -d "`${POSTGRES_DB:-omnis_db}" >/dev/null 2>&1; then
        DB_READY=1
        break
    fi
    sleep 2
done
if [ "`$DB_READY" -ne 1 ]; then
    echo "ERROR: PostgreSQL 17 nenabehl." >&2
    exit 1
fi

# 4.5 Idempotentni aplikace DDL (pgvector, Apache AGE, RLS, ElectricSQL publikace, secret_vault, runtime_config, model_registry, prompt_policies)
echo "[DB Migrate] Aplikuji 01-init.sql a synchronizuji hesla roli..."
docker compose exec -T db psql -v ON_ERROR_STOP=1 -U "`${POSTGRES_USER:-postgres}" -d "`${POSTGRES_DB:-omnis_db}" -f /docker-entrypoint-initdb.d/01-init.sql
docker compose exec -T db bash /docker-entrypoint-initdb.d/02-apply-role-passwords.sh

# 4.6 Start celeho stacku (electric, backend, caddy)
echo "[Docker] Spoustim electric, backend a caddy..."
docker compose up -d --remove-orphans

echo "[Health] Cekam na healthchecky backend a electric..."
STACK_OK=0
for i in `$(seq 1 45); do
    if docker compose exec -T backend python3 -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8000/healthz', timeout=3)" >/dev/null 2>&1 \
       && docker compose exec -T electric curl -sf http://127.0.0.1:3000/v1/health >/dev/null 2>&1; then
        STACK_OK=1
        break
    fi
    sleep 3
done
if [ "`$STACK_OK" -ne 1 ]; then
    echo "ERROR: Kontejnery backend nebo electric neprosly healthcheckem!" >&2
    exit 1
fi

# 4.7 SQLAlchemy ORM migrace, Server Vault seedy & volitelny sync klicu z .env
echo "[ORM & Vault] Synchronizuji SQLAlchemy tabulky, migrace sloupcu a Server Vault..."
docker compose exec -T -e SYNC_ENV_KEYS_TO_VAULT="$syncKeysFlag" backend python3 - <<'PYEOF'
import asyncio
import os
from sqlalchemy import select
from backend.database import init_db, async_session_factory
from backend.models import SecretVaultEntry
from backend.security.vault_crypto import encrypt_secret, mask_secret
from backend.vault_config_service import (
    _discover_env_vault_seeds,
    reload_runtime_key_pools,
    seed_defaults_and_reload_vault,
)

async def run_migration():
    await init_db()
    if async_session_factory is None:
        raise RuntimeError("async_session_factory is None - backend nema pripojeni k PostgreSQL!")
    async with async_session_factory() as session:
        await seed_defaults_and_reload_vault(session)
        if os.getenv("SYNC_ENV_KEYS_TO_VAULT") == "true":
            updated_slots = []
            for slot_name, provider, raw_val, prio in _discover_env_vault_seeds():
                res = await session.execute(select(SecretVaultEntry).where(SecretVaultEntry.slot_name == slot_name))
                existing = res.scalar_one_or_none()
                if existing:
                    existing.encrypted_value = encrypt_secret(raw_val, aad=slot_name)
                    existing.masked_preview = mask_secret(raw_val)
                    existing.is_active = True
                    existing.status = "ACTIVE"
                    existing.rotated_by = "oci_ps_deploy_sync"
                    updated_slots.append(slot_name)
                else:
                    session.add(SecretVaultEntry(
                        slot_name=slot_name,
                        provider=provider,
                        encrypted_value=encrypt_secret(raw_val, aad=slot_name),
                        masked_preview=mask_secret(raw_val),
                        is_active=True,
                        priority=prio,
                        status="ACTIVE",
                        rotated_by="oci_ps_deploy_sync",
                    ))
                    updated_slots.append(slot_name)
            await session.commit()
            await reload_runtime_key_pools(session)
            print(f"SYNC_VAULT_SLOTS={updated_slots}")

asyncio.run(run_migration())
print("ORM_AND_VAULT_SYNC=OK")
PYEOF

# 4.8 Volitelna ingesce otevrenych dat (Retraction Watch, CISA KEV, OpenAlex)
if [ "$ingestFlag" = "true" ]; then
    echo "[OpenData] Spoustim ingest_open_data.py..."
    docker compose exec -T backend python3 /app/scripts/ingest_open_data.py
fi

# 4.9 Verifikace tabulek, rozsireni a poctu zaznamu v PG17
echo "[PG17 Verify] Kontrola rozsireni, tabulek a Vault zaznamu:"
docker compose exec -T db psql -v ON_ERROR_STOP=1 -U "`${POSTGRES_USER:-postgres}" -d "`${POSTGRES_DB:-omnis_db}" -c "
SELECT extname, extversion FROM pg_extension WHERE extname IN ('vector', 'age', 'pgcrypto') ORDER BY extname;
SELECT 'secret_vault' AS tbl, COUNT(*) AS rows FROM public.secret_vault
UNION ALL SELECT 'runtime_config', COUNT(*) FROM public.runtime_config
UNION ALL SELECT 'model_registry', COUNT(*) FROM public.model_registry
UNION ALL SELECT 'prompt_policies', COUNT(*) FROM public.prompt_policies
UNION ALL SELECT 'users', COUNT(*) FROM public.users
UNION ALL SELECT 'causal_nodes', COUNT(*) FROM public.causal_nodes
UNION ALL SELECT 'zk_audit_ledger', COUNT(*) FROM public.zk_audit_ledger;
"

# 4.10 Aktualizace DuckDNS (pokud je token nastaven)
if [ -n "`${DUCKDNS_TOKEN:-}" ] && [[ "`${DUCKDNS_TOKEN}" != your-* ]]; then
    SUBDOMAIN="`${DOMAIN_NAME%%.duckdns.org}"
    curl -fsS "https://www.duckdns.org/update?domains=`${SUBDOMAIN}&token=`${DUCKDNS_TOKEN}&ip=" -o duckdns/duck.log || echo "WARN: DuckDNS update selhal."
fi

# 4.11 Testy trezoru a integrity uvnitr beziciho kontejneru
echo "[Container Tests] Spoustim test_vault_and_remote_config.py uvnitr backend kontejneru..."
docker compose exec -T backend python3 -m unittest backend/tests/test_vault_and_remote_config.py -v

docker system prune -f >/dev/null 2>&1 || true
docker compose ps
"@

    Invoke-RemoteBash -SshExe $SshExe -KeyFile $ResolvedKey -Target $RemoteTarget -Port $SshPort -ScriptContent $deployAndMigrateBash
    Write-Log "Docker Compose stack, PostgreSQL 17 migrace a Server Vault uspesne nasazeny." "PASS"

    # --------------------------------------------------------------------------
    # FAZE 5: End-to-End Overeni API, HTTPS & Zero-Secret RBAC bran
    # --------------------------------------------------------------------------
    Write-Log "[Faze 5/6] End-to-End overeni backendu (localhost OCI + HTTPS $DomainName)..." "GATE"

    $syncApiKey = [string]$envMap["OMNIS_SYNC_API_KEY"]
    $localSmokeBash = @"
set -euo pipefail
curl -fsS http://127.0.0.1:8000/healthz >/dev/null
curl -fsS http://127.0.0.1:8000/api/v1/health >/dev/null
curl -fsS http://127.0.0.1:8000/sync/health/ping >/dev/null
GATE=`$(curl -fsS http://127.0.0.1:8000/api/v1/client-gate)
echo "LOCAL_CLIENT_GATE=`$GATE"

# Overeni RBAC: neautentizovany pristup na bootstrap a admin vault musi vracet 401
CODE_BOOT=`$(curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:8000/api/v1/config/bootstrap)
CODE_VAULT=`$(curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:8000/api/v1/admin/vault/keys)
if [ "`$CODE_BOOT" != "401" ] || [ "`$CODE_VAULT" != "401" ]; then
    echo "ERROR: RBAC selhal! bootstrap=`$CODE_BOOT, vault=`$CODE_VAULT (ocekavano 401)" >&2
    exit 1
fi

# Overeni AKGE-8D inference + Apache AGE G3 + ZK Ledger s X-OMNIS-API-KEY
INF_CODE=`$(curl -s -o /tmp/omnis_inf_check.json -w '%{http_code}' -X POST http://127.0.0.1:8000/api/v1/inference/analyze \
    -H "Content-Type: application/json" \
    -H "X-OMNIS-API-KEY: $syncApiKey" \
    -d '{"query":"OCI deployment verification probe","domain_scores":{"SYS":0.9,"SEC":0.92,"LAW":0.88,"ECON":0.85,"PSYCH":0.8,"ECO":0.78,"PHYS":0.82,"SOC":0.81},"priority_profile":"Balanced Core","latency_ms":12}')
if [ "`$INF_CODE" != "200" ]; then
    echo "ERROR: Inference analyze probe vratila HTTP `$INF_CODE: `$(cat /tmp/omnis_inf_check.json)" >&2
    rm -f /tmp/omnis_inf_check.json
    exit 1
fi
rm -f /tmp/omnis_inf_check.json
echo "LOCAL_RBAC_AND_INFERENCE=OK"
"@
    Invoke-RemoteBash -SshExe $SshExe -KeyFile $ResolvedKey -Target $RemoteTarget -Port $SshPort -ScriptContent $localSmokeBash
    Write-Log "Lokalni OCI smoke testy, RBAC 401 brany a AKGE-8D inference OK." "PASS"

    # Externi HTTPS overeni z Windows PowerShell konzole (Caddy Auto-TLS)
    $baseHttps = "https://$DomainName"
    Write-Log "Overuji verejne HTTPS endpointy z PowerShellu: $baseHttps ..." "INFO"
    $httpsOk = $false
    for ($attempt = 1; $attempt -le 5; $attempt++) {
        try {
            $h1 = Invoke-HttpStatusCheck "$baseHttps/healthz"
            $h2 = Invoke-HttpStatusCheck "$baseHttps/api/v1/health"
            $h3 = Invoke-HttpStatusCheck "$baseHttps/sync/health/ping"
            $hGate = Invoke-HttpStatusCheck "$baseHttps/api/v1/client-gate"
            $hUnauth = Invoke-HttpStatusCheck "$baseHttps/api/v1/config/bootstrap"

            if ($h1.StatusCode -eq 200 -and $h2.StatusCode -eq 200 -and $h3.StatusCode -eq 200 -and $hGate.StatusCode -eq 200 -and $hUnauth.StatusCode -eq 401) {
                $gateObj = $hGate.Content | ConvertFrom-Json
                if ([int]$gateObj.min_supported_version_code -lt $ExpectedVersionCode) {
                    Write-Log "Varovani: client-gate min_supported_version_code=$($gateObj.min_supported_version_code) < $ExpectedVersionCode" "WARN"
                }
                Write-Log "HTTPS Caddy Auto-TLS, Client-Gate (min_ver=$($gateObj.min_supported_version_code), online_only=$($gateObj.online_only)) a RBAC 401 overeny!" "PASS"
                $httpsOk = $true
                break
            }
        } catch {
            Write-Log "Cekam na Caddy TLS / DNS propagaci ($attempt/5): $($_.Exception.Message)" "WARN"
            Start-Sleep -Seconds 5
        }
    }
    if (-not $httpsOk) {
        throw "Externi HTTPS overeni na $baseHttps selhalo. Zkontrolujte DuckDNS IP, porty 80/443 v OCI VCN & iptables a logy kontejneru omnis_caddy."
    }

    # --------------------------------------------------------------------------
    # FAZE 6: Volitelny Build Android Release APK/AAB proti nasazenemu serveru
    # --------------------------------------------------------------------------
    if ($BuildAndroid) {
        Write-Log "[Faze 6/6] Sestavuji Android klienta proti $baseHttps..." "GATE"
        Push-Location $RepoRoot
        try {
            $gradleCmd = if (Test-Path ".\gradlew.bat") { ".\gradlew.bat" } else { Assert-CommandExists "gradle" }
            & $gradleCmd :app:testDebugUnitTest --no-daemon
            if ($LASTEXITCODE -ne 0) { throw "Android unit testy selhaly!" }

            & $gradleCmd :app:assembleRelease :app:bundleRelease "-POMNIS_BACKEND_URL=$baseHttps" --no-daemon
            if ($LASTEXITCODE -ne 0) { throw "Android Release build selhal!" }
            Write-Log "Android Release APK & AAB uspesne sestaveny pro $baseHttps." "PASS"
        } finally {
            Pop-Location
        }
    } else {
        Write-Log "[Faze 6/6] Build Android klienta preskocen (pro sestaveni pridejte -BuildAndroid)." "INFO"
    }

    $DeploySucceeded = $true
    $elapsed = [int]((Get-Date) - $ScriptStart).TotalSeconds
    Write-Log "=========================================================================" "PASS"
    Write-Log "NASAZENI O.M.N.I.S. APEX v$ExpectedVersionName NA OCI DOKONCENO ZA ${elapsed}s!" "PASS"
    Write-Log "Backend API  : $baseHttps" "PASS"
    Write-Log "Client Gate  : $baseHttps/api/v1/client-gate" "PASS"
    Write-Log "Healthcheck  : $baseHttps/api/v1/health" "PASS"
    Write-Log "Plny log     : $LogFile" "INFO"
    Write-Log "=========================================================================" "PASS"
}
catch {
    Write-Log "KRITICKE SELHANI NASAZENI: $($_.Exception.Message)" "ERROR"
    if ($SshExe -and $ResolvedKey -and -not $DryRun) {
        Write-Log "Stahuji diagnosticke logy z OCI kontejneru (poslednich 50 radku)..." "WARN"
        try {
            Invoke-RemoteBash -SshExe $SshExe -KeyFile $ResolvedKey -Target $RemoteTarget -Port $SshPort -ScriptContent @"
cd "$RemoteDir" 2>/dev/null || exit 0
docker compose ps || true
docker compose logs --tail=50 backend db electric caddy || true
"@
        } catch {
            Write-Log "Nepodarilo se stahnout vzdalene logy: $($_.Exception.Message)" "WARN"
        }
    }
    Write-Log "Zalohy .env a PostgreSQL 17 najdete na OCI v $RemoteDir/backups/." "WARN"
    Write-Log "Kompletni log behu: $LogFile" "INFO"
    exit 1
}
