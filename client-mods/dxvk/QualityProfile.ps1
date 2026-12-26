param(
    [string]$ClientPath = ([IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))),
    [switch]$Restore,
    [switch]$Startup,
    [switch]$Force
)
$ErrorActionPreference = 'Stop'
if (Get-Process -Name 'aion.bin','aion' -ErrorAction SilentlyContinue) {
    if ($Startup -and -not $Restore -and -not $Force) {
        'Another Aion client is running; reusing current graphics settings.'
        return
    }
    throw 'Close Aion before applying or restoring its graphics settings.'
}
$clientRoot = (Resolve-Path -LiteralPath $ClientPath).Path
$stateRoot = Join-Path $clientRoot 'Mods/Renderer'
$baselineRoot = Join-Path $stateRoot 'profile-original'
$appliedMarker = Join-Path $stateRoot 'profile-applied.json'
$latin1 = [Text.Encoding]::GetEncoding(28591)
$profiles = [ordered]@{
    'system.cfg' = [ordered]@{
        'g_cfg_video_MRT_GENERAL' = '"-2"'
        'g_cfg_video_MRT_SHADOW' = '"4"'
        'r_mrt_ssao' = '"1"'
        'r_mrt_ssaoresolution' = '"1"'
        'r_mrt_sharpen' = '"0.12"'
        # Used with the version-checked native cursor patch on this client.
        'r_3dvision_cursor' = '"1"'
        # Game.dll silently caps frames at 60 even with VSync off. Lift it to the engine's
        # top documented value so only the menu's Vertical Sync and Fixed FPS options limit frames.
        'g_maxfps' = '"500"'
    }
    'SystemOptionGraphics.cfg' = [ordered]@{
        'USE_MG' = '"1"'
        'MG_GENERAL' = '"-2"'
        'MG_SHADOW' = '"4"'
    }
}

# A prepared visual-quality package supplies only its reviewed native controls.
# Keep one startup settings writer so the usual HQ profile cannot undo it.
$qualityPath = Join-Path $clientRoot 'Mods/GraphicsOverhaul/quality-profile.json'
if (Test-Path -LiteralPath $qualityPath) {
    $quality = Get-Content -LiteralPath $qualityPath -Raw | ConvertFrom-Json
    $allowed = @('e_obj_lod_ratio','e_obj_view_dist_ratio','e_shadow_maps_view_dist_ratio','r_DetailDistance','r_WaterReflections_MaxViewDist',
        'r_WaterReflections','r_WaterRefractions','r_mrt_ssao','r_mrt_ssaoresolution','r_mrt_sunshaft')
    foreach ($entry in $quality.native.PSObject.Properties) {
        $value = [double]::Parse([string]$entry.Value,[Globalization.CultureInfo]::InvariantCulture)
        if ($entry.Name -notin $allowed -or [double]::IsNaN($value) -or [double]::IsInfinity($value) -or $value -lt 0 -or
            ($value -eq 0 -and $entry.Name -ne 'r_mrt_ssaoresolution')) {
            throw 'Unsupported native quality control.'
        }
        $profiles['system.cfg'][$entry.Name] = '"' + $entry.Value + '"'
    }
}

function Decode-Line([string]$Line, [bool]$Encoded) {
    if (-not $Encoded -or $Line.StartsWith('--') -or $Line.Length -eq 0) { return $Line }
    return $latin1.GetString([byte[]]@($latin1.GetBytes($Line) | ForEach-Object { $_ -bxor 255 }))
}

function Encode-Line([string]$Line, [bool]$Encoded) {
    if (-not $Encoded) { return $Line }
    return $latin1.GetString([byte[]]@($latin1.GetBytes($Line) | ForEach-Object { $_ -bxor 255 }))
}

function Read-ConfigMap([byte[]]$Bytes, [bool]$Encoded) {
    $raw = $latin1.GetString($Bytes)
    if ($Encoded -and -not $raw.StartsWith('-- [System-Configuration Ver1.0]')) {
        throw 'Unsupported Aion system.cfg format.'
    }
    $map = @{}
    foreach ($line in [regex]::Split($raw, '\r\n|\n|\r')) {
        $decoded = Decode-Line $line $Encoded
        if ($decoded -cmatch '^\s*([A-Za-z0-9_]+)\s*=\s*(.*?)\s*$') {
            $map[$Matches[1]] = $Matches[2]
        }
    }
    return $map
}

