[CmdletBinding()]
param()

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$sid = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
try {
    $signal = [Threading.EventWaitHandle]::OpenExisting("Local\MediSlot.Isolated3307.$sid")
} catch [Threading.WaitHandleCannotBeOpenedException] {
    Write-Host 'No MediSlot launcher is active in this Windows session.'
    return
}
try {
    $null = $signal.Set()
    Write-Host 'Shutdown requested. The launcher will stop its own processes.'
} finally {
    $signal.Dispose()
}
