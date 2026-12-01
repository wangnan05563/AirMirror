$ErrorActionPreference = 'Continue'
$root = 'C:\Users\<WIN-ACCOUNT>\AppData\Local\Temp\airmirror'
$helper = Join-Path $root 'airmirror-wgc-helper.exe'
$log = Join-Path $root 'win11-wgc-test.log'
$out = Join-Path $root 'win11-wgc.bmp'
Remove-Item $log,$out -ErrorAction SilentlyContinue
"[os] $([Environment]::OSVersion.VersionString) build=$((Get-CimInstance Win32_OperatingSystem).BuildNumber)" | Out-File $log -Encoding utf8
Add-Type @"
using System;
using System.Text;
using System.Runtime.InteropServices;
public class AirMirrorWinEnum {
    public delegate bool EnumWindowsProc(IntPtr hWnd, IntPtr lParam);
    [DllImport("user32.dll")] public static extern bool EnumWindows(EnumWindowsProc lpEnumFunc, IntPtr lParam);
    [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr hWnd);
    [DllImport("user32.dll", CharSet=CharSet.Unicode)] public static extern int GetWindowText(IntPtr hWnd, StringBuilder lpString, int nMaxCount);
    [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr hWnd, out RECT lpRect);
    [StructLayout(LayoutKind.Sequential)] public struct RECT { public int Left; public int Top; public int Right; public int Bottom; }
    public static string[] List() {
        var list = new System.Collections.Generic.List<string>();
        EnumWindows((h, l) => {
            if (!IsWindowVisible(h)) return true;
            var sb = new StringBuilder(512);
            GetWindowText(h, sb, sb.Capacity);
            var title = sb.ToString();
            if (title.Length == 0) return true;
            RECT r;
            if (!GetWindowRect(h, out r)) return true;
            var w = r.Right - r.Left; var hgt = r.Bottom - r.Top;
            if (w >= 160 && hgt >= 120) list.Add(h.ToString() + "|" + title + "|" + w + "x" + hgt);
            return true;
        }, IntPtr.Zero);
        return list.ToArray();
    }
}
"@
$windows = [AirMirrorWinEnum]::List()
"--- windows ---" | Out-File $log -Append -Encoding utf8
$windows | Out-File $log -Append -Encoding utf8
$selected = $windows | Where-Object { $_ -match '\|(.*MTask.*|.*Qoder.*|.*PowerShell.*)\|' } | Select-Object -First 1
if (-not $selected) { $selected = $windows | Select-Object -First 1 }
"--- selected ---" | Out-File $log -Append -Encoding utf8
"$selected" | Out-File $log -Append -Encoding utf8
$hwnd = ($selected -split '\|')[0]
"--- capture hwnd=$hwnd ---" | Out-File $log -Append -Encoding utf8
& $helper --hwnd $hwnd --width 1280 --height 720 --frames 1 --out $out 2>&1 | Out-File $log -Append -Encoding utf8
"helper exit=$LASTEXITCODE" | Out-File $log -Append -Encoding utf8
if (Test-Path $out) {
    $item = Get-Item $out
    "bmp=$($item.Length) bytes path=$($item.FullName)" | Out-File $log -Append -Encoding utf8
} else {
    "bmp missing" | Out-File $log -Append -Encoding utf8
}
