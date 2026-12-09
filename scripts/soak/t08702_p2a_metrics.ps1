# T08702 P2A PC-side metric sampler.
# Preconditions:
#   1. PC receiver started with:  pc-client --receive p2a 1 headless 1 metrics-file <MetricsFile>
#   2. Android device already casting to that PC with "允许被控制" enabled,
#      and the P2A authorization overlay has been accepted.
#   3. adb connected to -Serial.
# The script only samples: it never starts a session, so it cannot mask a broken chain.
param(
    [int]$Minutes = 30,
    [string]$Serial = 'emulator-5554',
    [string]$Package = 'io.github.wangnan05563.airmirror',
    [string]$MetricsFile = "$env:TEMP\airmirror-p2a-metrics.json",
    [string]$OutDir = 'D:\code\AirMirror\docs\assets\t08702-p2a-metrics'
)

$ErrorActionPreference = 'Stop'
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
$csv = Join-Path $OutDir 't08702-p2a-metrics.csv'
$summary = Join-Path $OutDir 't08702-p2a-metrics-summary.txt'
"timestamp,index,pss_kb,pid,cpu_percent,input_p95_ms,input_count,video_drop,decode_fail,gap_max_ms,p2a_state,peer,focus" |
    Set-Content -LiteralPath $csv -Encoding utf8

function Invoke-Adb([string[]]$Arguments) { & adb -s $Serial @Arguments }

function Read-PssKb {
    $lines = Invoke-Adb @('shell', 'dumpsys', 'meminfo', $Package)
    $match = ($lines | Select-String -Pattern 'TOTAL PSS:\s*(\d+)' | Select-Object -First 1)
    if ($match -and $match.Matches.Count -gt 0) { return [int]$match.Matches[0].Groups[1].Value }
    return -1
}

function Read-Metrics {
    if (-not (Test-Path -LiteralPath $MetricsFile)) { return $null }
    try { return (Get-Content -LiteralPath $MetricsFile -Raw | ConvertFrom-Json) } catch { return $null }
}

$rows = @()
$start = Get-Date
"start=$($start.ToString('s')) serial=$Serial metrics=$MetricsFile minutes=$Minutes" | Set-Content -LiteralPath $summary -Encoding utf8
$index = 0
$deadline = $start.AddMinutes($Minutes)

while ((Get-Date) -lt $deadline) {
    $m = Read-Metrics
    $pss = Read-PssKb
    $pidText = (Invoke-Adb @('shell', 'pidof', $Package) | Out-String).Trim()
    $focus = (Invoke-Adb @('shell', 'dumpsys', 'window') |
        Select-String -Pattern 'mCurrentFocus' | Select-Object -First 1 | Out-String).Trim()
    $row = [pscustomobject]@{
        Time       = (Get-Date).ToString('s')
        Index      = $index
        PssKb      = $pss
        Pid        = $pidText
        CpuPercent = if ($m) { [double]$m.cpuPercent } else { -1 }
        InputP95Ms = if ($m) { [long]$m.inputP95Ms } else { -1 }
        InputCount = if ($m) { [long]$m.inputCount } else { -1 }
        VideoDrop  = if ($m) { [long]$m.videoDrop } else { -1 }
        DecodeFail = if ($m) { [long]$m.decodeFail } else { -1 }
        GapMaxMs   = if ($m) { [long]$m.gapMaxMs } else { -1 }
        P2aState   = if ($m) { $m.p2aState } else { 'no-metrics' }
        Peer       = if ($m) { $m.peer } else { '' }
        Focus      = $focus -replace '"', "'"
    }
    $rows += $row
    ($row.Time, $row.Index, $row.PssKb, $row.Pid, $row.CpuPercent, $row.InputP95Ms, $row.InputCount,
        $row.VideoDrop, $row.DecodeFail, $row.GapMaxMs, $row.P2aState, $row.Peer, $row.Focus) -join ',' |
        Add-Content -LiteralPath $csv -Encoding utf8
    $index++
    if ((Get-Date) -lt $deadline) { Start-Sleep -Seconds 10 }
    if (-not (Test-Path -LiteralPath $MetricsFile)) {
        "warn: metrics file not found at sample $index; PC receiver must run with --receive p2a 1 metrics-file $MetricsFile" |
            Add-Content -LiteralPath $summary -Encoding utf8
    }
}

$valid = @($rows | Where-Object { $_.CpuPercent -ge 0 })
if ($valid.Count -gt 0) {
    $cpuAvg = [math]::Round(($valid | Measure-Object CpuPercent -Average).Average, 2)
    $cpuMax = [math]::Round(($valid | Measure-Object CpuPercent -Maximum).Maximum, 2)
    $p95Max = ($valid | Measure-Object InputP95Ms -Maximum).Maximum
    $dropGrowth = ($valid[-1].VideoDrop - $valid[0].VideoDrop)
    "samples=$($rows.Count) valid=$($valid.Count) cpuAvg=$cpuAvg% cpuMax=$cpuMax% inputP95MaxMs=$p95Max videoDropGrowth=$dropGrowth" |
        Add-Content -LiteralPath $summary -Encoding utf8
} else {
    "samples=$($rows.Count) valid=0 结论：未采到 PC 指标，检查接收端是否以 p2a 模式启动、手机是否已投屏并授权" |
        Add-Content -LiteralPath $summary -Encoding utf8
}
"end=$(Get-Date -Format s)" | Add-Content -LiteralPath $summary -Encoding utf8
Get-Content -LiteralPath $summary
