# AirMirror WGC 原生助手构建脚本
#
# 设计原则（2026-11-30）：工具链一律来自工作空间之外的全机共享目录，本项目不内嵌任何
# SDK / 编译器。此前 pc-client/wgc-helper/.tools/ 内嵌了 w64devkit + Windows SDK nuget
# （约 1992 MB），既无法随仓库分发，也让工作空间体积失控，已移除。
#
# 依赖：全局 rustup 的 stable-x86_64-pc-windows-msvc 工具链 + 本机共享 msvc-kit
#      （便携 MSVC 编译器 + Windows SDK）。msvc-kit 位置按以下顺序解析，可用
#      -MsvcKit 或环境变量 AIRMIRROR_MSVC_KIT 覆盖：
#        1. -MsvcKit 参数
#        2. $env:AIRMIRROR_MSVC_KIT
#        3. D:\Code\Data_MSVC\msvc-kit\data
#        4. %LOCALAPPDATA%\msvc-kit\data
#        5. %USERPROFILE%\.msvc-kit\data
#
# 用法：
#   powershell -ExecutionPolicy Bypass -File scripts\build-wgc-helper.ps1
#   powershell -ExecutionPolicy Bypass -File scripts\build-wgc-helper.ps1 -Debug
#   powershell -ExecutionPolicy Bypass -File scripts\build-wgc-helper.ps1 -CopyTo <目录>

param(
    [switch]$Debug,
    [switch]$Clean,
    [string]$MsvcKit = '',
    [string]$CopyTo = ''
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'sha256-util.ps1')

function Stop-WithError([string]$message, [string]$hint = '') {
    Write-Host "[FAIL] $message" -ForegroundColor Red
    if ($hint) { Write-Host "       $hint" -ForegroundColor Yellow }
    exit 1
}

$root = Split-Path -Parent $PSScriptRoot
$crateDir = Join-Path $root 'pc-client\wgc-helper'
# 构建产物沿用项目约定：release/ 是唯一的可丢弃产物根，删掉即彻底清理。
$targetDir = Join-Path $root 'release\build\wgc-helper'

if (-not (Test-Path (Join-Path $crateDir 'Cargo.toml'))) {
    Stop-WithError "找不到 Rust crate：$crateDir"
}

# ---- 1. 解析 msvc-kit（便携 MSVC + Windows SDK） ----
$kitCandidates = @()
if ($MsvcKit) { $kitCandidates += $MsvcKit }
if ($env:AIRMIRROR_MSVC_KIT) { $kitCandidates += $env:AIRMIRROR_MSVC_KIT }
$kitCandidates += 'D:\Code\Data_MSVC\msvc-kit\data'
$kitCandidates += (Join-Path $env:LOCALAPPDATA 'msvc-kit\data')
$kitCandidates += (Join-Path $env:USERPROFILE '.msvc-kit\data')

$kitRoot = $null
foreach ($candidate in $kitCandidates) {
    if ($candidate -and
        (Test-Path (Join-Path $candidate 'VC\Tools\MSVC')) -and
        (Test-Path (Join-Path $candidate 'Windows Kits\10\Lib'))) {
        $kitRoot = $candidate
        break
    }
}
if (-not $kitRoot) {
    Stop-WithError '找不到可用的 msvc-kit（需同时含 VC\Tools\MSVC 与 Windows Kits\10\Lib）' '请安装便携 MSVC+SDK，或用 -MsvcKit <路径> / 环境变量 AIRMIRROR_MSVC_KIT 指定。'
}

# 取版本号最大的 MSVC 与 Windows SDK，避免把版本写死在脚本里。
$vcVersion = Get-ChildItem (Join-Path $kitRoot 'VC\Tools\MSVC') -Directory |
    Sort-Object { [version]($_.Name -replace '[^0-9.]', '') } -Descending |
    Select-Object -First 1
$sdkVersion = Get-ChildItem (Join-Path $kitRoot 'Windows Kits\10\Lib') -Directory |
    Sort-Object { [version]($_.Name -replace '[^0-9.]', '') } -Descending |
    Select-Object -First 1
if (-not $vcVersion -or -not $sdkVersion) {
    Stop-WithError "msvc-kit 目录不完整：$kitRoot"
}

$vcDir = $vcVersion.FullName
$sdkDir = Join-Path $kitRoot 'Windows Kits\10'
$sdkLib = $sdkVersion.Name
$vcHost = Join-Path $vcDir 'bin\Hostx64\x64'

if (-not (Test-Path (Join-Path $vcHost 'link.exe'))) {
    Stop-WithError "未找到 x64 链接器：$vcHost\link.exe"
}
$kernel32 = Join-Path $sdkDir "Lib\$sdkLib\um\x64\kernel32.lib"
if (-not (Test-Path $kernel32)) {
    Stop-WithError "Windows SDK 缺少 x64 kernel32.lib：$sdkDir\Lib\$sdkLib\um\x64"
}

