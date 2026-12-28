#requires -Version 5.1
<#
.SYNOPSIS
    AirMirror 本地一键构建打包：Android APK + PC 便携 ZIP + PC 安装包 setup.exe。

.DESCRIPTION
    把两段已有流程串成一个命令，产出可直接分发/上传的三件套：
      1) scripts\build_launcher.ps1 —— 按 android-tools.config.json 自动挑 17-22 区间的 JDK，
         跑单测并打 APK；
      2) scripts\package-pc.ps1    —— :pc-client:installDist → jlink 精简 JRE →
         便携 ZIP → NSIS 未签名 setup EXE。
    末尾统一校验产物是否齐全并打印大小与 SHA-256；任一缺失即以非零码退出。

    本脚本不推送、不打 tag、不碰 GitHub。要发版请用 scripts\release.ps1
    （或双击 scripts\一键发布.bat），它会复用同一套构建与打包逻辑。

.PARAMETER VersionPatch
    显式指定版本号后缀 YYYYMMDD-NNN。缺省时自动取「当日序号 +1」，
    与 APK 的 versionName、PC 包文件名、后续 tag 三者保持一致。

.PARAMETER DebugBuild
    打 debug APK（默认 release）。debug 包同样会带上同一个 patch，便于对照排查。

.PARAMETER SkipTests
    跳过 JVM 单测。只建议在刚跑过测试、只想重打包时使用。

.PARAMETER SkipPc
    只打 APK，不做 PC 打包。

.PARAMETER SkipInstaller
    做 PC 便携 ZIP，但不编译 setup EXE（没有 NSIS 时的降级路径）。

.PARAMETER ReusePcBuild
    复用 pc-client 的 installDist 产物，跳过 :pc-client:installDist（透传 package-pc.ps1 -SkipBuild）。

.PARAMETER Online
    Gradle 不追加 --offline（改过依赖后需要）。

.EXAMPLE
    .\scripts\build-package.ps1

.EXAMPLE
    .\scripts\build-package.ps1 -SkipTests -VersionPatch 20261202-001
#>
param(
    [string]$VersionPatch = '',
    [switch]$DebugBuild,
    [switch]$SkipTests,
    [switch]$SkipPc,
    [switch]$SkipInstaller,
    [switch]$ReusePcBuild,
    [switch]$Online
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'sha256-util.ps1')
$root = Split-Path -Parent $PSScriptRoot

function Fail([string]$message) {
    Write-Host "[FAIL] $message" -ForegroundColor Red
    exit 1
}
function Step([string]$text) {
    Write-Host ''
    Write-Host "== $text" -ForegroundColor Cyan
}
function Ok([string]$text) { Write-Host "   OK  $text" -ForegroundColor Green }
function Warn([string]$text) { Write-Host "   !!  $text" -ForegroundColor Yellow }

if ($VersionPatch -and $VersionPatch -notmatch '^\d{8}-\d{3}$') {
    Fail "-VersionPatch 必须形如 YYYYMMDD-NNN：$VersionPatch"
}

# 版本只有一处真相：APK 的 versionName、PC 包文件名、后续 tag 都用它。
if (-not $VersionPatch) {
    $today = Get-Date -Format 'yyyyMMdd'
    $seq = 0
    # 唯一状态源是 .build-state/patch-sequence.json（build.ps1 写入）；patch.txt 仅作旧版本兼容回退。
    $seqFile = Join-Path $root '.build-state\patch-sequence.json'
    $patchFile = Join-Path $root '.build-state\patch.txt'
    if (Test-Path -LiteralPath $seqFile) {
        try {
            $state = Get-Content -LiteralPath $seqFile -Raw -Encoding UTF8 | ConvertFrom-Json
            if ("$($state.date)" -eq $today -and "$($state.seq)" -match '^\d+$') { $seq = [int]$state.seq }
        } catch {
            Warn "patch-sequence.json 解析失败，回退读取 patch.txt：$($_.Exception.Message)"
        }
    }
    if ($seq -eq 0 -and (Test-Path -LiteralPath $patchFile)) {
        $last = (Get-Content -LiteralPath $patchFile -Raw).Trim()
        if ($last -match "^$today-(\d{3})$") { $seq = [int]$Matches[1] }
    }
    $VersionPatch = '{0}-{1:D3}' -f $today, ($seq + 1)
    Warn "未指定 -VersionPatch，自动使用当日新 patch：$VersionPatch"
}

$version = "0.1.0-m0.$VersionPatch"
$variant = if ($DebugBuild) { 'debug' } else { 'release' }
Write-Host "AirMirror 一键打包" -ForegroundColor Cyan
Write-Host "  版本  $version"
Write-Host "  变体  $variant"
Write-Host "  根目录 $root"

