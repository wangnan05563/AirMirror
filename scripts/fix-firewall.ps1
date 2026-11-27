#requires -Version 5.1
<#
.SYNOPSIS
    Idempotently create AirMirror PC private-network firewall rules.

.DESCRIPTION
    Rules:
      AirMirror PC (TCP 41523)       inbound TCP 41523
      AirMirror PC (UDP 41524-41525) inbound UDP 41524-41525
    Only the Private profile is allowed; Public/Domain are untouched.
    -Check is read-only and is consumed by the first-run wizard.
    -DryRun validates names/parameters without creating anything.

    Windows 11 images may not ship the NetSecurity PowerShell module
    (Get-NetFirewallRule missing). In that case the script falls back to
    the stable HNetCfg.FwPolicy2 COM API instead of silently doing nothing.
#>
param(
    [switch]$Check,
    [switch]$DryRun,
    [switch]$Silent
)

$ErrorActionPreference = 'Stop'

$rules = @(
    [ordered]@{ Name = 'AirMirror PC (TCP 41523)'; Protocol = 6; Port = '41523' },
    [ordered]@{ Name = 'AirMirror PC (UDP 41524-41525)'; Protocol = 17; Port = '41524-41525' }
)

function Test-Admin {
    try {
        $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
        $principal = New-Object Security.Principal.WindowsPrincipal($identity)
        return $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
    } catch {
        return $false
    }
}

function Test-NetSecurityCmdlet {
    return [bool](Get-Command Get-NetFirewallRule -ErrorAction SilentlyContinue)
}

function Get-FirewallPolicy {
    return New-Object -ComObject HNetCfg.FwPolicy2
}

function Get-RuleCount([string]$name) {
    if (Test-NetSecurityCmdlet) {
        try {
            return @(Get-NetFirewallRule -DisplayName $name -ErrorAction SilentlyContinue |
                Where-Object { $_.Enabled -eq 'True' }).Count
        } catch {
            return 0
        }
    }
    try {
        $policy = Get-FirewallPolicy
        return @($policy.Rules | Where-Object { $_.Name -eq $name -and $_.Enabled }).Count
    } catch {
        return 0
    }
}

function Remove-RuleByName([string]$name) {
    if (Test-NetSecurityCmdlet) {
        $existing = @(Get-NetFirewallRule -DisplayName $name -ErrorAction SilentlyContinue)
        foreach ($e in $existing) { Remove-NetFirewallRule -Name $e.Name -ErrorAction SilentlyContinue }
        return
    }
    $policy = Get-FirewallPolicy
    foreach ($r in @($policy.Rules | Where-Object { $_.Name -eq $name })) {
        try { $policy.Rules.Remove($r.Name) } catch { }
    }
}

function Add-RuleByCom($rule) {
    $policy = Get-FirewallPolicy
    $fwRule = New-Object -ComObject HNetCfg.FWRule
    $fwRule.Name = $rule.Name
    $fwRule.Description = 'AirMirror PC local casting (Private network only)'
    $fwRule.Protocol = [int]$rule.Protocol
    $fwRule.LocalPorts = [string]$rule.Port
    $fwRule.Direction = 1       # NET_FW_RULE_DIR_IN
    $fwRule.Action = 1          # NET_FW_ACTION_ALLOW
    $fwRule.Profiles = 2        # NET_FW_PROFILE2_PRIVATE
    $fwRule.Enabled = $true
    $policy.Rules.Add($fwRule)
}

$admin = Test-Admin
if ($Check) {
    $count = 0
    foreach ($rule in $rules) { $count += Get-RuleCount $rule.Name }
    Write-Output "ADMIN=$($admin.ToString().ToLowerInvariant())"
    Write-Output "RULES=$count"
    if ($count -lt $rules.Count) {
        Write-Output 'DETAIL=缺少 AirMirror 专用网络入站规则'
    } else {
        Write-Output 'DETAIL=AirMirror 专用网络规则已存在'
    }
    exit 0
}

if ($DryRun) {
    Write-Output 'DRYRUN=true'
    foreach ($rule in $rules) {
        Write-Output ("WOULD_CREATE name={0} direction=Inbound protocol={1} localPort={2} profile=Private" -f $rule.Name, $(if($rule.Protocol -eq 6){'TCP'}else{'UDP'}), $rule.Port)
    }
    exit 0
}

if (-not $admin) {
    Write-Output 'ADMIN=false'
    Write-Output 'DETAIL=需要管理员权限才能创建防火墙规则'
    exit 5
}

$failed = $false
foreach ($rule in $rules) {
    try {
        Remove-RuleByName $rule.Name
        if (Test-NetSecurityCmdlet) {
            New-NetFirewallRule `
                -DisplayName $rule.Name `
                -Direction Inbound `
                -Protocol $(if($rule.Protocol -eq 6){'TCP'}else{'UDP'}) `
                -LocalPort $rule.Port `
                -Action Allow `
                -Profile Private `
                -Enabled True `
                -Description 'AirMirror PC local casting (Private network only)' | Out-Null
        } else {
            Add-RuleByCom $rule
        }
        if (-not $Silent) { Write-Host "[OK] $($rule.Name)" -ForegroundColor Green }
    } catch {
        $failed = $true
        Write-Output "DETAIL=$($rule.Name): $($_.Exception.Message)"
    }
}

$count = 0
foreach ($rule in $rules) { $count += Get-RuleCount $rule.Name }
Write-Output "ADMIN=true"
Write-Output "RULES=$count"
if ($failed -or $count -lt $rules.Count) { exit 1 }
Write-Output 'DETAIL=AirMirror 专用网络规则已创建'
exit 0