# ---- 2. 注入编译环境 ----
# 注意：从 Git Bash 启动 PowerShell 时，PATH 里 Git 的 /usr/bin 会先命中 coreutils 的
# link.exe，导致 rustc 链接阶段报 "link: extra operand"。这里把 MSVC 目录前置，
# 并在下面断言 link.exe 确实解析到 MSVC 版本。
$env:PATH = "$vcHost;$(Join-Path $sdkDir "bin\$sdkLib\x64");$env:PATH"
$env:INCLUDE = "$(Join-Path $vcDir 'include');$(Join-Path $sdkDir "Include\$sdkLib\ucrt");$(Join-Path $sdkDir "Include\$sdkLib\shared");$(Join-Path $sdkDir "Include\$sdkLib\um")"
$env:LIB = "$(Join-Path $vcDir 'lib\x64');$(Join-Path $sdkDir "Lib\$sdkLib\ucrt\x64");$(Join-Path $sdkDir "Lib\$sdkLib\um\x64")"

$linkCmd = Get-Command link.exe -ErrorAction SilentlyContinue
if (-not $linkCmd -or $linkCmd.Source -notlike "$vcHost*") {
    Stop-WithError "link.exe 解析到了非 MSVC 版本：$($linkCmd.Source)" 'PATH 被 Git/Cygwin 的 coreutils 提前占用，请从 PowerShell 直接运行本脚本。'
}

# ---- 3. 解析 Rust 工具链 ----
if (-not (Get-Command rustup -ErrorAction SilentlyContinue)) {
    Stop-WithError '未找到 rustup' '请先安装 Rust：https://rustup.rs'
}
$toolchains = & rustup toolchain list 2>$null
if (-not ($toolchains -match 'stable-x86_64-pc-windows-msvc')) {
    Stop-WithError '缺少 stable-x86_64-pc-windows-msvc 工具链' '执行：rustup toolchain install stable-x86_64-pc-windows-msvc'
}

# ---- 4. 构建 ----
# 不使用数组变量做参数展开：单元素数组会被 PowerShell 折叠成标量，再 splatting 会把
# 字符串按字符拆开，cargo 收到孤立的 '-' 而报 "unexpected argument"。两端各写一遍。
$profileName = if ($Debug) { 'debug' } else { 'release' }

if ($Clean -and (Test-Path $targetDir)) {
    Write-Host "[info] 清理构建目录：$targetDir"
    Remove-Item $targetDir -Recurse -Force
}

Write-Host "[info] msvc-kit  : $kitRoot" -ForegroundColor Cyan
Write-Host "[info] MSVC      : $($vcVersion.Name)" -ForegroundColor Cyan
Write-Host "[info] Win SDK   : $sdkLib" -ForegroundColor Cyan
Write-Host "[info] target    : $targetDir" -ForegroundColor Cyan

Push-Location $crateDir
try {
    if ($Debug) {
        & rustup run stable-x86_64-pc-windows-msvc cargo build --target-dir $targetDir
    } else {
        & rustup run stable-x86_64-pc-windows-msvc cargo build --release --target-dir $targetDir
    }
    $cargoExit = $LASTEXITCODE
} finally {
    Pop-Location
}
if ($cargoExit -ne 0) {
    Stop-WithError "cargo build 失败（退出码 $cargoExit）"
}

$exe = Join-Path $targetDir "$profileName\airmirror-wgc-helper.exe"
if (-not (Test-Path $exe)) {
    Stop-WithError "构建结束但未找到产物：$exe"
}

$hash = (Get-Sha256Hex $exe).ToUpperInvariant()
$sizeMb = [math]::Round((Get-Item $exe).Length / 1MB, 2)
Write-Host "[ OK ] $exe" -ForegroundColor Green
Write-Host "       $sizeMb MB  SHA256 $hash"

if ($CopyTo) {
    if (-not (Test-Path $CopyTo)) { New-Item -ItemType Directory -Path $CopyTo -Force | Out-Null }
    $dest = Join-Path $CopyTo 'airmirror-wgc-helper.exe'
    Copy-Item $exe $dest -Force
    Write-Host "[info] 已复制到：$dest" -ForegroundColor Green
}

Write-Host ''
Write-Host '提示：pc-client 通过 WgcHelperLocator 查找该可执行文件，可用' -ForegroundColor DarkGray
Write-Host '      $env:AIRMIRROR_WGC_HELPER = "<上面输出的 exe 绝对路径>"' -ForegroundColor DarkGray
Write-Host '      或 -CopyTo 到 pc-client 的可执行目录。' -ForegroundColor DarkGray
