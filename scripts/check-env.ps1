# Preflight checklist for judges. Read-only: installs nothing, starts nothing, writes nothing.
# Usage: double-click check.bat, or powershell -ExecutionPolicy Bypass -File .\scripts\check-env.ps1
# Exit code: 0 = ready to run start.bat; 1 = something must be fixed first.

$ErrorActionPreference = "Continue"
$Root = Split-Path -Parent $PSScriptRoot
Set-Location $Root

$script:miss = 0
$script:warn = 0

function DispLen([string]$text) {
    $n = 0
    foreach ($ch in $text.ToCharArray()) {
        if ([int]$ch -gt 127) { $n += 2 } else { $n += 1 }
    }
    return $n
}

function Line([string]$tag, [string]$name, [string]$detail) {
    $pad = $name
    while ((DispLen $pad) -lt 24) { $pad += " " }
    $label = "[ OK ]"
    if ($tag -eq "WARN") { $label = "[WARN]" }
    if ($tag -eq "MISS") { $label = "[MISS]" }
    if ($tag -eq "WARN") { $script:warn++ }
    if ($tag -eq "MISS") { $script:miss++ }
    Write-Output ($label + " " + $pad + $detail)
}

function Have-Cmd([string]$Name) {
    return [bool](Get-Command $Name -ErrorAction SilentlyContinue)
}

function Test-PortBusy([int]$Port) {
    $c = Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue |
        Select-Object -First 1
    return $null -ne $c
}

Write-Output ""
Write-Output "MutiDataAgent 一键启动前置检查（只读，不安装、不启动任何东西）"
Write-Output ("目录 " + $Root)
Write-Output ("时间 " + (Get-Date -Format "yyyy-MM-dd HH:mm:ss"))
Write-Output ("-" * 76)

# --- 1. Docker ---
$dockerCli = Have-Cmd "docker"
$dockerReady = $false
if ($dockerCli) {
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    docker info *> $null
    $dockerReady = ($LASTEXITCODE -eq 0)
    $ErrorActionPreference = $prev
}
if (-not $dockerCli) {
    Line "MISS" "Docker Desktop" "未安装；装好后手动打开一次并接受条款"
} elseif (-not $dockerReady) {
    Line "MISS" "Docker 守护进程" "未运行；先打开 Docker Desktop 再重跑"
} else {
    $dv = (docker version --format "{{.Server.Version}}" 2>$null)
    Line "OK" "Docker 守护进程" ("已就绪 Engine " + $dv)
}

# --- 2. Toolchain ---
$javaMajor = 0
if (Have-Cmd "java") {
    $out = (& cmd /c "java -version 2>&1" | Out-String)
    if ($out -match 'version "1\.(\d+)') { $javaMajor = [int]$Matches[1] }
    elseif ($out -match 'version "(\d+)') { $javaMajor = [int]$Matches[1] }
}
if ($javaMajor -ge 21) { Line "OK" "Java" ("版本 " + $javaMajor) }
elseif ($javaMajor -gt 0) { Line "MISS" "Java" ("版本 " + $javaMajor + "，需要 21 或更高") }
else { Line "MISS" "Java" "未找到，需要 JDK 21" }

if (Have-Cmd "mvn") {
    $mvnOut = (& cmd /c "mvn -v 2>&1" | Out-String)
    $mvnVer = ""
    if ($mvnOut -match 'Apache Maven (\S+)') { $mvnVer = $Matches[1] }
    Line "OK" "Maven" ("版本 " + $mvnVer)
} else {
    Line "MISS" "Maven" "未找到；setup.ps1 可自动安装"
}

if (Have-Cmd "node") {
    $nv = (& node -v 2>$null)
    Line "OK" "Node.js" ("版本 " + $nv)
} else {
    Line "MISS" "Node.js" "未找到，需 18 或更高"
}
if (Have-Cmd "npm") { Line "OK" "npm" "可用" } else { Line "MISS" "npm" "未找到" }

$pyOk = $false
$pyDesc = ""
if (Have-Cmd "py") {
    $v = (& cmd /c "py -3.11 --version 2>&1" | Out-String)
    if ($v -match "3\.11") { $pyOk = $true; $pyDesc = "py -3.11" }
}
if (-not $pyOk -and (Have-Cmd "python")) {
    $v = (& cmd /c "python --version 2>&1" | Out-String)
    if ($v -match "3\.(9|10|11|12)") { $pyOk = $true; $pyDesc = $v.Trim() }
}
if ($pyOk) { Line "OK" "Python" $pyDesc } else { Line "MISS" "Python" "未找到 3.9+，推荐 3.11" }

# --- 3. Ports ---
$busy = @()
foreach ($p in 3306, 5433, 5434, 6379, 8000, 8080, 5173) {
    if (Test-PortBusy $p) { $busy += $p }
}
if ($busy.Count -eq 0) {
    Line "OK" "端口" "3306/5433/5434/6379/8000/8080/5173 全空闲"
} else {
    Line "WARN" "端口" ("被占用 " + ($busy -join ",") + "，若本系统在跑可忽略")
}

# --- 4. Model weights ---
$bge = Join-Path $Root "ai-service\models\bge-large-zh-v1.5\config.json"
if (Test-Path $bge) { Line "OK" "向量模型 BGE" "已随包提供，免下载" }
else { Line "MISS" "向量模型 BGE" "缺失，setup.ps1 会下载" }

# --- 5. LLM key ---
$envPath = Join-Path $Root ".env"
$keyOk = $false
if (Test-Path $envPath) {
    $text = Get-Content $envPath -Raw -ErrorAction SilentlyContinue
    if ($text -match '(?m)^LLM_API_KEY=\s*\S+') { $keyOk = $true }
}
if ($keyOk) {
    Line "OK" "大模型密钥" "LLM_API_KEY 已填写"
} else {
    Line "WARN" "大模型密钥" "未填；在「模型配置」页填，否则问答报错"
}

# --- 6. Prepared dependencies (only affect first-run time) ---
$venvPy = Join-Path $Root "ai-service\.venv\Scripts\python.exe"
$marker = Join-Path $Root "ai-service\.venv\.mda-requirements.ok"
if ((Test-Path $venvPy) -and (Test-Path $marker)) { Line "OK" "Python 依赖" "已就绪，跳过 pip" }
else { Line "WARN" "Python 依赖" "首次 pip 安装约 10 分钟，需联网" }

$vite = Join-Path $Root "frontend\node_modules\vite"
if (Test-Path $vite) { Line "OK" "前端依赖" "已就绪，跳过 npm" }
else { Line "WARN" "前端依赖" "首次 npm install 约 1-3 分钟" }

Write-Output ("-" * 76)
if ($script:miss -eq 0) {
    Write-Output "结论：环境齐备，可以双击 start.bat。"
    if ($script:warn -gt 0) {
        Write-Output ("      另有 " + $script:warn + " 项提示，不阻断启动，按上面说明处理即可。")
    }
    Write-Output "      首次启动约 20 分钟（拉镜像、装依赖），之后约 100 秒。"
    exit 0
} else {
    Write-Output ("结论：有 " + $script:miss + " 项必须先解决，按上面 [MISS] 的说明处理后再运行 start.bat。")
    Write-Output "      也可以直接运行 start.bat，它会尝试用 winget 自动安装缺失工具。"
    exit 1
}
