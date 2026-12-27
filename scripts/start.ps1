# Start Docker (Chinook MySQL + vector Postgres + AdventureWorks Postgres + Redis),
# FastAPI, Spring Boot, and Vue in that order.
# This script never runs docker compose down; it only starts / waits.
# Prefers already-prepared env from scripts/setup.ps1; can auto-run setup with -Setup.
# Service output is teed to <repo>\logs\*.log for judge-side troubleshooting.
# After healthy: ensure read-only DB roles; one-time demo KB ingest (DB is source of truth).

param(
    [switch]$Setup,
    [switch]$InstallMissing,
    [switch]$SkipKbIngest,
    [switch]$NoBrowser
)

$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
Set-Location $Root

$LogDir = Join-Path $Root "logs"
New-Item -ItemType Directory -Force -Path $LogDir | Out-Null

# Windows 进程环境变量名不区分大小写：若同时存在 HTTPS_PROXY 与 https_proxy（Git Bash、
# conda、部分代理客户端会留下小写变体），Start-Process 在继承环境时会抛
# ArgumentException，导致后面的 FastAPI / Spring / 前端全部起不来。
# 启动任何子进程之前，先把重复的小写变体去掉。
foreach ($proxyName in @('HTTP_PROXY', 'HTTPS_PROXY', 'ALL_PROXY', 'NO_PROXY', 'FTP_PROXY')) {
    $lowerName = $proxyName.ToLowerInvariant()
    if ((Test-Path "Env:$proxyName") -and (Test-Path "Env:$lowerName")) {
        Remove-Item "Env:$lowerName" -ErrorAction SilentlyContinue
    }
}

function Test-Listening([int]$Port) {
    $conn = Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue |
        Select-Object -First 1
    return $null -ne $conn
}

function Have-Cmd([string]$Name) {
    return [bool](Get-Command $Name -ErrorAction SilentlyContinue)
}

function Test-DockerReady {
    if (-not (Have-Cmd "docker")) { return $false }
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    docker info *> $null
    $code = $LASTEXITCODE
    $ErrorActionPreference = $prev
    return ($code -eq 0)
}

function Start-DockerDesktop {
    $candidates = @()
    if ($env:ProgramFiles) { $candidates += (Join-Path $env:ProgramFiles "Docker\Docker\Docker Desktop.exe") }
    if (${env:ProgramFiles(x86)}) { $candidates += (Join-Path ${env:ProgramFiles(x86)} "Docker\Docker\Docker Desktop.exe") }
    if ($env:LOCALAPPDATA) { $candidates += (Join-Path $env:LOCALAPPDATA "Docker\Docker\Docker Desktop.exe") }
    foreach ($p in $candidates) {
        if ($p -and (Test-Path $p)) {
            Start-Process -FilePath $p
            return $true
        }
    }
    return $false
}

function Test-Container([string]$Name) {
    if (-not (Test-DockerReady)) { return $false }
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    $cid = docker ps --filter "name=^/$Name$" --format "{{.ID}}" 2>$null
    $ErrorActionPreference = $prev
    return [bool]($cid | Where-Object { $_ })
}

function Show-LogTail([string]$Path, [int]$Lines) {
    if (Test-Path $Path) {
        Write-Output "----- tail $Path -----"
        Get-Content -Path $Path -Tail $Lines | Write-Output
    }
}

function Wait-Http([string]$Url, [scriptblock]$Ready, [int]$TimeoutSec) {
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    do {
        try {
            $response = Invoke-WebRequest -Uri $Url -UseBasicParsing -TimeoutSec 5
            if (& $Ready $response) {
                return $response
            }
        } catch {
        }
        Start-Sleep -Seconds 2
    } while ((Get-Date) -lt $deadline)
    throw "timed out waiting for $Url"
}

function Resolve-BgeDir {
    $configured = $env:BGE_MODEL_DIR
    if ($configured -and (Test-Path (Join-Path $configured "config.json"))) {
        return $configured
    }
    $local = Join-Path $Root "ai-service\models\bge-large-zh-v1.5"
    if (Test-Path (Join-Path $local "config.json")) {
        return $local
    }
    return $null
}

function Stop-LegacyAdventureWorksCheck {
    # Older manual container used the same host port 5434.
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    $legacy = docker ps -a --filter "name=^/mda-adventureworks-check$" --format "{{.ID}}" 2>$null
    $ErrorActionPreference = $prev
    if ($legacy) {
        Write-Output "removing legacy container mda-adventureworks-check (port 5434)"
        docker rm -f mda-adventureworks-check 2>$null | Out-Null
    }
}

