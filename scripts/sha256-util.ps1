# 跨 PowerShell 版本稳定的 SHA-256 计算工具：直接走 .NET，不依赖 Get-FileHash。
#
# 背景：从 PowerShell 7 启动嵌套的 Windows PowerShell 5.1 时，子进程会继承混入
# PowerShell 7 模块目录的 PSModulePath，Microsoft.PowerShell.Utility 自动加载失败，
# Get-FileHash 会报“不是内部或外部命令/无法识别”。改用 System.Security.Cryptography
# 后不受模块路径影响，5.1 / 7 行为一致。
function Get-Sha256Hex {
    param([Parameter(Mandatory = $true)][string]$Path)
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try {
        $stream = [System.IO.File]::OpenRead($Path)
        try {
            return ([System.BitConverter]::ToString($sha.ComputeHash($stream)) -replace '-', '').ToLowerInvariant()
        } finally {
            $stream.Dispose()
        }
    } finally {
        $sha.Dispose()
    }
}