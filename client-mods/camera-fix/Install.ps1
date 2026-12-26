param(
    [Parameter(Mandatory = $true)][string]$ClientPath,
    [Parameter(Mandatory = $true)][string]$Dll,
    [Parameter(Mandatory = $true)][string]$BackupRoot,
    [ValidateSet('corrected', 'upstream', 'off')][string]$Mode = 'corrected'
)
$ErrorActionPreference = 'Stop'
$client = (Resolve-Path -LiteralPath $ClientPath).Path
$target = Join-Path $client 'bin64/version.dll'
$ini = Join-Path $client 'bin64/mods.ini'
# Official 1.5.1 x64 release or previous verified Aetherfall camera-fix build; anything else must be restored first.
$allowedBaselines = @(
    '031d71541d1e2f70b301cf54b7636ddcdbe711582513d265c801b5d9cb3ece97',
    '3e6f5ae6634068a72d304f65c609a00f792dc64f48bc27caee1f4741b066e888'
)
if (Get-Process -Name 'aion.bin', 'aion' -ErrorAction SilentlyContinue) { throw 'Close Aion before replacing version.dll.' }
$current = (Get-FileHash -LiteralPath $target).Hash.ToLower()
if ($allowedBaselines -notcontains $current) { throw "Installed version.dll is not a verified 1.5.1 baseline ($current)." }
$backup = Join-Path ([IO.Path]::GetFullPath($BackupRoot)) ('camera-fix-' + (Get-Date -Format 'yyyyMMdd-HHmmss'))
New-Item -ItemType Directory -Path (Join-Path $backup 'bin64') | Out-Null
Copy-Item -LiteralPath $target -Destination (Join-Path $backup 'bin64/version.dll')
if (Test-Path -LiteralPath $ini) { Copy-Item -LiteralPath $ini -Destination (Join-Path $backup 'bin64/mods.ini') }

Copy-Item -LiteralPath $Dll -Destination $target
$installed = (Get-FileHash -LiteralPath $target).Hash.ToLower()
if ($installed -ne (Get-FileHash -LiteralPath $Dll).Hash.ToLower()) { throw 'Copied version.dll hash mismatch.' }
# Only the [CameraFix] Mode key is written; other sections are kept, and an existing matching file is preserved untouched.
Add-Type -Namespace Native -Name Ini -MemberDefinition '[DllImport("kernel32.dll", CharSet = CharSet.Unicode)] public static extern bool WritePrivateProfileString(string s, string k, string v, string f); [DllImport("kernel32.dll", CharSet = CharSet.Unicode)] public static extern uint GetPrivateProfileString(string s, string k, string d, System.Text.StringBuilder r, uint sz, string f);'
$existingMode = ''
if (Test-Path -LiteralPath $ini) {
    $sb = New-Object System.Text.StringBuilder 32
    [void][Native.Ini]::GetPrivateProfileString('CameraFix', 'Mode', '', $sb, 32, $ini)
    $existingMode = $sb.ToString()
}
if (-not $PSBoundParameters.ContainsKey('Mode') -and $existingMode -in @('corrected', 'upstream', 'off')) {
    $Mode = $existingMode
}
if ($existingMode -ne $Mode) {
    if (-not [Native.Ini]::WritePrivateProfileString('CameraFix', 'Mode', $Mode, $ini)) { throw 'Could not write mods.ini.' }
}
[ordered]@{ previous = $current; installed = $installed; mode = $Mode; backup = $backup } | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $backup 'receipt.json')
"Installed camera fix ($Mode). version.dll $installed. Backup: $backup"