Write-Output ("repo .\" + (Split-Path $Root -Leaf) + "  (resolved from this script's location)")

if ($Setup) {
    $setupArgs = @{}
    if ($InstallMissing) { $setupArgs["InstallMissing"] = $true }
    & (Join-Path $PSScriptRoot "setup.ps1") @setupArgs
    if ($LASTEXITCODE -ne 0) { throw "setup.ps1 failed" }
}

$python = Join-Path $Root "ai-service\.venv\Scripts\python.exe"
$marker = Join-Path $Root "ai-service\.venv\.mda-requirements.ok"
$hasVite = Test-Path (Join-Path $Root "frontend\node_modules\vite")
$bgeDir = Resolve-BgeDir
# A venv folder alone proves nothing: an interrupted pip run leaves python.exe behind without
# the deps (and without the marker). Same for a half-finished npm install.
if (-not (Test-Path $python) -or -not (Test-Path $marker) -or -not $bgeDir -or -not $hasVite) {
    Write-Output "environment incomplete (venv deps / BGE / frontend deps). Running setup.ps1 ..."
    $setupArgs = @{}
    if ($InstallMissing) { $setupArgs["InstallMissing"] = $true }
    & (Join-Path $PSScriptRoot "setup.ps1") @setupArgs
    if ($LASTEXITCODE -ne 0) { throw "setup.ps1 failed" }
    $bgeDir = Resolve-BgeDir
}
if (-not (Test-Path $python)) { throw "missing $python - run scripts\setup.ps1" }
if (-not $bgeDir) { throw "BGE model missing - run scripts\setup.ps1 (or scripts\download-bge.ps1)" }
$env:BGE_MODEL_DIR = $bgeDir
Write-Output "BGE_MODEL_DIR=$env:BGE_MODEL_DIR"

# --- .env (shipped preconfigured; fall back to .env.example if absent) ---
$envPath = Join-Path $Root ".env"
if (-not (Test-Path $envPath)) {
    $example = Join-Path $Root ".env.example"
    if (Test-Path $example) {
        Copy-Item $example $envPath
        Write-Output "created .env from .env.example - set LLM_API_KEY (or use UI 模型配置) before asking questions"
    } else {
        Write-Output "WARN: no .env and no .env.example; LLM answers will fail until an LLM_API_KEY is configured"
    }
}

# --- Docker preflight: CLI installed? daemon running? ---
if (-not (Have-Cmd "docker")) {
    throw "Docker not installed. Run: powershell -File .\scripts\setup.ps1 -InstallMissing"
}
if (-not (Test-DockerReady)) {
    Write-Output "docker daemon not ready; launching Docker Desktop (first launch may ask you to accept terms)..."
    if (-not (Start-DockerDesktop)) {
        throw "Docker Desktop was not found on this machine. Install / open Docker Desktop once, then re-run start.bat."
    }
    $ddDeadline = (Get-Date).AddSeconds(180)
    while (-not (Test-DockerReady) -and (Get-Date) -lt $ddDeadline) { Start-Sleep -Seconds 3 }
    if (-not (Test-DockerReady)) {
        throw "Docker Desktop did not become ready in ~3 min. Open Docker Desktop once and accept its terms, then re-run start.bat."
    }
}
Write-Output "docker daemon ready"

Stop-LegacyAdventureWorksCheck

# Only start compose when OUR containers are not already running.
# (A foreign program holding 3306/5433/5434/6379 must not be mistaken for ours.)
$oursUp = (Test-Container "mda-mysql") -and (Test-Container "mda-postgres") -and `
    (Test-Container "mda-adventureworks") -and (Test-Container "mda-redis")
if ($oursUp) {
    Write-Output "docker compose containers already running"
} else {
    Write-Output "starting docker compose (mysql/chinook + pgvector + adventureworks + redis)"
    $prevEA = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    $composeOut = docker compose up -d 2>&1
    $composeCode = $LASTEXITCODE
    $ErrorActionPreference = $prevEA
    if ($composeCode -ne 0) {
        Write-Output ($composeOut | Out-String)
        throw "docker compose up failed (see message above). If it mentions a port already in use (3306 / 5433 / 5434 / 6379), another program on this machine owns that port - stop it and re-run start.bat."
    }
}

$dockerDeadline = (Get-Date).AddSeconds(300)
do {
    $mysql = docker inspect -f "{{.State.Health.Status}}" mda-mysql 2>$null
    $postgres = docker inspect -f "{{.State.Health.Status}}" mda-postgres 2>$null
    $aw = docker inspect -f "{{.State.Health.Status}}" mda-adventureworks 2>$null
    if (-not $aw) { $aw = docker inspect -f "{{.State.Health.Status}}" mda-adventureworks-check 2>$null }
    $redis = docker inspect -f "{{.State.Health.Status}}" mda-redis 2>$null
    if ($mysql -eq "healthy" -and $postgres -eq "healthy" -and $aw -eq "healthy" -and $redis -eq "healthy") { break }
    # adventureworks image may lack Health until recreate; accept running + pg_isready
    if ($aw -ne "healthy" -and (Test-Listening 5434)) {
        $awReady = docker exec mda-adventureworks pg_isready -U postgres -d postgres 2>$null
        if ($LASTEXITCODE -ne 0) {
            $awReady = docker exec mda-adventureworks-check pg_isready -U postgres -d postgres 2>$null
        }
        if ($LASTEXITCODE -eq 0) { $aw = "healthy" }
    }
    if ($mysql -eq "healthy" -and $postgres -eq "healthy" -and $aw -eq "healthy" -and $redis -eq "healthy") { break }
    Start-Sleep -Seconds 2
} while ((Get-Date) -lt $dockerDeadline)
if ($mysql -ne "healthy" -or $postgres -ne "healthy" -or $aw -ne "healthy" -or $redis -ne "healthy") {
    throw "docker health mysql=$mysql postgres=$postgres adventureworks=$aw redis=$redis (check: docker ps; logs in .\logs\)"
}
Write-Output "docker healthy (incl. Chinook + AdventureWorks)"

& (Join-Path $PSScriptRoot "ensure-db-readonly.ps1")
if ($LASTEXITCODE -ne 0) {
    Write-Output "WARN ensure-db-readonly returned $LASTEXITCODE (NL2SQL read users may be incomplete)"
}

if (Test-Listening 8000) {
    Write-Output "8000 already listening"
} else {
    Write-Output "starting FastAPI on 8000 (log: logs\ai-service.out.log)"
    Start-Process -FilePath $python -ArgumentList "-m","uvicorn","app.main:app","--port","8000" `
        -WorkingDirectory (Join-Path $Root "ai-service") -WindowStyle Hidden `
        -RedirectStandardOutput (Join-Path $LogDir "ai-service.out.log") `
        -RedirectStandardError  (Join-Path $LogDir "ai-service.err.log")
}

try {
    $ai = Wait-Http "http://127.0.0.1:8000/health" {
        param($response)
        $body = $response.Content | ConvertFrom-Json
        $body.embedding -eq "UP"
    } 180
} catch {
    Show-LogTail (Join-Path $LogDir "ai-service.err.log") 40
    throw
}
Write-Output "fastapi $($ai.Content)"

if (Test-Listening 8080) {
    Write-Output "8080 already listening"
} else {
    Write-Output "starting Spring Boot on 8080 (log: logs\backend.out.log)"
    Start-Process -FilePath "cmd.exe" -ArgumentList "/c","mvn spring-boot:run" `
        -WorkingDirectory (Join-Path $Root "backend") -WindowStyle Hidden `
        -RedirectStandardOutput (Join-Path $LogDir "backend.out.log") `
        -RedirectStandardError  (Join-Path $LogDir "backend.err.log")
}

try {
    $api = Wait-Http "http://127.0.0.1:8080/api/health" {
        param($response)
        $body = $response.Content | ConvertFrom-Json
        $body.data.status -eq "UP"
    } 300
} catch {
    Show-LogTail (Join-Path $LogDir "backend.err.log") 40
    Show-LogTail (Join-Path $LogDir "backend.out.log") 40
    throw
}
Write-Output "spring status UP"

if (-not $SkipKbIngest) {
    Write-Output "manifest KB ingest (DB documents are the source of truth)"
    $prevEA = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    & $python (Join-Path $PSScriptRoot "ingest-kb-demo.py")
    Write-Output "manifest KB verify (10/10, format, chunks)"
    & $python (Join-Path $PSScriptRoot "ingest-kb-demo.py") --verify
    $ErrorActionPreference = $prevEA
}

if (Test-Listening 5173) {
    Write-Output "5173 already listening"
} else {
    Write-Output "starting Vue on 5173 (log: logs\frontend.out.log)"
    if (-not (Test-Path (Join-Path $Root "frontend\node_modules\vite"))) {
        throw "frontend deps missing - run scripts\setup.ps1"
    }    Start-Process -FilePath "cmd.exe" -ArgumentList "/c","npm run dev -- --host 127.0.0.1 --port 5173" `
        -WorkingDirectory (Join-Path $Root "frontend") -WindowStyle Hidden `
        -RedirectStandardOutput (Join-Path $LogDir "frontend.out.log") `
        -RedirectStandardError  (Join-Path $LogDir "frontend.err.log")
}

try {
    $vue = Wait-Http "http://127.0.0.1:5173" {
        param($response)
        $response.StatusCode -eq 200
    } 90
} catch {
    Show-LogTail (Join-Path $LogDir "frontend.err.log") 40
    Show-LogTail (Join-Path $LogDir "frontend.out.log") 40
    throw
}
Write-Output "vue $($vue.StatusCode)"
Write-Output "ready"
Write-Output "open http://127.0.0.1:5173"
Write-Output "logs: $LogDir"
Write-Output "datasets: Chinook@3306 (mysql/chinook) + AdventureWorks@5434 (postgres) + RAG demo KB"

# Everything is up - put the demo UI in front of the user instead of asking them to paste a URL.
if (-not $NoBrowser) {
    try {
        Start-Process "http://127.0.0.1:5173"
        Write-Output "browser opened"
    } catch {
        Write-Output "could not open the browser automatically - open http://127.0.0.1:5173 manually"
    }
}
