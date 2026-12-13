# T06624 P2A Android-side 30-minute soak.
# Preconditions: AirMirror debug APK installed, P2AAccessibilityService enabled,
# an active P2A control session granted (requestId passed as -RequestId).
param(
    [int]$Minutes = 30,
    [string]$Serial = 'emulator-5554',
    [string]$Package = 'io.github.wangnan05563.airmirror',
    [string]$RequestId = 'req06624soak0002',
    [string]$OutDir = ''
)

$ErrorActionPreference = 'Stop'
# 输出目录默认按脚本位置推导（scripts/soak -> 仓库根/docs/assets/...），不写死盘符和仓库名
if ([string]::IsNullOrWhiteSpace($OutDir)) {
    $repoRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
    $OutDir = Join-Path $repoRoot 'docs\assets\t06624-p2a-soak-20261128'
}
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
$csv = Join-Path $OutDir 't06624-p2a-soak.csv'
$log = Join-Path $OutDir 't06624-p2a-soak.log'
$start = Get-Date
"start=$($start.ToString('s')) serial=$Serial package=$Package requestId=$RequestId minutes=$Minutes" | Set-Content -LiteralPath $log -Encoding utf8

function Invoke-Adb([string[]]$Arguments) {
    & adb -s $Serial @Arguments
}

function Read-PssKb {
    $lines = Invoke-Adb @('shell', 'dumpsys', 'meminfo', $Package)
    $match = ($lines | Select-String -Pattern 'TOTAL PSS:\s*(\d+)' | Select-Object -First 1)
    if ($match -and $match.Matches.Count -gt 0) { return [int]$match.Matches[0].Groups[1].Value }
    return -1
}

function Write-Sample([int]$Index, [string]$Phase) {
    $pss = Read-PssKb
    $alive = (Invoke-Adb @('shell', 'pidof', $Package) | Out-String).Trim()
    $focus = (Invoke-Adb @('shell', 'dumpsys', 'window') | Select-String -Pattern 'mCurrentFocus' | Select-Object -First 1 | Out-String).Trim()
    $line = "{0},{1},{2},{3},{4},""{5}""" -f (Get-Date).ToString('s'), $Index, $pss, $alive, $Phase, ($focus -replace '"', "'")
    Add-Content -LiteralPath $csv -Value $line -Encoding utf8
    Add-Content -LiteralPath $log -Value $line -Encoding utf8
}

function Save-Screenshot([string]$Path) {
    & adb -s $Serial exec-out screencap -p > $Path
}

function Send-Control([string]$Payload) {
    $b64 = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($Payload))
    Invoke-Adb @('shell', 'am', 'broadcast',
        '-a', "$Package.DEBUG_P2A_ROUTE",
        '-n', "$Package/.p2a.P2ADebugReceiver",
        '--es', 'payload64', $b64) | Out-Null
}

"timestamp,index,pss_kb,pid,phase,focus" | Set-Content -LiteralPath $csv -Encoding utf8
Write-Sample -Index 0 -Phase 'baseline'
Save-Screenshot (Join-Path $OutDir 't06624-soak-00.png')

$seq = 1
for ($minute = 0; $minute -lt $Minutes; $minute++) {
    # Six taps per minute (one every 10 seconds): exercises down/up injection.
    for ($tap = 0; $tap -lt 6; $tap++) {
        Send-Control "op=input&direction=p2a&requestId=$RequestId&seq=$seq&kind=tap&action=down&x=0.35&y=0.55"
        $seq++
        Start-Sleep -Milliseconds 40
        Send-Control "op=input&direction=p2a&requestId=$RequestId&seq=$seq&kind=tap&action=up&x=0.35&y=0.55"
        $seq++
        if ($tap -lt 5) { Start-Sleep -Seconds 10 }
    }
    Write-Sample -Index ($minute + 1) -Phase "minute-$($minute + 1)"
    if (($minute + 1) % 5 -eq 0) {
        Save-Screenshot (Join-Path $OutDir ("t06624-soak-{0:d2}.png" -f ($minute + 1)))
    }
}

$end = Get-Date
$elapsed = [math]::Round(($end - $start).TotalMinutes, 2)
"end=$($end.ToString('s')) elapsed_min=$elapsed total_events=$($seq - 1)" | Add-Content -LiteralPath $log -Encoding utf8
Save-Screenshot (Join-Path $OutDir 't06624-soak-final.png')
Invoke-Adb @('logcat', '-d', '-b', 'crash') | Set-Content -LiteralPath (Join-Path $OutDir 't06624-p2a-crash.log') -Encoding utf8
Invoke-Adb @('logcat', '-d', '-t', '400') | Select-String -Pattern 'AirMirrorP2A|AirMirrorP2ADebug|FATAL|AndroidRuntime' | Set-Content -LiteralPath (Join-Path $OutDir 't06624-p2a-soak-logcat.txt') -Encoding utf8
# Close the session exactly as a PC stop would.
Send-Control "op=control_stop&direction=p2a&requestId=$RequestId&reason=user"
Start-Sleep -Seconds 2
Save-Screenshot (Join-Path $OutDir 't06624-soak-stopped.png')
Write-Sample -Index ($Minutes + 1) -Phase 'stopped'
"done" | Add-Content -LiteralPath $log -Encoding utf8
