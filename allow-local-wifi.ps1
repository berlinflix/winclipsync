$ErrorActionPreference = 'Stop'
$identity = [Security.Principal.WindowsIdentity]::GetCurrent()
$principal = [Security.Principal.WindowsPrincipal]::new($identity)
if (!$principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) { throw 'Run this script from an administrator PowerShell window to add the local Wi-Fi firewall rule.' }
# Works next to WinClipSync.exe in the release folder, or from a source checkout.
$executable = @("$PSScriptRoot\WinClipSync.exe", "$PSScriptRoot\dist\WinClipSync.exe") | Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1
if (!$executable) { throw 'Keep this script in the same folder as WinClipSync.exe.' }
$executable = (Resolve-Path -LiteralPath $executable).Path
if (!(Get-NetFirewallRule -Name 'WinClipSyncLocalWifi' -ErrorAction SilentlyContinue)) {
    New-NetFirewallRule -Name 'WinClipSyncLocalWifi' -DisplayName 'WinClipSync paired local devices' -Direction Inbound -Action Allow -Program $executable -Protocol TCP -LocalPort 42173 -RemoteAddress LocalSubnet -Profile Private | Out-Null
}
Write-Output 'WinClipSync local Wi-Fi rule is present. Existing rules are unchanged; its current profile is:'
Get-NetFirewallRule -Name 'WinClipSyncLocalWifi' | Select-Object Name, Profile
