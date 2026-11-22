$ErrorActionPreference = 'Stop'
$identity = [Security.Principal.WindowsIdentity]::GetCurrent()
$principal = [Security.Principal.WindowsPrincipal]::new($identity)
if (!$principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) { throw 'Run this script from an administrator PowerShell window to add the local Wi-Fi firewall rule.' }
$executable = (Resolve-Path -LiteralPath "$PSScriptRoot\dist\Uni.exe").Path
if (!(Get-NetFirewallRule -Name 'UniLocalWifi' -ErrorAction SilentlyContinue)) {
    New-NetFirewallRule -Name 'UniLocalWifi' -DisplayName 'Uni paired local devices' -Direction Inbound -Action Allow -Program $executable -Protocol TCP -LocalPort 42173 -RemoteAddress LocalSubnet -Profile Private | Out-Null
}
Write-Output 'Uni local Wi-Fi rule is present. Existing rules are unchanged; its current profile is:'
Get-NetFirewallRule -Name 'UniLocalWifi' | Select-Object Name, Profile
