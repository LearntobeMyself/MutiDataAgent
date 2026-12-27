# Prepare toolchain deps for MutiDataAgent. Detects existing installs and skips re-download.
# Does not start services. Does not delete Docker volumes. Does not write secrets into git.

param(
    [switch]$InstallMissing,
    [switch]$ForceDeps,
    [switch]$ForceBge,
    [switch]$CheckOnly,
    [switch]$SkipBge,
    [switch]$SkipNpm,
    [switch]$SkipPip,
    [string]$VenvSource = ""
)

$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
Set-Location $Root

function Write-Step([string]$Msg) { Write-Output "[setup] $Msg" }
function Have-Cmd([string]$Name) {
    return [bool](Get-Command $Name -ErrorAction SilentlyContinue)
}

function Resolve-PipIndex {
    # A dead PyPI mirror is the single most common first-run failure: pip aborts with
    # SSL / UNEXPECTED_EOF against a mirror that is simply unreachable on this network.
    # Probe the usual mirrors and use the first one that actually answers.
    $candidates = @(
        "https://pypi.tuna.tsinghua.edu.cn/simple",
        "https://mirrors.aliyun.com/pypi/simple",
        "https://pypi.org/simple",
        "https://mirrors.huaweicloud.com/repository/pypi/simple"
    )
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        foreach ($c in $candidates) {
            try {
                $r = Invoke-WebRequest -Uri $c -Method Head -TimeoutSec 6 -UseBasicParsing
                if ($r.StatusCode -ge 200 -and $r.StatusCode -lt 400) { return $c }
            } catch {}
        }
    } finally {
        $ErrorActionPreference = $prev
    }
    return $null
}

function Update-PathFromRegistry {
    # winget changes Machine/User PATH; the current shell still has the old value.
    $parts = @()
    $mach = [Environment]::GetEnvironmentVariable("Path", "Machine")
    if ($mach) { $parts += $mach }
    $user = [Environment]::GetEnvironmentVariable("Path", "User")
    if ($user) { $parts += $user }
    if ($parts.Count -gt 0) { $env:Path = ($parts -join ";") }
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
        if ($p -and (Test-Path $p)) { Start-Process -FilePath $p; return $true }
    }
    return $false
}

function Get-JavaMajor {
    # java -version writes to stderr; do not let Stop preference treat it as failure
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        if (-not (Get-Command java -ErrorAction SilentlyContinue)) { return 0 }
        $out = & java -version 2>&1 | Out-String
        if ($out -match 'version "(\d+)') { return [int]$Matches[1] }
        if ($out -match 'version "1\.(\d+)') { return [int]$Matches[1] }
    } catch {
        return 0
    } finally {
        $ErrorActionPreference = $prev
    }
    return 0
}

function Get-PythonCandidate {
    $venvPy = Join-Path $Root "ai-service\.venv\Scripts\python.exe"
    if (Test-Path $venvPy) { return $venvPy }
    foreach ($c in @("py -3.11", "py -3", "python")) {
        try {
            if ($c -like "py *") {
                $parts = $c.Split(" ")
                $ver = & $parts[0] $parts[1] -c "import sys; print(f'{sys.version_info[0]}.{sys.version_info[1]}')" 2>$null
            } else {
                $ver = & $c -c "import sys; print(f'{sys.version_info[0]}.{sys.version_info[1]}')" 2>$null
            }
            if ($ver -match '^3\.(1[1-9]|[2-9]\d)') {
                return $c
            }
        } catch {}
    }
    return $null
}

function Ensure-WingetPackage([string]$Id, [string]$Label) {
    if (-not (Have-Cmd "winget")) {
        Write-Step "winget missing; cannot auto-install $Label ($Id)"
        return $false
    }
    Write-Step "winget install $Label ($Id)"
    winget install --id $Id -e --accept-package-agreements --accept-source-agreements
    $code = $LASTEXITCODE
    Update-PathFromRegistry
    return ($code -eq 0)
}

$missing = New-Object System.Collections.Generic.List[string]

