#requires -Version 5.1
<#
.SYNOPSIS
    Verify the PC package end-to-end on the current Windows machine.

.DESCRIPTION
    Checks ZIP layout, silent install into a temp directory, bundled-runtime self-check,
    firewall/check dry-run, and uninstall without touching the user's real config,
    shortcuts or HKCU uninstall entry.

.PARAMETER Zip
    PC 便携 ZIP 路径。缺省取 release\release 下最新的 AirMirror-PC-*-win-x64.zip。

.PARAMETER KeepTemp
    保留 build\pc-package-test-<时间戳> 临时目录，便于事后翻查。

.PARAMETER TestInstaller
    额外验证同一版本的 setup EXE：/S 静默安装到临时目录 -> 校验文件、VERSION、
    注册表 InstallDir/Version、卸载项与开始菜单 -> 自带 JRE 自检 -> Uninstall.exe /S
    静默卸载 -> 校验目录与注册表全部清干净。
    本机已有 AirMirror PC 安装时脚本会直接拒绝（验证会覆盖真实注册表与快捷方式）。
#>
param(
    [string]$Zip = '',
    [switch]$KeepTemp,
    [switch]$TestInstaller
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$outDir = Join-Path $root 'release\release'

if ([string]::IsNullOrWhiteSpace($Zip)) {
    $latest = Get-ChildItem -LiteralPath $outDir -Filter 'AirMirror-PC-*-win-x64.zip' -ErrorAction SilentlyContinue |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if (-not $latest) { throw "No PC ZIP found in $outDir" }
    $Zip = $latest.FullName
}
$Zip = [System.IO.Path]::GetFullPath($Zip)
if (-not (Test-Path -LiteralPath $Zip)) { throw "ZIP not found: $Zip" }

Add-Type -AssemblyName System.IO.Compression.FileSystem
$archive = [System.IO.Compression.ZipFile]::OpenRead($Zip)
$required = @(
    'AirMirror-PC.bat',
    'install.ps1',
    'app/lib/pc-client.jar',
    'app/runtime/bin/java.exe',
    'app/runtime/bin/javaw.exe',
    'scripts/fix-firewall.ps1',
    'scripts/remove-firewall.ps1',
    'scripts/uninstall.ps1',
    'README.txt',
    'VERSION',
    'BUILD-INFO.json'
)
try {
    # PS 5.1 的 ZipArchiveEntry.FullName 会把路径分隔符归一成反斜杠，而 ZIP 内实际
    # 存的是正斜杠；不统一就会把整包判成「缺文件」。
    $names = @($archive.Entries | ForEach-Object { $_.FullName -replace '\\', '/' })
    $missing = $required | Where-Object { $names -notcontains $_ }
    if ($missing.Count -gt 0) { throw "ZIP missing entries: $($missing -join ', ')" }
} finally {
    $archive.Dispose()
}
Write-Host "[OK] ZIP layout: $Zip" -ForegroundColor Green

$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$tempRoot = Join-Path $root "build\pc-package-test-$stamp"
New-Item -ItemType Directory -Path $tempRoot -Force | Out-Null
$packageRoot = Join-Path $tempRoot 'package'
$installDir = Join-Path $tempRoot 'installed'
Expand-Archive -LiteralPath $Zip -DestinationPath $packageRoot -Force
$zipVersion = (Get-Content -LiteralPath (Join-Path $packageRoot 'VERSION') -Raw).Trim()

$installWatch = [Diagnostics.Stopwatch]::StartNew()
$installOutput = & (Join-Path $packageRoot 'install.ps1') -Silent -InstallDir $installDir -NoShortcuts -NoRegistry *>&1
$installWatch.Stop()
$installExit = $LASTEXITCODE
if ($installExit -ne 0 -or ($installOutput -join "`n") -notmatch 'INSTALL_OK') {
    throw "Silent install failed (exit=$installExit): $($installOutput -join ' ')"
}
Write-Host '[OK] silent install' -ForegroundColor Green

$java = Join-Path $installDir 'app\runtime\bin\java.exe'
$classpath = Join-Path $installDir 'app\lib\*'
$selfCheck = & $java -cp $classpath io.github.wangnan05563.airmirror.pc.Main --self-check 2>&1
if ($LASTEXITCODE -ne 0 -or ($selfCheck -join "`n") -notmatch 'AIRMIRROR_PC_SELF_CHECK_OK') {
    throw "Bundled runtime self-check failed: $($selfCheck -join ' ')"
}
Write-Host "[OK] bundled runtime: $($selfCheck | Select-Object -First 1)" -ForegroundColor Green

$fix = Join-Path $installDir 'scripts\fix-firewall.ps1'
$check = & $fix -Check 2>&1
if (($check -join "`n") -notmatch 'RULES=\d+') { throw "firewall -Check did not return RULES: $($check -join ' ')" }
$dry = & $fix -DryRun 2>&1
if (($dry -join "`n") -notmatch 'WOULD_CREATE') { throw "firewall -DryRun did not return planned rules: $($dry -join ' ')" }
$removeDry = & (Join-Path $installDir 'scripts\remove-firewall.ps1') -DryRun 2>&1
if (($removeDry -join "`n") -notmatch 'WOULD_REMOVE') { throw "remove-firewall -DryRun did not return planned names: $($removeDry -join ' ')" }
Write-Host "[OK] firewall scripts: $($check -join ' | ')" -ForegroundColor Green

$uninstall = Join-Path $installDir 'scripts\uninstall.ps1'
$uninstallWatch = [Diagnostics.Stopwatch]::StartNew()
$uninstallOutput = & $uninstall -Silent -InstallDir $installDir -KeepConfig -KeepFirewall -NoRegistry *>&1
$uninstallWatch.Stop()
$uninstallExit = $LASTEXITCODE
if ($uninstallExit -ne 0 -or ($uninstallOutput -join "`n") -notmatch 'UNINSTALL_OK') {
    throw "Uninstall failed (exit=$uninstallExit): $($uninstallOutput -join ' ')"
}
Start-Sleep -Milliseconds 800
if (Test-Path -LiteralPath $installDir) {
    throw "Uninstall left program directory: $installDir"
}
Write-Host '[OK] uninstall removed program directory (config kept by design)' -ForegroundColor Green

# ---------------------------------------------------------------------------
# setup EXE 验证（-TestInstaller）
#   静默安装到临时目录 -> 校验落地文件/版本/注册表/开始菜单 -> 自带 JRE 自检
#   -> 静默卸载 -> 校验目录与注册表被清理。
# 只在没有既有安装的机器上跑：安装器会重写 HKCU 与开始菜单项，不能拿真实安装做实验。
# ---------------------------------------------------------------------------
$installerResult = $null
if ($TestInstaller) {
    $installer = $Zip -replace '-win-x64\.zip$', '-win-x64-setup.exe'
    if (-not (Test-Path -LiteralPath $installer)) {
        throw "找不到与 ZIP 同版本的 setup EXE：$installer（先跑 scripts\package-pc.ps1）"
    }
    # NSIS 的 /D 必须是不带引号的绝对路径且作为最后一个参数，因此这里不接受含空格的临时路径。
    $exeInstallDir = Join-Path $tempRoot 'installed-by-exe'
    if ($exeInstallDir -match '\s') { throw "临时路径含空格，NSIS /D 无法正确解析：$exeInstallDir" }
    $regKey = 'HKCU:\Software\AirMirror\PC'
    $uninstallKey = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\AirMirrorPC'
    $startMenuDir = Join-Path $env:APPDATA 'Microsoft\Windows\Start Menu\Programs\AirMirror'
    # 已有真实安装时直接拒绝：验证过程会覆盖同一组注册表键与快捷方式，事后无法还原。
    if ((Test-Path -LiteralPath $regKey) -or (Test-Path -LiteralPath $uninstallKey) -or (Test-Path -LiteralPath $startMenuDir)) {
        throw "本机已有 AirMirror PC 安装痕迹（HKCU\Software\AirMirror\PC / 卸载项 / 开始菜单）。-TestInstaller 会覆盖它们，请先卸载再验证。"
    }

    $installerItem = Get-Item -LiteralPath $installer
    Write-Host "[INFO] setup EXE: $($installerItem.FullName)" -ForegroundColor Cyan

    $exeWatch = [Diagnostics.Stopwatch]::StartNew()
    $installProc = Start-Process -FilePath $installerItem.FullName -ArgumentList @('/S', "/D=$exeInstallDir") -Wait -PassThru
    $exeWatch.Stop()
    if ($installProc.ExitCode -ne 0) { throw "setup EXE 静默安装失败（exit=$($installProc.ExitCode)）" }
    if (-not (Test-Path -LiteralPath $exeInstallDir)) { throw "setup EXE 返回成功但安装目录不存在：$exeInstallDir" }

    foreach ($rel in @('AirMirror-PC.bat', 'Uninstall.exe', 'app\lib\pc-client.jar', 'app\runtime\bin\javaw.exe', 'VERSION', 'BUILD-INFO.json')) {
        if (-not (Test-Path -LiteralPath (Join-Path $exeInstallDir $rel))) { throw "setup EXE 装完缺少文件：$rel" }
    }
    $installedVersion = (Get-Content -LiteralPath (Join-Path $exeInstallDir 'VERSION') -Raw).Trim()
    if ($installedVersion -ne $zipVersion) { throw "装出的 VERSION（$installedVersion）与 ZIP（$zipVersion）不一致" }

    $exeSelfCheck = & (Join-Path $exeInstallDir 'app\runtime\bin\java.exe') -cp (Join-Path $exeInstallDir 'app\lib\*') io.github.wangnan05563.airmirror.pc.Main --self-check 2>&1
    if ($LASTEXITCODE -ne 0 -or ($exeSelfCheck -join "`n") -notmatch 'AIRMIRROR_PC_SELF_CHECK_OK') {
        throw "setup EXE 装出的运行时自检失败：$($exeSelfCheck -join ' ')"
    }

    $reg = Get-ItemProperty -LiteralPath $regKey -ErrorAction SilentlyContinue
    if (-not $reg) { throw "setup EXE 未写 HKCU\Software\AirMirror\PC" }
    if ($reg.InstallDir -ne $exeInstallDir) { throw "注册表 InstallDir（$($reg.InstallDir)）与 /D 指定目录（$exeInstallDir）不一致" }
    if ($reg.Version -ne $zipVersion) { throw "注册表 Version（$($reg.Version)）与包版本（$zipVersion）不一致" }
    if (-not (Test-Path -LiteralPath $uninstallKey)) { throw "setup EXE 未写「应用和功能」卸载项" }
    if (-not (Test-Path -LiteralPath $startMenuDir)) { throw "setup EXE 未创建开始菜单目录" }
    Write-Host "[OK] setup EXE silent install ($($exeWatch.ElapsedMilliseconds) ms, /D 生效)" -ForegroundColor Green

    $uninsWatch = [Diagnostics.Stopwatch]::StartNew()
    Start-Process -FilePath (Join-Path $exeInstallDir 'Uninstall.exe') -ArgumentList '/S' -Wait | Out-Null
    # NSIS 卸载器先把自身复制到临时目录再执行，父进程可能提前返回；轮询等目录消失。
    $deadline = (Get-Date).AddSeconds(45)
    while ((Test-Path -LiteralPath $exeInstallDir) -and ((Get-Date) -lt $deadline)) { Start-Sleep -Milliseconds 300 }
    $uninsWatch.Stop()
    if (Test-Path -LiteralPath $exeInstallDir) { throw "静默卸载未清理安装目录：$exeInstallDir" }
    if (Test-Path -LiteralPath $regKey) { throw "静默卸载未清理 HKCU\Software\AirMirror\PC" }
    if (Test-Path -LiteralPath $uninstallKey) { throw "静默卸载未清理「应用和功能」卸载项" }
    if (Test-Path -LiteralPath $startMenuDir) { throw "静默卸载未清理开始菜单目录：$startMenuDir" }
    Write-Host "[OK] setup EXE silent uninstall ($($uninsWatch.ElapsedMilliseconds) ms, 注册表与快捷方式已清理)" -ForegroundColor Green

    $installerResult = [ordered]@{
        path        = $installerItem.FullName
        bytes       = $installerItem.Length
        sha256      = (Get-FileHash -LiteralPath $installerItem.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
        install     = 'ok'
        installMs   = $exeWatch.ElapsedMilliseconds
        uninstall   = 'ok'
        uninstallMs = $uninsWatch.ElapsedMilliseconds
        version     = $installedVersion
    }
}

$result = [ordered]@{
    zip          = $Zip
    zipBytes     = (Get-Item -LiteralPath $Zip).Length
    zipSha256    = (Get-FileHash -LiteralPath $Zip -Algorithm SHA256).Hash.ToLowerInvariant()
    layout       = 'ok'
    install      = 'ok'
    installMs    = $installWatch.ElapsedMilliseconds
    selfCheck    = ($selfCheck | Select-Object -First 1)
    firewallCheck = ($check -join ' | ')
    uninstall    = 'ok'
    uninstallMs  = $uninstallWatch.ElapsedMilliseconds
    configKept   = $true
    installer    = $installerResult
    osCaption    = (Get-CimInstance Win32_OperatingSystem).Caption
    osVersion    = (Get-CimInstance Win32_OperatingSystem).Version
    testedAt     = (Get-Date).ToString('o')
}
$resultPath = Join-Path $root 'build\pc-package-test-result.json'
$result | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath $resultPath -Encoding UTF8

if (-not $KeepTemp) {
    Remove-Item -LiteralPath $tempRoot -Recurse -Force -ErrorAction SilentlyContinue
}
Write-Host "[OK] result: $resultPath" -ForegroundColor Green
$result | ConvertTo-Json -Depth 4
