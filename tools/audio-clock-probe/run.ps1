# T06915 发声时钟源探针：编译 -> dex -> 推送 -> 在真机 shell 进程运行。
# 用法： .\run.ps1 [-Serial <adb 序列号>] [-Only "baseline,perf"]
param(
    [string]$Serial = '',
    [string]$Only = 'baseline,perf'
)

$ErrorActionPreference = 'Stop'
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { $env:ANDROID_SDK_ROOT }
if (-not $sdk) { throw '请先设置 ANDROID_HOME / ANDROID_SDK_ROOT' }
$platform = Join-Path $sdk 'platforms\android-35\android.jar'
$d8 = Get-ChildItem (Join-Path $sdk 'build-tools') -Directory |
    Sort-Object Name -Descending | ForEach-Object { Join-Path $_.FullName 'd8.bat' } |
    Where-Object { Test-Path $_ } | Select-Object -First 1
if (-not (Test-Path $platform)) { throw "缺少 $platform" }
if (-not $d8) { throw '未找到 d8.bat' }

New-Item -ItemType Directory -Force -Path build\classes, build\dex | Out-Null
javac --release 11 -cp $platform -d build\classes AudioClockProbe.java
if ($LASTEXITCODE -ne 0) { throw 'javac 失败' }

$classes = Get-ChildItem build\classes\*.class | ForEach-Object { $_.FullName }
& $d8 --min-api 23 --lib $platform --output build\dex @classes
if ($LASTEXITCODE -ne 0) { throw 'd8 失败' }

Compress-Archive -Path build\dex\classes.dex -DestinationPath build\probe.jar -Force
$adb = if ($Serial) { @('adb', '-s', $Serial) } else { @('adb') }
& $adb[0] @($adb[1..($adb.Count - 1)] + @('push', 'build\probe.jar', '/data/local/tmp/airmirror-clock-probe.jar'))
if ($LASTEXITCODE -ne 0) { throw 'adb push 失败' }

# 进程不会自行退出（AudioTrack 线程常驻），用设备侧 timeout 收口；以 PROBE-END 为完成标志。
& $adb[0] @($adb[1..($adb.Count - 1)] + @('shell', "timeout 30s sh -c 'CLASSPATH=/data/local/tmp/airmirror-clock-probe.jar app_process /system/bin AudioClockProbe $Only' 2>&1"))