Write-Step ("repo .\" + (Split-Path $Root -Leaf) + "  (resolved from this script's location)")

# --- Docker ---
if (-not (Have-Cmd "docker")) {
    [void]$missing.Add("Docker Desktop (not installed)")
    if ($InstallMissing) {
        [void](Ensure-WingetPackage "Docker.DockerDesktop" "Docker Desktop")
        Write-Step "Docker Desktop installed; open it once to finish setup, then re-run start.bat"
    }
} elseif (-not (Test-DockerReady)) {
    Write-Step "docker CLI present but daemon not ready"
    if ($InstallMissing) {
        Write-Step "launching Docker Desktop ..."
        if (Start-DockerDesktop) {
            $ddDeadline = (Get-Date).AddSeconds(180)
            while (-not (Test-DockerReady) -and (Get-Date) -lt $ddDeadline) { Start-Sleep -Seconds 3 }
        }
    }
    if (Test-DockerReady) {
        Write-Step "docker daemon became ready"
    } else {
        [void]$missing.Add("Docker Desktop (daemon not running)")
    }
} else {
    Write-Step "docker OK"
}

# --- Java 21+ ---
$javaMajor = Get-JavaMajor
if ($javaMajor -ge 21) {
    Write-Step "java $javaMajor OK"
} else {
    [void]$missing.Add("Java 21+")
    if ($InstallMissing) { [void](Ensure-WingetPackage "Microsoft.OpenJDK.21" "OpenJDK 21") }
}

# --- Maven ---
if (Have-Cmd "mvn") { Write-Step "maven OK" }
else {
    [void]$missing.Add("Maven 3.9+")
    if ($InstallMissing) { [void](Ensure-WingetPackage "Apache.Maven" "Maven") }
}

# --- Node ---
if (Have-Cmd "node") {
    $nv = (& node -v 2>$null)
    Write-Step "node $nv OK"
} else {
    [void]$missing.Add("Node.js 18+")
    if ($InstallMissing) { [void](Ensure-WingetPackage "OpenJS.NodeJS.LTS" "Node.js LTS") }
}
if (-not (Have-Cmd "npm")) {
    if (-not ($missing -contains "Node.js 18+")) { [void]$missing.Add("npm") }
}

# --- Python ---
$pyCand = Get-PythonCandidate
if ($pyCand) { Write-Step "python candidate: $pyCand" }
else {
    [void]$missing.Add("Python 3.11+")
    if ($InstallMissing) { [void](Ensure-WingetPackage "Python.Python.3.11" "Python 3.11") }
}

if ($CheckOnly) {
    if ($missing.Count -gt 0) {
        Write-Step "MISSING: $($missing -join ', ')"
        exit 1
    }
    Write-Step "toolchain check passed"
    # still report bge/env without mutating
    & (Join-Path $PSScriptRoot "download-bge.ps1") -CheckOnly
    $bgeCode = $LASTEXITCODE
    $envPath = Join-Path $Root ".env"
    if (-not (Test-Path $envPath)) { Write-Step "MISSING: .env (copy from .env.example and fill LLM_API_KEY)" ; exit 1 }
    $envText = Get-Content $envPath -Raw -ErrorAction SilentlyContinue
    if ($envText -notmatch '(?m)^LLM_API_KEY=.+' -or $envText -match '(?m)^LLM_API_KEY=\s*$') {
        Write-Step "WARN: LLM_API_KEY empty in .env - SQL/RAG answers need a domestic LLM key"
    }
    if ($bgeCode -eq 0) { Write-Step "bge model ready" ; exit 0 }
    Write-Step "bge model not ready (download-bge exit $bgeCode)"
    exit 2
}

# Re-resolve after possible installs
$javaMajor = Get-JavaMajor
$pyCand = Get-PythonCandidate
# Re-check docker daemon (CLI alone is not enough for compose up)
$dockerReady = $false
if (Have-Cmd "docker") {
    $prevEA = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    docker info 1>$null 2>$null
    if ($LASTEXITCODE -eq 0) { $dockerReady = $true }
    $ErrorActionPreference = $prevEA
}
if (-not $dockerReady) {
    if (-not ($missing | Where-Object { $_ -like "Docker*" })) {
        [void]$missing.Add("Docker Desktop (daemon not running)")
    }
    Write-Step "docker daemon not ready - open Docker Desktop (accept its terms once) and re-run setup"
}
if ($javaMajor -lt 21 -or -not (Have-Cmd "mvn") -or -not (Have-Cmd "node") -or -not (Have-Cmd "npm") -or -not $pyCand -or -not $dockerReady) {
    $still = @()
    if (-not $dockerReady) { $still += "Docker Desktop (daemon running)" }
    if ($javaMajor -lt 21) { $still += "Java 21+" }
    if (-not (Have-Cmd "mvn")) { $still += "Maven" }
    if (-not (Have-Cmd "node") -or -not (Have-Cmd "npm")) { $still += "Node/npm" }
    if (-not $pyCand) { $still += "Python 3.11+" }
    throw "required tools still missing: $($still -join ', '). Auto-install them with: powershell -File .\scripts\setup.ps1 -InstallMissing (then re-run start.bat)"
}

# --- .env ---
$envPath = Join-Path $Root ".env"
$example = Join-Path $Root ".env.example"
if (-not (Test-Path $envPath)) {
    if (-not (Test-Path $example)) { throw "missing .env.example" }
    Copy-Item $example $envPath
    Write-Step "created .env from .env.example - fill LLM_API_KEY before asking questions"
} else {
    Write-Step ".env exists (not overwritten)"
}
$envText = Get-Content $envPath -Raw -ErrorAction SilentlyContinue
if ($envText -notmatch '(?m)^LLM_API_KEY=.+' -or $envText -match '(?m)^LLM_API_KEY=\s*$') {
    Write-Step "WARN: LLM_API_KEY is empty. Demo Q&A needs a DeepSeek/Qwen/etc. key in .env or UI 模型配置."
}

# --- Python venv + pip ---
$venvDir = Join-Path $Root "ai-service\.venv"
$venvPy = Join-Path $venvDir "Scripts\python.exe"
$req = Join-Path $Root "ai-service\requirements.txt"
$marker = Join-Path $venvDir ".mda-requirements.ok"

if (-not $SkipPip) {
    if ($VenvSource -and -not (Test-Path $venvPy)) {
        if (-not (Test-Path (Join-Path $VenvSource "Scripts\python.exe"))) {
            throw "-VenvSource does not look like a venv (no Scripts\python.exe): $VenvSource"
        }
        Write-Step "linking existing venv (zero download): $VenvSource"
        cmd /c mklink /J "$venvDir" "$VenvSource" | Out-Null
        if (-not (Test-Path $venvPy)) { throw "venv link failed: $venvDir" }
    }
    if (-not (Test-Path $venvPy)) {
        Write-Step "creating ai-service\.venv"
        if ($pyCand -like "py *") {
            $parts = $pyCand.Split(" ")
            & $parts[0] $parts[1] -m venv $venvDir
        } else {
            & $pyCand -m venv $venvDir
        }
        if (-not (Test-Path $venvPy)) { throw "venv creation failed" }
    } else {
        Write-Step "venv exists - skip recreate"
    }

    $needPip = $ForceDeps -or -not (Test-Path $marker)
    if (-not $needPip) {
        & $venvPy -c "import fastapi,torch,transformers,paddleocr" 1>$null 2>$null
        if ($LASTEXITCODE -ne 0) { $needPip = $true }
    }
    if ($needPip) {
        # Order the mirrors by what actually answers right now, then keep two hard fallbacks.
        # --index-url is passed explicitly so a broken global pip.ini cannot block the install.
        $attempts = @()
        $idx = Resolve-PipIndex
        if ($idx) { $attempts += $idx }
        foreach ($f in @("https://pypi.org/simple", "https://mirrors.aliyun.com/pypi/simple")) {
            if ($attempts -notcontains $f) { $attempts += $f }
        }
        Write-Step "pip install -r ai-service\requirements.txt (first run only; may take several minutes)"
        $pipOk = $false
        foreach ($a in $attempts) {
            $hostName = ([Uri]$a).Host
            Write-Step "using index $a"
            & $venvPy -m pip install -r $req --index-url $a --trusted-host $hostName `
                --retries 5 --timeout 60 --prefer-binary --disable-pip-version-check
            if ($LASTEXITCODE -eq 0) { $pipOk = $true; break }
            Write-Step "that index failed - trying the next one (already-downloaded wheels are cached)"
        }
        if (-not $pipOk) {
            throw "pip install failed on every mirror. Usually the network / VPN blocks PyPI. Re-run start.bat when the network is normal - downloaded wheels are cached and will not be fetched twice."
        }
        $reqHash = (Get-FileHash $req -Algorithm SHA256).Hash
        Set-Content -Path $marker -Value $reqHash -Encoding ASCII
        Write-Step "pip deps installed"
    } else {
        Write-Step "pip deps OK - skip reinstall"
    }
}

# --- BGE ---
if (-not $SkipBge) {
    $bgeArgs = @{}
    if ($ForceBge) { $bgeArgs["Force"] = $true }
    & (Join-Path $PSScriptRoot "download-bge.ps1") @bgeArgs
    if ($LASTEXITCODE -ne 0) { throw "download-bge.ps1 failed" }
}

# --- npm ---
if (-not $SkipNpm) {
    $nm = Join-Path $Root "frontend\node_modules\vite"
    if ((Test-Path $nm) -and -not $ForceDeps) {
        Write-Step "frontend node_modules OK - skip npm install"
    } else {
        Write-Step "npm install in frontend"
        Push-Location (Join-Path $Root "frontend")
        try {
            # Default npmjs is slow or unreachable on many campus networks; try the domestic
            # mirror first and fall back to the default registry, so either network works.
            $prevEA = $ErrorActionPreference
            $ErrorActionPreference = "Continue"
            Write-Step "npm install (registry: npmmirror)"
            npm install --registry=https://registry.npmmirror.com --no-audit --no-fund
            if ($LASTEXITCODE -ne 0) {
                Write-Step "npmmirror failed - retry with the default npm registry"
                npm install --no-audit --no-fund
            }
            $npmCode = $LASTEXITCODE
            $ErrorActionPreference = $prevEA
            if ($npmCode -ne 0) {
                throw "npm install failed on both registries (npmmirror + default). Check network or proxy, then re-run start.bat."
            }
        } finally { Pop-Location }
    }
}

# --- Maven deps (warm cache; skip if offline cache already warm is hard - resolve is idempotent) ---
if ($ForceDeps) {
    Write-Step "mvn dependency:resolve"
    Push-Location (Join-Path $Root "backend")
    try {
        mvn -q dependency:resolve
        if ($LASTEXITCODE -ne 0) { throw "mvn dependency:resolve failed" }
    } finally { Pop-Location }
} else {
    Write-Step "maven deps: will resolve on first spring-boot:run if missing"
}

Write-Step "setup complete"
Write-Step "next: powershell -ExecutionPolicy Bypass -File .\scripts\start.ps1"
