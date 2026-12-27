# Download or link BAAI/bge-large-zh-v1.5 into ai-service/models.
# Skips work when the target already has config.json.
# Never commits weights; never prints API secrets.

param(
    [switch]$Force,
    [switch]$CheckOnly
)

$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
$Target = Join-Path $Root "ai-service\models\bge-large-zh-v1.5"
$RepoId = "BAAI/bge-large-zh-v1.5"

function Test-ModelReady([string]$Dir) {
    return (Test-Path (Join-Path $Dir "config.json"))
}

function Find-HubSnapshot {
    $hubRoot = Join-Path $env:USERPROFILE ".cache\huggingface\hub\models--BAAI--bge-large-zh-v1.5\snapshots"
    if (-not (Test-Path $hubRoot)) { return $null }
    $hits = Get-ChildItem $hubRoot -Directory -ErrorAction SilentlyContinue |
        Where-Object { Test-Path (Join-Path $_.FullName "config.json") } |
        Sort-Object LastWriteTime -Descending
    if ($hits) { return $hits[0].FullName }
    return $null
}

Write-Output "bge target $Target"

if ((-not $Force) -and (Test-ModelReady $Target)) {
    Write-Output "skip download: model already present"
    if ($CheckOnly) { exit 0 }
    exit 0
}

if ($CheckOnly) {
    $hub = Find-HubSnapshot
    if ($hub) {
        Write-Output "missing local model; hub cache available at $hub"
        exit 2
    }
    Write-Output "missing local model and hub cache"
    exit 3
}

New-Item -ItemType Directory -Force -Path (Split-Path $Target) | Out-Null

if ((Test-Path $Target) -and $Force) {
    Write-Output "removing existing target because -Force"
    cmd /c "rmdir /s /q `"$Target`"" | Out-Null
    if (Test-Path $Target) {
        Remove-Item -LiteralPath $Target -Recurse -Force -ErrorAction SilentlyContinue
    }
}

$hub = Find-HubSnapshot
if ($hub -and -not (Test-ModelReady $Target)) {
    Write-Output "linking hub cache -> $Target"
    # Directory junction avoids copying ~1.3GB
    $link = cmd /c "mklink /J `"$Target`" `"$hub`""
    Write-Output $link
    if (-not (Test-ModelReady $Target)) {
        throw "junction created but config.json still missing"
    }
    Write-Output "bge ready via hub link"
    exit 0
}

$python = Join-Path $Root "ai-service\.venv\Scripts\python.exe"
if (-not (Test-Path $python)) {
    throw "missing $python - run scripts\setup.ps1 first"
}

Write-Output "downloading $RepoId via hf-mirror (first time only, ~1.3GB)"
$env:HF_ENDPOINT = "https://hf-mirror.com"
$env:HF_HUB_DISABLE_TELEMETRY = "1"
# Clear offline flags for this download process only
Remove-Item Env:HF_HUB_OFFLINE -ErrorAction SilentlyContinue
Remove-Item Env:TRANSFORMERS_OFFLINE -ErrorAction SilentlyContinue

& $python -c @"
from huggingface_hub import snapshot_download
from pathlib import Path
dest = Path(r'$($Target.Replace('\','\\'))')
dest.mkdir(parents=True, exist_ok=True)
snapshot_download(repo_id='$RepoId', local_dir=str(dest), local_dir_use_symlinks=False)
print('downloaded', dest)
"@
if ($LASTEXITCODE -ne 0) { throw "BGE download failed (exit $LASTEXITCODE)" }
if (-not (Test-ModelReady $Target)) { throw "download finished but config.json missing under $Target" }
Write-Output "bge ready via download"