function Patch-Config([byte[]]$Bytes, [bool]$Encoded, [Collections.IDictionary]$Values) {
    $raw = $latin1.GetString($Bytes)
    if ($Encoded -and -not $raw.StartsWith('-- [System-Configuration Ver1.0]')) {
        throw 'Unsupported Aion system.cfg format.'
    }
    $parts = [regex]::Split($raw, '(\r\n|\n|\r)')
    $seen = @{}
    for ($i = 0; $i -lt $parts.Length; $i += 2) {
        $line = Decode-Line $parts[$i] $Encoded
        if ($line -cmatch '^\s*([A-Za-z0-9_]+)\s*=\s*(.*?)\s*$' -and $Values.Contains($Matches[1])) {
            $key = $Matches[1]
            if ($null -eq $Values[$key]) {
                $parts[$i] = ''
                if ($i + 1 -lt $parts.Length) { $parts[$i + 1] = '' }
            } else {
                $parts[$i] = Encode-Line ($key + ' = ' + $Values[$key]) $Encoded
            }
            $seen[$key] = $true
        }
    }
    $result = $parts -join ''
    foreach ($key in $Values.Keys) {
        if (-not $seen.ContainsKey($key) -and $null -ne $Values[$key]) {
            if (-not $result.EndsWith("`n") -and -not $result.EndsWith("`r")) { $result += "`r`n" }
            $result += (Encode-Line ($key + ' = ' + $Values[$key]) $Encoded) + "`r`n"
        }
    }
    return ,($latin1.GetBytes($result))
}

# Preserve player-customized graphics settings on normal startup once the initial High Quality
# profile has been applied. Only essential cursor compatibility (and lifting an unset/60 FPS cap)
# is maintained automatically; use -Force or Launch Settings to re-apply High Quality defaults.
$alreadyApplied = (Test-Path -LiteralPath $appliedMarker) -or (Test-Path -LiteralPath (Join-Path $baselineRoot 'system.cfg'))
if ($Startup -and -not $Restore -and -not $Force -and $alreadyApplied) {
    $config = Join-Path $clientRoot 'system.cfg'
    $current = [IO.File]::ReadAllBytes($config)
    $existing = Read-ConfigMap $current $true
    $compat = [ordered]@{}
    if ($existing['r_3dvision_cursor'] -ne '"1"') { $compat['r_3dvision_cursor'] = '"1"' }
    if (-not $existing.ContainsKey('g_maxfps') -or $existing['g_maxfps'] -eq '"60"') { $compat['g_maxfps'] = '"500"' }
    if ($compat.Count -gt 0) {
        $replacement = Patch-Config $current $true $compat
        [IO.File]::WriteAllBytes($config, $replacement)
    }
    if (-not (Test-Path -LiteralPath $appliedMarker)) {
        New-Item -ItemType Directory -Path $stateRoot -Force | Out-Null
        @{schema=1;appliedAt=(Get-Date -Format 'o');mode='preserved'} | ConvertTo-Json | Set-Content -LiteralPath $appliedMarker -Encoding UTF8
    }
    'Preserving your saved graphics settings (initial High Quality profile already applied).'
    return
}

# Prepare all replacements before writing either config.
$pending = @()
foreach ($name in $profiles.Keys) {
    $config = Join-Path $clientRoot $name
    $baseline = Join-Path $baselineRoot $name
    $encoded = $name -eq 'system.cfg'
    $values = $profiles[$name]
    $current = [IO.File]::ReadAllBytes($config)
    if ($Restore) {
        if (-not (Test-Path -LiteralPath $baseline)) { continue }
        $values = [ordered]@{}
        foreach ($key in $profiles[$name].Keys) { $values[$key] = $null }
        $original = $latin1.GetString([IO.File]::ReadAllBytes($baseline))
        foreach ($line in [regex]::Split($original, '\r\n|\n|\r')) {
            $decoded = Decode-Line $line $encoded
            if ($decoded -cmatch '^\s*([A-Za-z0-9_]+)\s*=\s*(.*?)\s*$' -and $values.Contains($Matches[1])) {
                $values[$Matches[1]] = $Matches[2]
            }
        }
    }
    $replacement = Patch-Config $current $encoded $values
    $pending += @{Path=$config; Baseline=$baseline; Before=$current; After=$replacement}
}
if (-not $Restore) {
    New-Item -ItemType Directory -Path $baselineRoot -Force | Out-Null
    foreach ($entry in $pending) {
        if (-not (Test-Path -LiteralPath $entry.Baseline)) {
            [IO.File]::WriteAllBytes($entry.Baseline, $entry.Before)
        }
    }
}
try {
    foreach ($entry in $pending) { [IO.File]::WriteAllBytes($entry.Path, $entry.After) }
    if ($Restore) {
        if (Test-Path -LiteralPath $appliedMarker) { Remove-Item -LiteralPath $appliedMarker -Force }
    } else {
        New-Item -ItemType Directory -Path $stateRoot -Force | Out-Null
        @{schema=1;appliedAt=(Get-Date -Format 'o');mode=$(if ($Force) {'forced'} else {'initial'})} | ConvertTo-Json | Set-Content -LiteralPath $appliedMarker -Encoding UTF8
    }
} catch {
    foreach ($entry in $pending) { [IO.File]::WriteAllBytes($entry.Path, $entry.Before) }
    throw
}
if ($Restore) { 'Previous managed graphics settings restored; other settings retained.' }
else { 'Global High Quality profile applied: shadow level 4, native AO, subtle sharpening, UI cursor rendering and no hidden 60 FPS cap.' }