Step '构建 APK'
$buildArgs = @{ VersionPatch = $VersionPatch; Release = (-not $DebugBuild) }
if ($SkipTests) { $buildArgs['SkipTests'] = $true }
if ($Online) { $buildArgs['Online'] = $true }
$buildLauncher = Join-Path $PSScriptRoot 'build_launcher.ps1'
if (-not (Test-Path -LiteralPath $buildLauncher)) { Fail "缺少构建脚本：$buildLauncher" }
& $buildLauncher @buildArgs
if ($LASTEXITCODE -ne 0) { Fail "APK 构建失败（exit=$LASTEXITCODE）。" }
Ok "APK 构建完成（$variant）"

$pcZip = ''
$pcExe = ''
if ($SkipPc) {
    Step '跳过 PC 打包'
    Warn '按 -SkipPc 只产出 APK'
} else {
    Step '打包 PC（便携 ZIP + setup EXE）'
    $pcArgs = @{ VersionPatch = $VersionPatch }
    if ($ReusePcBuild) { $pcArgs['SkipBuild'] = $true }
    if ($SkipInstaller) { $pcArgs['SkipInstaller'] = $true }
    if ($Online) { $pcArgs['Online'] = $true }
    $packageScript = Join-Path $PSScriptRoot 'package-pc.ps1'
    if (-not (Test-Path -LiteralPath $packageScript)) { Fail "缺少打包脚本：$packageScript" }
    & $packageScript @pcArgs
    if ($LASTEXITCODE -ne 0) { Fail "PC 打包失败（exit=$LASTEXITCODE）。" }
    $pcZip = Join-Path $root "release\release\AirMirror-PC-$version-win-x64.zip"
    $pcExe = Join-Path $root "release\release\AirMirror-PC-$version-win-x64-setup.exe"
    Ok 'PC 打包完成'
}

Step '校验产物'
$apkDir = Join-Path $root ("release\" + $variant)
if (-not (Test-Path -LiteralPath $apkDir)) { Fail "APK 目录不存在：$apkDir" }
$apks = @(Get-ChildItem -LiteralPath $apkDir -Filter "*$VersionPatch*.apk" -ErrorAction SilentlyContinue)
if ($apks.Count -eq 0) {
    $apks = @(Get-ChildItem -LiteralPath $apkDir -Filter '*.apk' -ErrorAction SilentlyContinue)
    if ($apks.Count -gt 0) { Warn "没有文件名带 $VersionPatch 的 APK，以下产物可能是旧版本，请核对 versionName。" }
}
if ($apks.Count -eq 0) { Fail "没有找到 APK：$apkDir" }

$rows = @()
foreach ($apk in $apks) {
    $rows += [pscustomobject]@{
        kind = 'APK'
        path = $apk.FullName
        bytes = $apk.Length
        sha256 = (Get-Sha256Hex $apk.FullName)
    }
}
if ($pcZip) {
    if (-not (Test-Path -LiteralPath $pcZip)) { Fail "PC 便携 ZIP 未生成：$pcZip" }
    $zipItem = Get-Item -LiteralPath $pcZip
    $rows += [pscustomobject]@{
        kind = 'PC-ZIP'
        path = $zipItem.FullName
        bytes = $zipItem.Length
        sha256 = (Get-Sha256Hex $zipItem.FullName)
    }
}
if ($pcExe) {
    if (-not (Test-Path -LiteralPath $pcExe)) { Fail "PC setup EXE 未生成：$pcExe" }
    $exeItem = Get-Item -LiteralPath $pcExe
    $rows += [pscustomobject]@{
        kind = 'PC-EXE'
        path = $exeItem.FullName
        bytes = $exeItem.Length
        sha256 = (Get-Sha256Hex $exeItem.FullName)
    }
}

Write-Host ''
foreach ($row in $rows) {
    Write-Host ("  {0,-7} {1:N0} B  {2}" -f $row.kind, $row.bytes, (Split-Path -Leaf $row.path)) -ForegroundColor Green
    Write-Host ("          SHA-256 {0}" -f $row.sha256) -ForegroundColor DarkGray
}

Step '完成'
Ok "版本 $version 打包完成，共 $($rows.Count) 件产物"
Write-Host "   发布：scripts\release.ps1 -Tag v$version（或双击 scripts\一键发布.bat）" -ForegroundColor DarkGray
Write-Host "   PC 包验证：scripts\test-pc-package.ps1 -TestInstaller" -ForegroundColor DarkGray

[pscustomobject]@{
    version = $version
    variant = $variant
    artifacts = $rows
} | ConvertTo-Json -Depth 5
